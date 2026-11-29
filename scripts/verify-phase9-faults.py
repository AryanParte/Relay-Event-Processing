#!/usr/bin/env python3
"""Verify real receiver fault modes, DLQ/replay, receiver restart and Relay SIGKILL recovery.
Requires the running local Compose stack with controls enabled. Creates retained synthetic records;
never edits Relay state directly. Restores original containers by start/restart, preserving their config.
"""
import json
import subprocess
import time
import uuid
from pathlib import Path
from local_checks import COMPOSE, api, delivered, delivery, effects, get, history, literal, mode, ready, repeat_receiver, sql, submit, wait


def main():
    source = 'urn:relay:phase9:' + str(uuid.uuid4())
    evidence = {'source': source, 'cases': {}}
    Path('work/logs').mkdir(parents=True, exist_ok=True)
    try:
        ready()
        assert get('/overview')['activeCount'] == 0, 'Drain existing active work before fault verification'
        assert get('/demo')['enabled']
        mode('HEALTHY'); mode('HEALTHY', 'notifications')
        healthy = submit(source, 'healthy'); delivered(healthy)
        evidence['cases']['healthy'] = {'receipt': healthy, 'effects': effects(healthy)}
        print('PASS healthy delivery', flush=True)

        mode('TIMEOUT_BEFORE_COMMIT')
        before = submit(source, 'before-timeout'); identifier = delivery(before)
        wait(lambda: history(identifier), lambda h: any(a['outcome'] == 'UNKNOWN' for a in h['attempts']), 'unknown timeout')
        assert int(sql(f"SELECT count(*) FROM inventory.receiver_effects r JOIN relay.deliveries d ON d.idempotency_key=r.idempotency_key WHERE d.id={literal(identifier)}::uuid")) == 0
        wait(lambda: history(delivery(before, 'notifications')), lambda h: h['ownership']['status'] == 'DELIVERED', 'healthy sibling')
        mode('HEALTHY'); delivered(before)
        evidence['cases']['beforeCommitTimeout'] = {'history': history(identifier), 'effects': effects(before)}
        print('PASS timeout before commit, healthy sibling, automatic recovery', flush=True)

        mode('COMMIT_THEN_TIMEOUT')
        before_count = next(d for d in get('/demo')['destinations'] if d['destinationId'] == 'inventory')['receivedRequests']
        after = submit(source, 'after-timeout'); identifier = delivery(after); delivered(after)
        h = history(identifier)
        assert h['attempts'][0]['outcome'] == 'UNKNOWN' and h['attempts'][-1]['outcome'] == 'ACKNOWLEDGED'
        assert len(h['attempts']) >= 2
        after_count = next(d for d in get('/demo')['destinations'] if d['destinationId'] == 'inventory')['receivedRequests']
        assert after_count - before_count >= 2
        status, original = repeat_receiver(identifier); assert status == 200
        subprocess.run(COMPOSE + ['restart', 'inventory'], check=True, timeout=45); ready('inventory')
        # A restart does not turn an existing inbox key into another "first" response.
        mode('COMMIT_THEN_TIMEOUT')
        status, repeated = repeat_receiver(identifier); assert status == 200 and repeated == original
        evidence['cases']['afterCommitTimeout'] = {'history': h, 'effects': effects(after),
            'receivedRequests': after_count - before_count, 'receiverResultPreservedAcrossRestart': True}
        print('PASS commit then timeout, prompt duplicate and receiver restart deduplication', flush=True)

        mode('UNAVAILABLE')
        batch = [submit(source, 'unavailable') for _ in range(4)]
        for receipt in batch:
            wait(lambda r=receipt: history(delivery(r)), lambda h: h['ownership']['status'] == 'DEAD_LETTER', 'exhausted dead letter', timeout=120)
        circuit = next(d for d in get('/destinations')['destinations'] if d['destinationId'] == 'inventory')
        assert circuit['circuitDeferrals'] > 0
        mode('HEALTHY'); recovered = []
        for receipt in batch:
            identifier = delivery(receipt); frozen = get('/deliveries/' + identifier)
            previous = history(identifier); sibling = history(delivery(receipt, 'notifications'))
            assert len(previous['attempts']) == 5 and all(a['http_status'] == 503 for a in previous['attempts'])
            assert sibling['ownership']['status'] == 'DELIVERED'
            command = {'requestId': str(uuid.uuid4()), 'expectedCycle': previous['ownership']['cycle']}
            status, replay = api('/api/v1/deliveries/' + identifier + '/replays', command); assert status == 202
            delivered(receipt)
            current = get('/deliveries/' + identifier)
            for field in ('idempotencyKey', 'preparedRequest', 'adapterVersion', 'routeVersion', 'transformVersion'):
                assert current[field] == frozen[field]
            assert history(delivery(receipt, 'notifications')) == sibling
            assert api('/api/v1/deliveries/' + identifier + '/replays', command) == (200, replay)
            recovered.append({'deliveryId': identifier, 'effects': effects(receipt), 'history': history(identifier)})
        evidence['cases']['unavailableReplay'] = {'circuit': circuit, 'deliveries': recovered}
        print('PASS 503 exhaustion, circuit deferrals, replay and sibling isolation', flush=True)

        # Four quickly accepted events leave pending work alongside the first in-flight calls.
        mode('COMMIT_THEN_TIMEOUT')
        crash_source = source + ':crash'
        batch = [submit(crash_source, 'crash') for _ in range(4)]
        wait(lambda: int(sql(f"SELECT count(*) FROM inventory.receiver_effects r JOIN relay.deliveries d ON d.idempotency_key=r.idempotency_key JOIN relay.events e ON e.id=d.event_id WHERE e.source={literal(crash_source)}")), lambda count: count > 0, 'receiver commit before kill', interval=.05)
        subprocess.run(COMPOSE + ['kill', '-s', 'SIGKILL', 'relay'], check=True, timeout=10)
        at_kill = json.loads(sql(f"SELECT json_agg(row_to_json(d)) FROM (SELECT d.id,d.status,d.attempts_reserved FROM relay.deliveries d JOIN relay.events e ON e.id=d.event_id WHERE e.source={literal(crash_source)}) d"))
        assert any(d['status'] == 'IN_FLIGHT' and d['attempts_reserved'] > 0 for d in at_kill), at_kill
        assert any(d['status'] == 'PENDING' for d in at_kill), at_kill
        subprocess.run(COMPOSE + ['start', 'relay'], check=True, timeout=30); ready()
        for receipt in batch: delivered(receipt)
        recovered = [{'deliveryId': delivery(r), 'history': history(delivery(r)), 'effects': effects(r)} for r in batch]
        assert any(any(item['kind'] == 'LEASE_EXPIRED' for item in d['history']['history']) for d in recovered)
        assert any(any(a['outcome'] == 'UNKNOWN' for a in d['history']['attempts']) for d in recovered)
        evidence['cases']['processKill'] = {'atKill': at_kill, 'recovered': recovered}
        print('PASS SIGKILL with pending/in-flight work, lease recovery and one effect per receiver', flush=True)
        evidence['overview'] = get('/overview')
        Path('work/phase9-fault-evidence.json').write_text(json.dumps(evidence, indent=2) + '\n')
    finally:
        subprocess.run(COMPOSE + ['start', 'relay', 'inventory', 'notifications'], check=True, timeout=45)
        ready(); ready('inventory'); ready('notifications')
        mode('HEALTHY'); mode('HEALTHY', 'notifications')


if __name__ == '__main__':
    main()
