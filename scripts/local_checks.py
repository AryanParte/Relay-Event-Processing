"""Shared, local-only HTTP and read-side ledger helpers for phase9 checks."""
import base64
import json
import os
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
ENV = dict(line.split('=', 1) for line in Path('deploy/.env').read_text().splitlines()
           if '=' in line and not line.startswith('#'))
COMPOSE = ['docker', 'compose', '--env-file', 'deploy/.env', '-f', 'deploy/compose.yaml']
PORT = int(ENV.get('RELAY_PORT', '8080'))
RECEIVERS = {'inventory': int(ENV.get('INVENTORY_PORT', '8081')),
             'notifications': int(ENV.get('NOTIFICATIONS_PORT', '8082'))}


def api(path, data=None, method=None, port=PORT, headers=None, timeout=10):
    request_headers = {'Content-Type': 'application/json'}
    request_headers.update(headers or {})
    body = data if isinstance(data, bytes) else json.dumps(data).encode() if data is not None else None
    request = urllib.request.Request(f'http://127.0.0.1:{port}{path}', data=body,
                                     method=method, headers=request_headers)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, json.load(response)


def get(path):
    return api('/api/v1' + path)[1]


def sql(statement):
    return subprocess.check_output(COMPOSE + ['exec', '-T', 'postgres', 'psql', '-U', 'relay_admin',
        '-d', 'relay_platform', '-At', '-v', 'ON_ERROR_STOP=1', '-c', statement], text=True, timeout=15).strip()


def literal(value):
    return "'" + str(value).replace("'", "''") + "'"


def wait(read, condition, label, timeout=90, interval=.25):
    end = time.monotonic() + timeout
    last = None
    while time.monotonic() < end:
        try:
            last = read()
            if condition(last):
                return last
        except (urllib.error.URLError, TimeoutError, ConnectionError) as error:
            last = type(error).__name__
        time.sleep(interval)
    raise AssertionError(f'Timed out waiting for {label}: {str(last)[:500]}')


def ready(service='relay'):
    port = PORT if service == 'relay' else RECEIVERS[service]
    return wait(lambda: api('/actuator/health/readiness', port=port)[1],
                lambda result: result['status'] == 'UP', service + ' readiness', timeout=120)


def mode(value, destination='inventory'):
    return api(f'/api/v1/demo/destinations/{destination}/mode?value={value}', method='PUT')[1]


def event(source, prefix='fault'):
    identifier = prefix + '-' + str(uuid.uuid4())
    return {'specversion': '1.0', 'id': identifier, 'source': source,
            'type': 'dev.relay.order.created.v1', 'datacontenttype': 'application/json',
            'dataschema': 'urn:relay:schema:order-created:1',
            'data': {'orderId': identifier, 'customerId': 'local-check', 'items': [{'sku': 'SKU-RELAY', 'quantity': 1}]}}


def submit(source, prefix='fault'):
    code, receipt = api('/api/v1/events', event(source, prefix), headers={'Content-Type': 'application/cloudevents+json'})
    assert code == 202
    return receipt


def delivery(receipt, destination='inventory'):
    return next(d['deliveryId'] for d in receipt['deliveries'] if d['destinationId'] == destination)


def history(identifier):
    return get('/deliveries/' + identifier + '/history')


def delivered(receipt):
    return wait(lambda: get('/events/' + receipt['eventId']), lambda e: e['status'] == 'DELIVERED', 'event delivery')


def effects(receipt):
    result = {}
    for d in receipt['deliveries']:
        detail = get('/deliveries/' + d['deliveryId'])
        count = int(sql(f"SELECT count(*) FROM {d['destinationId']}.receiver_effects WHERE idempotency_key={literal(detail['idempotencyKey'])}"))
        assert count == 1, (d['destinationId'], count)
        result[d['destinationId']] = count
    return result


def repeat_receiver(identifier, destination='inventory', timeout=2):
    detail = get('/deliveries/' + identifier)
    frozen = base64.b64decode(sql(f"SELECT encode(request_body,'base64') FROM relay.deliveries WHERE id={literal(identifier)}::uuid"))
    return api(detail['preparedRequest']['path'], frozen, port=RECEIVERS[destination], timeout=timeout,
               headers={'Content-Type': detail['preparedRequest']['contentType'], 'Idempotency-Key': detail['idempotencyKey']})
