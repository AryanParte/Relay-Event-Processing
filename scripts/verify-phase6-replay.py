#!/usr/bin/env python3
"""Verify real retry exhaustion, durable dead letters, replay and receiver effects locally.
Requires the built/running Compose stack. Creates synthetic records; preserves the volume.
"""
import concurrent.futures
import json
import os
from pathlib import Path
import subprocess
import time
import urllib.error
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
env = dict(line.split('=', 1) for line in Path('deploy/.env').read_text().splitlines()
           if '=' in line and not line.startswith('#'))
base = 'http://127.0.0.1:' + env.get('RELAY_PORT', '8080')
compose = ['docker', 'compose', '--env-file', 'deploy/.env', '-f', 'deploy/compose.yaml']


def http(path, body=None, media='application/json'):
    request = urllib.request.Request(base + path, data=None if body is None else json.dumps(body).encode(),
                                     headers={'Content-Type': media})
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return response.status, json.load(response)
    except urllib.error.HTTPError as error:
        return error.code, json.load(error)


def get(path):
    status, result = http(path)
    assert status == 200, (status, result)
    return result


def wait_for(path, predicate, seconds=120):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        result = get(path)
        if predicate(result):
            return result
        time.sleep(.25)
    raise AssertionError(('Timed out', path, result))


def sql(statement):
    return subprocess.check_output(compose + ['exec', '-T', 'postgres', 'psql', '-U', 'relay_admin',
        '-d', 'relay_platform', '-At', '-v', 'ON_ERROR_STOP=1', '-c', statement], text=True).strip()


def restart_relay():
    subprocess.run(compose + ['restart', 'relay'], check=True)
    # --no-deps keeps inventory's deliberate outage intact during the first restart.
    subprocess.run(compose + ['up', '-d', '--no-deps', '--wait', '--wait-timeout', '120', 'relay'], check=True)


try:
    subprocess.run(compose + ['stop', 'inventory'], check=True)
    event = json.loads(Path('examples/order-created.json').read_text())
    event['id'] = 'replay-' + str(uuid.uuid4())
    event['data']['orderId'] = event['id']
    status, receipt = http('/api/v1/events', event, 'application/cloudevents+json')
    assert status == 202, receipt
    inventory = next(d['deliveryId'] for d in receipt['deliveries'] if d['destinationId'] == 'inventory')
    notification = next(d['deliveryId'] for d in receipt['deliveries'] if d['destinationId'] == 'notifications')
    path = '/api/v1/deliveries/' + inventory
    frozen = get(path)
    frozen.pop('status'); frozen.pop('lastOutcome'); frozen.pop('lastHttpStatus')
    dead = wait_for(path, lambda d: d['status'] == 'DEAD_LETTER')
    assert dead['lastOutcome'] in ('UNKNOWN', 'RETRYABLE'), dead
    wait_for('/api/v1/deliveries/' + notification, lambda d: d['status'] == 'DELIVERED')
    sibling = get('/api/v1/deliveries/' + notification + '/history')
    original_history = get(path + '/history')
    assert len(original_history['attempts']) == original_history['ownership']['max_attempts']
    restart_relay()
    assert get(path + '/history') == original_history
    assert get(path)['status'] == 'DEAD_LETTER'
    search = get('/api/v1/deliveries?status=DEAD_LETTER&eventId=' + receipt['eventId'])
    assert [d['deliveryId'] for d in search['items']] == [inventory]
    print('PASS: real outage exhausted retries; dead letter and history survived Relay restart', flush=True)
    subprocess.run(compose + ['up', '-d', '--wait', '--wait-timeout', '120', 'inventory'], check=True)
    command = {'requestId': str(uuid.uuid4()), 'expectedCycle': original_history['ownership']['cycle']}
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        responses = list(pool.map(lambda _: http(path + '/replays', command), range(8)))
    assert sorted(code for code, _ in responses) == [200] * 7 + [202], responses
    replay_receipt = responses[0][1]
    assert all(value == replay_receipt for _, value in responses)
    delivered = wait_for(path, lambda d: d['status'] == 'DELIVERED')
    for key, value in frozen.items():
        assert delivered[key] == value, key
    assert get('/api/v1/deliveries/' + notification + '/history') == sibling
    history = get(path + '/history')
    assert history['attempts'][:len(original_history['attempts'])] == original_history['attempts']
    assert history['attempts'][-1]['outcome'] == 'ACKNOWLEDGED'
    assert history['ownership']['cycle'] == 2
    assert len(history['replays']) == 1
    for delivery in receipt['deliveries']:
        detail = get('/api/v1/deliveries/' + delivery['deliveryId'])
        assert sql(f"SELECT count(*) FROM {delivery['destinationId']}.receiver_effects WHERE idempotency_key='{detail['idempotencyKey']}'") == '1'
    assert http(path + '/replays', {'requestId': str(uuid.uuid4()), 'expectedCycle': 2})[0] == 409
    restart_relay()
    assert http(path + '/replays', command) == (200, replay_receipt)
    assert get(path + '/history') == history
    Path('work/phase6-replay-evidence.json').write_text(json.dumps({
        'eventId': receipt['eventId'], 'deadLetter': dead, 'replayReceipt': replay_receipt,
        'delivery': delivered, 'history': history, 'siblingHistory': sibling,
        'concurrentStatuses': [code for code, _ in responses]}, indent=2))
    print('PASS: concurrent replay produced one cycle; recovery preserved requests, keys, siblings and effects', flush=True)
    print('PASS: original replay receipt still resolves after success and a second process restart', flush=True)
finally:
    subprocess.run(compose + ['up', '-d', '--wait', '--wait-timeout', '120'], check=True)
