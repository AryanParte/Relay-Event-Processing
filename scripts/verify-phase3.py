#!/usr/bin/env python3
"""Integration checks against the running local Compose stack; preserves test records."""
import concurrent.futures
import json
import time
import uuid
import urllib.request
import urllib.error
from pathlib import Path

def call(port,path,body=None,headers=None,expected=200):
    req=urllib.request.Request(f'http://127.0.0.1:{port}{path}', data=body,headers=headers or {})
    try: response=urllib.request.urlopen(req,timeout=10)
    except urllib.error.HTTPError as e: response=e
    with response:
        data=response.read()
        assert response.status==expected,(response.status,data)
        return json.loads(data) if data else None

env=dict(line.split('=',1) for line in Path('deploy/.env').read_text().splitlines() if '=' in line and not line.startswith('#'))
relay=int(env.get('RELAY_PORT','8080'))
receivers={'inventory':int(env.get('INVENTORY_PORT','8081')),'notifications':int(env.get('NOTIFICATIONS_PORT','8082'))}
event=json.loads(Path('examples/order-created.json').read_text())
event['id']='phase3-'+str(uuid.uuid4())
body=json.dumps(event).encode()
receipt=call(relay,'/api/v1/events',body,{'Content-Type':'application/cloudevents+json'},202)
for _ in range(100):
    current=call(relay,'/api/v1/events/'+receipt['eventId'])
    if current['status']=='DELIVERED': break
    time.sleep(.2)
assert current['status']=='DELIVERED',current
snapshots=[]
for delivery in current['deliveries']:
    detail=call(relay,'/api/v1/deliveries/'+delivery['deliveryId'])
    assert detail['lastOutcome']=='ACKNOWLEDGED' and detail['lastHttpStatus']==200,detail
    port=receivers[detail['destinationId']]
    effects=call(port,'/api/v1/effects')
    effect=next(e for e in effects if e['idempotencyKey']==detail['idempotencyKey'])
    # Direct concurrent requests use their own stable exact body to test the receiver contract.
    request=detail['preparedRequest']; key='direct-'+str(uuid.uuid4())
    raw=json.dumps(request['body']).encode()
    headers={'Content-Type':request['contentType'],'Idempotency-Key':key}
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        results=list(pool.map(lambda _:call(port,request['path'],raw,headers),range(8)))
    assert all(r==results[0] for r in results)
    matching=[e for e in call(port,'/api/v1/effects') if e['idempotencyKey']==key]
    assert len(matching)==1
    changed=json.loads(raw)
    if detail['destinationId']=='inventory': changed['items'][0]['quantity']+=1
    else: changed['data']['items'][0]['quantity']+=1
    call(port,request['path'],json.dumps(changed).encode(),headers,409)
    snapshots.append({'port':port,'path':request['path'],'body':raw.decode(),'headers':headers,'result':results[0]})
webhook_id='webhook-'+str(uuid.uuid4())
headers={'Content-Type':'application/json','X-Order-Event-Id':webhook_id}
first=call(relay,'/webhooks/orders',json.dumps(event['data']).encode(),headers,202)
second=call(relay,'/webhooks/orders',json.dumps(event['data']).encode(),headers,200)
assert first['eventId']==second['eventId'] and second['duplicate']
Path('work/phase3-receiver-snapshots.json').write_text(json.dumps(snapshots))
print('PASS: canonical delivery to both receivers, aggregate status, outcomes, 8 concurrent duplicates per receiver, conflicting key409, webhook normalization/deduplication')
