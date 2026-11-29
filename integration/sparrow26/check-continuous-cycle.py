"""Device RUN-mode acceptance test with visible UI actions and active teardown.

Start run-menu-session.py --experimental first. While this test is live, generate
PD traffic twice (e.g. reconnect the sink in the same orientation, ten seconds apart).
"""
from pathlib import Path
import argparse,json,time,uuid
p=argparse.ArgumentParser()
p.add_argument('--timeout',type=int,default=300)
p.add_argument('--minimum-packet-records',type=int,default=2,choices=range(9))
args=p.parse_args()
if not 30<=args.timeout<=900:p.error('--timeout must be 30..900 seconds')
base=Path(__file__).resolve().parents[2]/'build/menu-probe'
out=Path(json.loads((base/'current-session.json').read_text())['directory'])
assert out.resolve().parent==base.resolve()
assert json.loads((out/'result.json').read_text())['controller_active']
def command(method, *arguments):
    request_id = uuid.uuid4().hex[:12]
    pending = out / 'request.json'
    if pending.exists():
        raise RuntimeError('Another command is pending')
    temporary = out / ('request-' + request_id + '.tmp')
    temporary.write_text(json.dumps({'id': request_id, 'method': method, 'args': arguments}))
    temporary.replace(pending)
    reply = out / ('response-' + request_id + '.json')
    deadline = time.monotonic() + 45
    while not reply.exists() and time.monotonic() < deadline:
        time.sleep(0.1)
    response = json.loads(reply.read_text())
    if 'error' in response:
        raise RuntimeError(method + ': ' + response['error'])
    return response['result']


def save(name,value):
 (out/name).write_text(json.dumps(value,indent=2)+'\n')

manifest={'packetScreens':[]}
try:
 initial=command('install');assert not initial['errors']
 command('open',1);time.sleep(.5);command('choices');time.sleep(.5)
 command('clickchoice','USB PD');time.sleep(.5);command('live')
 deadline=time.monotonic()+args.timeout;ready=False;seen=set()
 while time.monotonic()<deadline:
  time.sleep(2);s=command('status');r=s['captureReport']
  assert not s['errors'] and not r.get('error') and not r.get('restoreError'),r
  if not ready and r.get('records',0)>=5:
   ready=True;save('continuous-initial.json',s)
   print('RUN capture ready; generate PD traffic twice.',flush=True)
  for c in r.get('recentPacketCaptures',[]):
   if c['validFrames'] and c['recordId'] not in seen:
    seen.add(c['recordId']);name='continuous-packets-'+str(len(seen))+'.json';save(name,s)
    manifest['packetScreens'].append({'recordId':c['recordId'],'state':name,'image':command('screenshot')})
    print('CRC-valid packet record',len(seen),c['recordId'],flush=True)
  if ready and r['records']>=10 and len(seen)>=args.minimum_packet_records:break
 else:raise RuntimeError('Insufficient distinct PD records during RUN')
 save('continuous-before-stop.json',command('status'))
 command('stoplive');deadline=time.monotonic()+25
 while time.monotonic()<deadline:
  time.sleep(.5);s=command('status')
  if not s['captureBusy']:
   assert s['captureReport']['measurementSettingsRestored']
   assert not s['captureReport'].get('restoreError')
   save('continuous-normal-stop.json',s);break
 else:raise RuntimeError('Stop Live did not restore settings')
 command('live');deadline=time.monotonic()+40
 while time.monotonic()<deadline:
  time.sleep(1);s=command('status');r=s['captureReport']
  assert not r.get('error'),r
  if r.get('records',0)>=3:
   assert s['captureBusy'] and r['active'];save('continuous-before-active-detach.json',s)
   manifest['activeDetachScreen']=command('screenshot');break
 else:raise RuntimeError('Restarted stream did not advance')
 manifest['passedBeforeDetach']=True
finally:
 save('continuous-test.json',manifest)
 (out/'stop').touch()
