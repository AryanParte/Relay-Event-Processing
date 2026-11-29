#!/usr/bin/env python3
"""Exercise real local receiver outage/recovery and persisted retry scheduling.
Requires running Compose and Python3. Creates synthetic records and restores inventory.
"""
import json, subprocess, time, urllib.request, uuid
from pathlib import Path
root=Path(__file__).resolve().parents[1]
import os
os.chdir(root)
env=dict(line.split('=',1) for line in Path('deploy/.env').read_text().splitlines() if '=' in line and not line.startswith('#'))
port=int(env.get('RELAY_PORT','8080'))
compose=['docker','compose','--env-file','deploy/.env','-f','deploy/compose.yaml']
def get(path):
 with urllib.request.urlopen(f'http://127.0.0.1:{port}{path}',timeout=5) as r:return json.load(r)
def sql(text):
 return subprocess.check_output(compose+['exec','-T','postgres','psql','-U','relay_admin','-d','relay_platform','-At','-v','ON_ERROR_STOP=1','-c',text],text=True).strip()
receipts=[]
try:
 subprocess.run(compose+['stop','inventory'],check=True)
 for _ in range(4):
  event=json.loads(Path('examples/order-created.json').read_text());event['id']='retry-'+str(uuid.uuid4());event['data']['orderId']=event['id']
  request=urllib.request.Request(f'http://127.0.0.1:{port}/api/v1/events',data=json.dumps(event).encode(),headers={'Content-Type':'application/cloudevents+json'})
  with urllib.request.urlopen(request,timeout=5) as r:assert r.status==202;receipts.append(json.load(r))
 for _ in range(100):
  snapshot=get('/api/v1/destinations')
  inventory=next(d for d in snapshot['destinations'] if d['destinationId']=='inventory')
  if inventory['circuitState']=='OPEN':break
  time.sleep(.1)
 assert inventory['circuitState']=='OPEN',snapshot
 for _ in range(40):
  current=[get('/api/v1/events/'+r['eventId']) for r in receipts]
  if all(next(d for d in r['deliveries'] if d['destinationId']=='notifications')['status']=='DELIVERED' for r in current):break
  time.sleep(.1)
 assert all(next(d for d in r['deliveries'] if d['destinationId']=='notifications')['status']=='DELIVERED' for r in current)
 print('PASS: real inventory outage opens circuit while notifications deliver',flush=True)
 subprocess.run(compose+['start','inventory'],check=True)
 for _ in range(240):
  current=[get('/api/v1/events/'+r['eventId']) for r in receipts]
  if all(r['status']=='DELIVERED' for r in current):break
  time.sleep(.25)
 assert all(r['status']=='DELIVERED' for r in current),current
 for receipt in current:
  for delivery in receipt['deliveries']:
   history=get('/api/v1/deliveries/'+delivery['deliveryId']+'/history')
   assert history['ownership']['attempts_reserved']<=history['ownership']['max_attempts']
   if delivery['destinationId']=='inventory':
    assert any(a['outcome']=='UNKNOWN' for a in history['attempts']),history
    assert history['attempts'][-1]['outcome']=='ACKNOWLEDGED'
   detail=get('/api/v1/deliveries/'+delivery['deliveryId'])
   assert sql(f"SELECT count(*) FROM {delivery['destinationId']}.receiver_effects WHERE idempotency_key='{detail['idempotencyKey']}'")=='1'
 Path('work/phase5-retry-evidence.json').write_text(json.dumps({'events':current,'destinations':get('/api/v1/destinations')},indent=2))
 print('PASS: automatic retry recovery delivers all destinations within budgets with one effect per stable key',flush=True)
finally:
 subprocess.run(compose+['up','-d','--wait','--wait-timeout','120'],check=True)
