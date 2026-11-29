#!/usr/bin/env python3
"""Bounded local workload with exact ledger/effect accounting. No deletes or config changes.
Defaults: 1,000 events at 5 offered events/s, at most8 intake requests in flight.
Requires Python3, running Compose, healthy receivers and enabled local controls.
"""
import argparse
import concurrent.futures
import json
import math
import platform
import re
import subprocess
import threading
import time
import uuid
import urllib.error
import urllib.request
from pathlib import Path
from local_checks import COMPOSE, PORT, api, event, get, literal, sql


def percentile(values, probability):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(probability * len(ordered)) - 1)] if ordered else None


def command(*args):
    try:
        return subprocess.check_output(args, text=True, timeout=10).strip()
    except (OSError, subprocess.SubprocessError):
        return 'unavailable'


def accounting(source):
    return json.loads(sql(f"""SELECT json_build_object(
      'events',(SELECT count(*) FROM relay.events WHERE source={literal(source)}),
      'states',(SELECT coalesce(json_object_agg(status,n),'{{}}') FROM
        (SELECT d.status,count(*) n FROM relay.deliveries d JOIN relay.events e ON e.id=d.event_id WHERE e.source={literal(source)} GROUP BY d.status) counts),
      'inventoryEffects',(SELECT count(*) FROM inventory.receiver_effects r JOIN relay.deliveries d ON d.idempotency_key=r.idempotency_key JOIN relay.events e ON e.id=d.event_id WHERE e.source={literal(source)}),
      'notificationEffects',(SELECT count(*) FROM notifications.receiver_effects r JOIN relay.deliveries d ON d.idempotency_key=r.idempotency_key JOIN relay.events e ON e.id=d.event_id WHERE e.source={literal(source)}),
      'attempts',(SELECT count(*) FROM relay.delivery_attempts a JOIN relay.deliveries d ON d.id=a.delivery_id JOIN relay.events e ON e.id=d.event_id WHERE e.source={literal(source)}))"""))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--events', type=int, default=1000)
    parser.add_argument('--rate', type=float, default=5)
    parser.add_argument('--concurrency', type=int, default=8)
    parser.add_argument('--drain-seconds', type=int, default=180)
    args = parser.parse_args()
    if not (1 <= args.events <= 1000 and .5 <= args.rate <= 50 and 1 <= args.concurrency <= 16 and 1 <= args.drain_seconds <= 600):
        parser.error('bounds: events1–1000, rate0.5–50, concurrency1–16, drain-seconds1–600')
    assert get('/overview')['activeCount'] == 0, 'Drain existing work before measuring'
    receivers = get('/demo')
    assert receivers['enabled'] and len(receivers['destinations']) == 2
    assert all(d['reachable'] and d['mode'] == 'HEALTHY' for d in receivers['destinations']), 'Set both receivers healthy first'
    source = 'urn:relay:benchmark:' + str(uuid.uuid4())
    run = {'source': source, 'configuration': vars(args), 'hardware': {
        'hostOS': platform.platform(), 'architecture': platform.machine(),
        'cpu': command('sysctl', '-n', 'machdep.cpu.brand_string'),
        'hostMemoryBytes': command('sysctl', '-n', 'hw.memsize'),
        'hostLogicalCPUs': command('sysctl', '-n', 'hw.logicalcpu'),
        'docker': command('docker', 'info', '--format', '{{json .ServerVersion}} CPUs={{.NCPU}} Memory={{.MemTotal}} OS={{.OperatingSystem}} Architecture={{.Architecture}}')},
        'policy': {'pollMs': 250, 'concurrencyPerDestination': 2, 'requestTimeoutSeconds': 2,
                   'attemptsPerCycle': 5, 'cycleSeconds': 600},
        'method': 'Paced HTTP intake, no producer retries; fresh HTTP connection per request; monotonic client timings. DB accepted_at to final acknowledged attempt for delivery/event latency. No warmup events excluded.',
        'samples': [], 'requests': []}
    run['versions'] = {'java': '21', 'springBoot': '4.2.0', 'postgres': sql('SHOW server_version'),
                       'application': get('/system')['version']}
    run['containers'] = command(*COMPOSE, 'ps', '--format', '{{.Service}} {{.State}} {{.Image}}')
    run['runningContainerCountOnSharedDockerHost'] = len(command('docker', 'ps', '-q').splitlines())
    run['baselineOverview'] = get('/overview')
    done = threading.Event()
    started = time.monotonic()

    def sample():
        while not done.is_set():
            try:
                data = get('/overview')
                with urllib.request.urlopen(f'http://127.0.0.1:{PORT}/actuator/prometheus', timeout=5) as response:
                    metrics = response.read(2_000_000).decode()
                pool = {}
                for metric in ('active', 'pending', 'max', 'timeout_total'):
                    match = re.search(r'^hikaricp_connections_' + metric + r'(?:\{[^\n]*?\})? ([0-9.eE+-]+)$', metrics, re.M)
                    if match: pool[metric] = float(match.group(1))
                run['samples'].append({'elapsedSeconds': time.monotonic() - started,
                    'pool': pool, 'active': data['activeCount'], 'oldestActiveAgeSeconds': data['oldestActiveAgeSeconds'],
                    'delivered': data['states']['DELIVERED'] - run['baselineOverview']['states']['DELIVERED']})
            except Exception as error:
                run['samples'].append({'elapsedSeconds': time.monotonic() - started, 'error': type(error).__name__})
            done.wait(1)

    def send(index, scheduled):
        body = json.dumps(event(source, f'load-{index:04}'), separators=(',', ':')).encode()
        begin = time.monotonic()
        result = {'index': index, 'payloadBytes': len(body), 'startLagMs': max(0, (begin - scheduled) * 1000)}
        try:
            status, receipt = api('/api/v1/events', body, headers={'Content-Type': 'application/cloudevents+json'})
            result.update(status=status, eventId=receipt['eventId'], producerId=receipt['id'])
        except urllib.error.HTTPError as error:
            result['status'] = error.code
        except Exception as error:
            result['status'] = 0; result['error'] = type(error).__name__
        result['latencyMs'] = (time.monotonic() - begin) * 1000
        return result

    monitor = threading.Thread(target=sample, daemon=True); monitor.start()
    permits = threading.Semaphore(args.concurrency)
    futures = []
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as executor:
            for index in range(args.events):
                scheduled = started + index / args.rate
                time.sleep(max(0, scheduled - time.monotonic()))
                permits.acquire()  # No unbounded client-side queue; scheduling lag exposes saturation.
                future = executor.submit(send, index, scheduled)
                future.add_done_callback(lambda _: permits.release()); futures.append(future)
            run['requests'] = [future.result() for future in futures]
        intake_end = time.monotonic()
        deadline = intake_end + args.drain_seconds
        while True:
            counts = accounting(source)
            active = sum(counts['states'].get(state, 0) for state in ('PENDING', 'IN_FLIGHT', 'RETRY_WAIT'))
            if active == 0 or time.monotonic() >= deadline:
                break
            time.sleep(1)
        elapsed = time.monotonic() - started
        run['accounting'] = counts
        rows = json.loads(sql(f"""SELECT coalesce(json_agg(row_to_json(t)),'[]') FROM (
            SELECT d.id,e.id AS event_id,d.destination_id,d.status,
              extract(epoch FROM(max(a.finished_at) FILTER(WHERE a.outcome='ACKNOWLEDGED')-e.accepted_at))*1000 AS delivery_ms
            FROM relay.events e JOIN relay.deliveries d ON d.event_id=e.id
            LEFT JOIN relay.delivery_attempts a ON a.delivery_id=d.id
            WHERE e.source={literal(source)} GROUP BY d.id,e.id) t"""))
        run['deliveries'] = rows
        complete = {}
        for row in rows:
            if row['delivery_ms'] is not None:
                complete.setdefault(row['event_id'], []).append(float(row['delivery_ms']))
        delivery_times = [float(row['delivery_ms']) for row in rows if row['delivery_ms'] is not None]
        event_times = [max(values) for values in complete.values() if len(values) == 2]
        accepted = sum(r['status'] in (200, 202) for r in run['requests'])
        durations = [r['latencyMs'] for r in run['requests'] if r['status'] in (200, 202)]
        run['summary'] = {'acknowledgedIntake': accepted, 'intakeSeconds': intake_end - started,
            'accountedRunSeconds': elapsed, 'acceptedEventsPerSecond': accepted / (intake_end - started),
            'deliveredPerSecondIncludingOfferingAndDrain': counts['states'].get('DELIVERED', 0) / elapsed,
            'acceptanceP50Ms': percentile(durations, .5), 'acceptanceP95Ms': percentile(durations, .95),
            'deliveryP50Ms': percentile(delivery_times, .5), 'deliveryP95Ms': percentile(delivery_times, .95),
            'eventCompletionP50Ms': percentile(event_times, .5), 'eventCompletionP95Ms': percentile(event_times, .95),
            'maximumClientStartLagMs': max(r['startLagMs'] for r in run['requests']),
            'maximumSampledActive': max(s.get('active', 0) for s in run['samples']),
            'maximumSampledQueueAgeSeconds': max(s.get('oldestActiveAgeSeconds') or 0 for s in run['samples'])}
        # EXPLAIN ANALYZE of read-only access paths; no row locks or mutations.
        queries = {
            'producerLookup': f"SELECT id FROM relay.events WHERE source={literal(source)} AND producer_id={literal(run['requests'][0].get('producerId', 'missing'))}",
            'dueWork': "SELECT id FROM relay.deliveries WHERE destination_id='inventory' AND status IN ('PENDING','RETRY_WAIT') AND next_attempt_at<=clock_timestamp() AND cycle_deadline>clock_timestamp() AND attempts_reserved<max_attempts ORDER BY next_attempt_at,id LIMIT 1",
            'attemptHistory': f"SELECT * FROM relay.delivery_attempts WHERE delivery_id={literal(rows[0]['id'])}::uuid ORDER BY cycle,ordinal LIMIT 20" if rows else 'SELECT 1'}
        run['queryPlans'] = {name: json.loads(sql('EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) ' + query)) for name, query in queries.items()}
        run['poolMetrics'] = command('curl', '--silent', '--fail', f'http://127.0.0.1:{PORT}/actuator/prometheus')
        run['poolMetrics'] = '\n'.join(line for line in run['poolMetrics'].splitlines() if line.startswith('hikaricp_') and any(s in line for s in ('pending', 'timeout', 'active', 'max', 'acquire_seconds_count', 'acquire_seconds_sum')))
        run['passed'] = accepted == args.events == counts['events'] and sum(counts['states'].values()) == args.events * 2 and counts['states'].get('DELIVERED') == args.events * 2 and counts['inventoryEffects'] == counts['notificationEffects'] == args.events
        print(json.dumps({'source': source, 'passed': run['passed'], 'summary': run['summary'], 'accounting': counts}, indent=2), flush=True)
        assert run['passed'], 'Workload incomplete; inspect retained evidence and ledger rather than discarding records'
    finally:
        done.set(); monitor.join(timeout=12)
        Path('work').mkdir(exist_ok=True)
        Path('work/phase9-benchmark-evidence.json').write_text(json.dumps(run, indent=2) + '\n')


if __name__ == '__main__':
    main()
