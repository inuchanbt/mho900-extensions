"""Exercise packet selection/Jump through the active temporary UI controller.

Start run-menu-session.py --experimental first. setup installs the extension.
For jump, use a stopped CC2 record containing Request and PS_RDY at 1 ms/div.
run-reject needs RUN; stale-reject needs STOP on a replaced record. These phase
preconditions are configured separately. SCPI here only queries actual axis/state.
detach requests full cleanup. Never replaces the APK or registers startup code.
"""
from pathlib import Path
import argparse,json,time,socket,math,uuid
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('phase',choices=['setup','jump','run-reject','stale-reject','detach'])
args=parser.parse_args()
base=Path(__file__).resolve().parents[2]/'build/menu-probe'
out=Path(json.loads((base/'current-session.json').read_text())['directory'])
assert out.resolve().parent==base.resolve()
assert json.loads((out/'result.json').read_text())['controller_active']
def command(method,*arguments):
 ident=uuid.uuid4().hex[:12];pending=out/'request.json'
 if pending.exists():raise RuntimeError('Another request is pending')
 tmp=out/('request-'+ident+'.tmp');tmp.write_text(json.dumps(dict(id=ident,method=method,args=arguments)));tmp.replace(pending)
 reply=out/('response-'+ident+'.json');end=time.monotonic()+45
 while not reply.exists() and time.monotonic()<end:time.sleep(.1)
 if not reply.exists():raise TimeoutError('Controller response timed out')
 value=json.loads(reply.read_text())
 if 'error' in value:raise RuntimeError(value['error'])
 return value['result']
def save(name,value):
 (out/name).write_text(json.dumps(value,indent=2)+'\n')

def snap(name,image=False):
 s=command('status');save('jump-'+name+'.json',s)
 assert not s['errors'] and not s['decodeReport'].get('error'),s.get('errors')
 if image:save('jump-'+name+'-image.json',command('screenshot'))
 return s

def native(name):
 with socket.create_connection(('192.168.0.242',5555),5) as sock:
  sock.settimeout(5);stream=sock.makefile('rb');result={}
  for q in [':TIM:OFFS?',':TIM:SCAL?',':TRIG:STAT?']:
   sock.sendall((q+'\n').encode());result[q]=stream.readline().decode().strip()
 save('jump-'+name+'-scpi.json',result);return result

phase=args.phase
if phase=='setup':
 save('jump-initial.json',command('install'));command('open',1);command('choices');time.sleep(.3);command('clickchoice','USB PD')
 command('control','source');time.sleep(.3);command('pick','D1');command('control','on');command('control','table');command('hide');time.sleep(2)
 s=snap('ready',True);print('Ready',s['pid'],s['navigation'],flush=True)
elif phase=='jump':
 s=snap('packets');record=s['decodeReport']['packetRecords'][0]
 assert len(record['frames'])>=6
 for label,method in [('PS_RDY','table'),('Request','native')]:
  s=command('status');r=s['decodeReport']['packetRecords'][0];index=next(i for i,f in enumerate(r['frames']) if f['message']==label)
  command('tablerow',1,index);s=snap('selected-'+label,True)
  assert s['navigation']['slots'][0]['jumpEnabled'],s['navigation']
  before=native('before-'+label)
  if method=='table':command('tablejump',1)
  else:command('open',1);command('control','jump')
  time.sleep(1);s=snap(label,True);actual=native('after-'+label)
  request=s['navigation']['history'][-1];target=int(request['targetFemtoseconds'])*1e-15
  assert request['status']=='requested',request
  assert math.isclose(float(actual[':TIM:OFFS?']),target,rel_tol=1e-7,abs_tol=1e-12),(actual,request)
  assert actual[':TIM:SCAL?']==before[':TIM:SCAL?'] and actual[':TRIG:STAT?']=='STOP'
  assert int(s['annotations']['offsetFemtoseconds'])==int(request['targetFemtoseconds'])
  selected=[a for a in s['annotations']['annotations'] if a.get('selected')]
  assert len(selected)==1,(label,selected)
  a=selected[0];x,_,width,_=s['annotations']['plot'];assert abs((a['xStart']+a['xEnd'])/2-(x+width/2))<.1,a
  assert len(s['decodeReport']['packetRecords'][0]['frames'])>=6
  print('Jump passed',label,actual[':TIM:OFFS?'],'selected pixel center',(a['xStart']+a['xEnd'])/2,flush=True)
elif phase in ['run-reject','stale-reject']:
 s=snap(phase+'-before',True);nav=s['navigation']['slots'][0];assert not nav['jumpEnabled'],nav
 expected='Stop acquisition' if phase=='run-reject' else 'Waveform replaced'
 assert expected in nav['unavailable'],nav
 before=native(phase+'-before');count=len(s['navigation']['history']);command('tablejump',1);time.sleep(.4);s=snap(phase+'-after');after=native(phase+'-after')
 assert before==after and len(s['navigation']['history'])==count
 print(phase,'passed:',nav['unavailable'],flush=True)
elif phase=='detach':
 snap('active-detach');(out/'stop').touch();print('Cleanup requested',flush=True)
else:raise SystemExit('Unknown phase')
