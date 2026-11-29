#!/usr/bin/env python3
"""Verify traces, replay links, durable totals and telemetry failure isolation locally.
Requires the observability Compose overlay and current images. Preserves all volumes.
"""
import base64
import json
import os
from pathlib import Path
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
env = dict(line.split('=', 1) for line in Path('deploy/.env').read_text().splitlines()
           if '=' in line and not line.startswith('#'))
relay = 'http://127.0.0.1:' + env.get('RELAY_PORT', '8080')
tempo = 'http://127.0.0.1:' + env.get('TEMPO_PORT', '3200')
prometheus = 'http://127.0.0.1:' + env.get('PROMETHEUS_PORT', '9090')
grafana = 'http://127.0.0.1:' + env.get('GRAFANA_PORT', '3000')
compose = ['docker', 'compose', '--env-file', 'deploy/.env', '-f', 'deploy/compose.yaml',
           '-f', 'deploy/compose.observability.yaml', '--profile', 'observability']


def http(url, body=None, media='application/json'):
    request = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(),
                                     headers={'Content-Type': media, 'Accept': 'application/json'})
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.load(response)


def wait_for(action, predicate, seconds=90):
    end = time.monotonic() + seconds
    result = None
    while time.monotonic() < end:
        try:
            result = action()
            if predicate(result):
                return result
        except (urllib.error.URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(.5)
    raise AssertionError(('Timed out', result))


def submit():
    event = json.loads(Path('examples/order-created.json').read_text())
    event['id'] = 'observe-' + str(uuid.uuid4())
    event['data']['orderId'] = event['id']
    return http(relay + '/api/v1/events', event, 'application/cloudevents+json')


def delivered(receipt):
    return wait_for(lambda: http(relay + '/api/v1/events/' + receipt['eventId']), lambda e: e['status'] == 'DELIVERED')


def delivery(receipt, destination):
    return next(d['deliveryId'] for d in receipt['deliveries'] if d['destinationId'] == destination)


def history(delivery_id):
    return http(relay + '/api/v1/deliveries/' + delivery_id + '/history')


def objects(value):
    if isinstance(value, dict):
        yield value
        for child in value.values():
            yield from objects(child)
    elif isinstance(value, list):
        for child in value:
            yield from objects(child)


def trace(trace_id, required, required_services=frozenset()):
    def complete(data):
        names = {o.get('name') for o in objects(data)}
        services = {o['value']['stringValue'] for o in objects(data) if o.get('key') == 'service.name'}
        return required <= names and required_services <= services
    return wait_for(lambda: http(tempo + '/api/traces/' + trace_id), complete)


def normalize_id(value):
    if len(value) == 32:
        return value.lower()
    return base64.b64decode(value).hex()


def ready(url):
    with urllib.request.urlopen(url, timeout=5) as response:
        return response.status == 200


def query(expression):
    return http(prometheus + '/api/v1/query?' + urllib.parse.urlencode({'query': expression}))['data']['result']


def stable_totals(view):
    return {k: view[k] for k in ('eventCount', 'deliveryCount', 'attemptCount', 'replayCount', 'states')}


def sql(statement):
    return subprocess.check_output(compose + ['exec', '-T', 'postgres', 'psql', '-U', 'relay_admin',
        '-d', 'relay_platform', '-At', '-v', 'ON_ERROR_STOP=1', '-c', statement], text=True).strip()


evidence = {}
try:
    healthy = delivered(submit())
    healthy_history = history(delivery(healthy, 'inventory'))
    trace_id = healthy_history['attempts'][-1]['trace_id']
    assert trace_id, healthy_history
    data = trace(trace_id, {'relay.accept', 'relay.delivery.attempt', 'relay.receiver.accept'},
                 {'relay', 'relay-inventory', 'relay-notifications'})
    services = {o['value']['stringValue'] for o in objects(data) if o.get('key') == 'service.name'}
    assert {'relay', 'relay-inventory', 'relay-notifications'} <= services, services
    evidence['healthy'] = {'receipt': healthy, 'traceId': trace_id, 'trace': data}
    print('PASS: intake, durable attempt and both independent receivers appear in one exported trace', flush=True)

    subprocess.run(compose + ['stop', 'inventory'], check=True)
    failed = submit()
    inventory = delivery(failed, 'inventory')
    path = relay + '/api/v1/deliveries/' + inventory
    active = wait_for(lambda: http(relay + '/api/v1/overview'), lambda v: v['oldestActiveAgeSeconds'] > 1)
    evidence['activeOverview'] = active
    wait_for(lambda: http(path), lambda d: d['status'] == 'DEAD_LETTER')
    original = history(inventory)
    original_trace = original['attempts'][0]['trace_id']
    sibling = history(delivery(failed, 'notifications'))
    subprocess.run(compose + ['up', '-d', '--wait', '--wait-timeout', '120', 'inventory'], check=True)
    replay = http(path + '/replays', {'requestId': str(uuid.uuid4()), 'expectedCycle': original['ownership']['cycle']})
    delivered(failed)
    replay_history = history(inventory)
    new_trace = replay_history['attempts'][-1]['trace_id']
    assert new_trace != original_trace
    data = trace(new_trace, {'relay.replay', 'relay.delivery.attempt', 'relay.receiver.accept'})
    linked = [link for o in objects(data) if o.get('name') == 'relay.replay' for link in o.get('links', [])]
    assert any(normalize_id(link['traceId']) == original_trace for link in linked), linked
    assert history(delivery(failed, 'notifications')) == sibling
    assert sql(f"SELECT count(*) FROM inventory.receiver_effects WHERE idempotency_key='relay-delivery-{inventory}'") == '1'
    evidence['replay'] = {'eventId': failed['eventId'], 'deliveryId': inventory, 'receipt': replay,
                          'originalTraceId': original_trace, 'traceId': new_trace, 'trace': data, 'history': replay_history}
    print('PASS: replay creates a linked trace, retains old attempts and leaves the successful sibling unchanged', flush=True)

    overview = http(relay + '/api/v1/overview')
    wait_for(lambda: query('sum(relay_ledger_records{record="deliveries"})'),
             lambda r: r and int(float(r[0]['value'][1])) == overview['deliveryCount'], 30)
    for expression in ['sum(rate(relay_dispatches_total[1m]))', 'relay_destination_circuit',
                       'relay_dispatch_duration_seconds_count', 'relay_queue_oldest_age_seconds']:
        assert query(expression), expression
    assert http(grafana + '/api/health')['database'] == 'ok'
    dashboard = http(grafana + '/api/dashboards/uid/relay-reliability')
    assert len(dashboard['dashboard']['panels']) >= 12
    proxied = http(grafana + '/api/datasources/proxy/uid/relay-prometheus/api/v1/query?' +
                   urllib.parse.urlencode({'query': 'relay_ledger_available'}))
    assert proxied['status'] == 'success' and proxied['data']['result']
    with urllib.request.urlopen(relay + '/actuator/prometheus', timeout=10) as response:
        scrape = response.read().decode()
    for line in scrape.splitlines():
        if line.startswith('relay_'):
            assert trace_id not in line and healthy['eventId'] not in line and inventory not in line, line
    print('PASS: real Prometheus series and provisioned Grafana queries expose state, rates and latency without ID labels', flush=True)

    subprocess.run(compose + ['stop', 'tempo', 'prometheus'], check=True)
    outage = [submit() for _ in range(4)]
    for receipt in outage:
        delivered(receipt)
    assert http(relay + '/actuator/health/readiness')['status'] == 'UP'
    evidence['telemetryOutageEventIds'] = [r['eventId'] for r in outage]
    print('PASS: four events delivered to both receivers while Tempo and Prometheus were stopped', flush=True)
    subprocess.run(compose + ['up', '-d', 'tempo', 'prometheus'], check=True)
    wait_for(lambda: ready(tempo + "/ready"), bool, 60)
    wait_for(lambda: ready(prometheus + "/-/ready"), bool, 60)
    # The exporter is best effort; verify future telemetry after readiness, not lossless outage export.
    restored = delivered(submit())
    restored_id = history(delivery(restored, 'inventory'))['attempts'][-1]['trace_id']
    trace(restored_id, {'relay.accept', 'relay.delivery.attempt', 'relay.receiver.accept'})
    before = http(relay + '/api/v1/overview')
    subprocess.run(compose + ['restart', 'relay'], check=True)
    subprocess.run(compose + ['up', '-d', '--no-deps', '--wait', '--wait-timeout', '120', 'relay'], check=True)
    after = http(relay + '/api/v1/overview')
    assert stable_totals(before) == stable_totals(after), (before, after)
    assert history(inventory) == replay_history
    evidence['overviewAfterRestart'] = after
    Path('work/phase7-observability-evidence.json').write_text(json.dumps(evidence, indent=2))
    print('PASS: telemetry recovered; durable queue/history totals and trace references survived Relay restart', flush=True)
finally:
    subprocess.run(compose + ['up', '-d', '--wait', '--wait-timeout', '120'], check=True)
