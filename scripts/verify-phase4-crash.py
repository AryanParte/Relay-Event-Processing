#!/usr/bin/env python3
"""Kill a local Relay JVM after a real receiver commit, then recover through Compose.
Requires built JAR, JDK21 (JAVA_HOME or work toolchain), Python3 and running Compose.
Stops only Relay; preserves synthetic events, histories and effects. Restores Compose in finally.
"""
import http.server, json, os, subprocess, threading, time, urllib.request, uuid
from pathlib import Path

root=Path(__file__).resolve().parents[1];os.chdir(root)
env=dict(line.split('=',1) for line in Path('deploy/.env').read_text().splitlines() if '=' in line and not line.startswith('#'))
compose=['docker','compose','--env-file','deploy/.env','-f','deploy/compose.yaml']
committed=threading.Event();release=threading.Event();received={}
inventory=int(env.get('INVENTORY_PORT','8081')); relay=int(env.get('RELAY_PORT','8080'))
order='crash-'+str(uuid.uuid4())

def get(port,path):
 with urllib.request.urlopen(f'http://127.0.0.1:{port}{path}',timeout=5) as r:return json.load(r)
def sql(statement):
 return subprocess.check_output(compose+['exec','-T','postgres','psql','-U','relay_admin','-d','relay_platform','-At','-v','ON_ERROR_STOP=1','-c',statement],text=True).strip()
class Proxy(http.server.BaseHTTPRequestHandler):
 def log_message(self,*args):pass
 def do_POST(self):
  body=self.rfile.read(int(self.headers['Content-Length']))
  req=urllib.request.Request(f'http://127.0.0.1:{inventory}{self.path}',data=body,headers={'Content-Type':self.headers['Content-Type'],'Idempotency-Key':self.headers['Idempotency-Key']})
  with urllib.request.urlopen(req,timeout=5) as response:
   result=response.read();status=response.status
  if json.loads(body).get('orderId')==order:
   received.update(key=self.headers['Idempotency-Key'],result=json.loads(result));committed.set();release.wait(30)
  try:
   self.send_response(status);self.send_header('Content-Length',str(len(result)));self.end_headers();self.wfile.write(result)
  except (BrokenPipeError,ConnectionResetError):pass
proxy=http.server.ThreadingHTTPServer(('127.0.0.1',0),Proxy)
threading.Thread(target=proxy.serve_forever,daemon=True).start()
java=Path(os.environ.get('JAVA_HOME',str(root/'work/toolchains/zulu21.54.201-ca-jdk21.0.13.1-macosx_aarch64/Contents/Home')))/'bin/java'
process=None
try:
 subprocess.run(compose+['stop','relay'],check=True)
 appenv={**os.environ,'SPRING_DATASOURCE_URL':f"jdbc:postgresql://localhost:{env.get('POSTGRES_PORT','15432')}/relay_platform?currentSchema=relay",
  'SPRING_DATASOURCE_USERNAME':'relay','SPRING_DATASOURCE_PASSWORD':env['RELAY_DB_PASSWORD'],'RELAY_DISPATCH_ENABLED':'true','SERVER_PORT':'18080','SERVER_ADDRESS':'127.0.0.1',
  'RELAY_INVENTORY_URL':f'http://127.0.0.1:{proxy.server_port}','RELAY_NOTIFICATIONS_URL':f"http://127.0.0.1:{env.get('NOTIFICATIONS_PORT','8082')}",'RELAY_DISPATCH_POLL_MS':'5000'}
 with open('work/logs/phase4-crashed-jvm.log','w') as log:
  process=subprocess.Popen([str(java),'-Djdk.httpclient.disableRetryConnect=true','-Djdk.httpclient.enableAllMethodRetry=false','-jar','relay-app/target/relay-app-0.1.0-SNAPSHOT.jar'],env=appenv,stdout=log,stderr=subprocess.STDOUT)
  for _ in range(120):
   if process.poll() is not None:raise AssertionError('JVM exited; inspect phase4-crashed-jvm.log')
   try:
    if get(18080,'/actuator/health/readiness')['status']=='UP':break
   except Exception:pass
   time.sleep(.25)
  else:raise AssertionError('JVM did not become ready')
  event=json.loads(Path('examples/order-created.json').read_text());event['id']=order;event['data']['orderId']=order
  req=urllib.request.Request('http://127.0.0.1:18080/api/v1/events',data=json.dumps(event).encode(),headers={'Content-Type':'application/cloudevents+json'})
  with urllib.request.urlopen(req,timeout=5) as r:assert r.status==202;receipt=json.load(r)
  notification_id=next(d['deliveryId'] for d in receipt['deliveries'] if d['destinationId']=='notifications')
  sql(f"UPDATE relay.deliveries SET next_attempt_at=clock_timestamp()+interval '20 seconds' WHERE id='{notification_id}'")
  due_before=sql(f"SELECT next_attempt_at FROM relay.deliveries WHERE id='{notification_id}'")
  assert committed.wait(10),'Receiver never committed'
  process.kill();process.wait(timeout=5);release.set()
  inventory_id=next(d['deliveryId'] for d in receipt['deliveries'] if d['destinationId']=='inventory')
  assert sql(f"SELECT status FROM relay.deliveries WHERE id='{inventory_id}'")=='IN_FLIGHT'
  assert sql(f"SELECT outcome FROM relay.delivery_attempts WHERE delivery_id='{inventory_id}'")=='RESERVED'
  print('PASS: real JVM killed after receiver commit, before response/completion; durable reserved attempt preserved',flush=True)
 subprocess.run(compose+['up','-d','--wait','--wait-timeout','120'],check=True)
 assert sql(f"SELECT next_attempt_at FROM relay.deliveries WHERE id='{notification_id}'")==due_before
 for _ in range(200):
  current=get(relay,'/api/v1/events/'+receipt['eventId'])
  if current['status']=='DELIVERED':break
  time.sleep(.25)
 assert current['status']=='DELIVERED',current
 assert sql(f"SELECT next_attempt_at FROM relay.deliveries WHERE id='{notification_id}'")==due_before
 assert sql(f"SELECT count(*) FROM relay.delivery_attempts WHERE delivery_id='{notification_id}' AND reserved_at < '{due_before}'::timestamptz")=='0'
 print('PASS: persisted future due time survived restart and was respected by reservation',flush=True)
 history=get(relay,'/api/v1/deliveries/'+inventory_id+'/history')
 assert [a['outcome'] for a in history['attempts']]==['UNKNOWN','ACKNOWLEDGED'],history
 assert any(h['kind']=='LEASE_EXPIRED' for h in history['history'])
 assert sql(f"SELECT count(*) FROM inventory.receiver_effects WHERE idempotency_key='{received['key']}'")=='1'
 assert sql(f"SELECT id FROM inventory.receiver_effects WHERE idempotency_key='{received['key']}'")==received['result']['effectId']
 Path('work/phase4-crash-evidence.json').write_text(json.dumps({'receipt':current,'inventoryHistory':history,'receiver':received},indent=2))
 print('PASS: restarted Relay reclaimed lease, retained UNKNOWN attempt, delivered with same key and exactly one receiver effect',flush=True)
finally:
 release.set()
 if process is not None and process.poll() is None:process.kill();process.wait(timeout=5)
 proxy.shutdown();proxy.server_close()
 subprocess.run(compose+['up','-d','--wait','--wait-timeout','120'],check=True)
