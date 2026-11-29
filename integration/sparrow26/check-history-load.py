"""Check UI responsiveness and native accumulated CSV export in a temporary session.

Run host PacketHistoryTest stress before loading. Start run-menu-session.py
--experimental, then setup with a stock-OFF slot. Configure acquisition separately.
watch exercises real Decode controls, saves native CSVs and watches the UI queue
for the requested seconds. A failed responsiveness check requests temporary cleanup.
No synthetic packets are inserted in the instrument's decode results.
"""
from pathlib import Path
import argparse,csv,hashlib,io,json,shlex,subprocess,time,uuid,zlib

p=argparse.ArgumentParser(description=__doc__)
p.add_argument('phase',choices=['setup','watch','export','detach'])
p.add_argument('--slot',type=int,default=1,choices=range(1,5))
p.add_argument('--seconds',type=int,default=1200)
a=p.parse_args();root=Path(__file__).resolve().parents[2];base=root/'build/menu-probe'
out=Path(json.loads((base/'current-session.json').read_text())['directory']);assert out.resolve().parent==base.resolve()
assert json.loads((out/'result.json').read_text())['controller_active']
adb=[str(root/'build/inspection/platform-tools/adb.exe'),'-P','5044','-s','192.168.0.242:55555']

def command(method,*args):
 ident=uuid.uuid4().hex[:12];pending=out/'request.json'
 if pending.exists():raise RuntimeError('Another request is pending')
 temp=out/('request-'+ident+'.tmp');temp.write_text(json.dumps(dict(id=ident,method=method,args=args)));temp.replace(pending)
 reply=out/('response-'+ident+'.json');end=time.monotonic()+35
 while not reply.exists() and time.monotonic()<end:time.sleep(.05)
 if not reply.exists():raise TimeoutError('Controller response did not arrive')
 response=json.loads(reply.read_text())
 if 'error' in response:raise RuntimeError(response['error'])
 return response['result']

def save(name,value):
 (out/name).write_text(json.dumps(value,indent=2)+'\n')

def health():
 h=command('health');assert not h['errors'] and not h['decodeError'],h
 assert h['pid']==json.loads((out/'before.json').read_text())['sparrow_pid_before']
 assert h['uiQueueMillis']<1000 and h['maxRefreshMillis']<1000 and h['maxRefreshQueueMillis']<1000,h
 return h

def export(label):
 command('cancelexport');command('open',a.slot)
 before=health();command('control','export');samples=[]
 for _ in range(80):
  h=health();samples.append(h)
  if h['export'].get('saveShowing'):break
  time.sleep(.1)
 assert h['export'].get('saveShowing'),h
 assert h['export']['writerThread']=='USB-PD-CSV'
 save('history-'+label+'-dialog.json',command('status'));save('history-'+label+'-image.json',command('screenshot'))
 # The open Save dialog freezes an old immutable handle while decoding continues.
 time.sleep(2);after=health();assert after['export']['rows']==h['export']['rows']
 assert after['export']['sha256']==h['export']['sha256']
 s=command('savecsv');save('history-'+label+'-saved.json',s);e=s['export'];f=e['savedFiles'][0]
 data=subprocess.check_output(adb+['exec-out','cat '+shlex.quote(f['path'])],timeout=20)
 assert hashlib.sha256(data).hexdigest()==f['sha256']==e['sha256']
 rows=list(csv.DictReader(io.StringIO(data.decode('utf-8-sig'),newline='')))
 assert len(rows)==e['rows'] and len({r['record_id'] for r in rows})==e['recordCount']
 good=0
 for r in rows:
  assert r['record_state_at_export']=='accumulated' and r['channel']=='D1'
  wire=bytes.fromhex(r['wire_hex'][2:])
  if r['status']=='OK' and len(wire)>=6:assert zlib.crc32(wire[:-4])==int.from_bytes(wire[-4:],'little');good+=1
 (out/('history-'+label+'.csv')).write_bytes(data)
 summary=dict(label=label,rows=len(rows),records=e['recordCount'],crcVerified=good,writerMillis=e['writerMillis'],
              writerThread=e['writerThread'],sha256=e['sha256'],devicePath=f['path'],bytes=len(data),historyFull=e['historyFull'],
              frozenSnapshotStable=True,uiQueueWhileWriting=[s['uiQueueMillis'] for s in samples])
 save('history-'+label+'-verification.json',summary)
 command('cancelexport');command('hide');print('EXPORT',json.dumps(summary),flush=True)
 return summary

if a.phase=='setup':
 s=command('install');save('history-initial.json',s);assert not s['slots'][a.slot-1]['stockOn']
 command('open',a.slot);command('choices');time.sleep(.3);command('clickchoice','USB PD')
 s=command('status');assert s['slots'][a.slot-1]['selected']
 command('control','source');time.sleep(.3);command('pick','D1');command('control','on');command('control','table');command('hide')
 save('history-ready.json',command('status'));print('HISTORY_READY',str(out),flush=True)
elif a.phase=='export':export('manual')
elif a.phase=='detach':
 save('history-active-detach.json',command('status'));(out/'stop').touch();print('Cleanup requested',flush=True)
else:
 samples=[];exports=[];began=time.monotonic();last_action=began-60;next_export=began+120;actions=0;menu_open=False
 try:
  while time.monotonic()-began<a.seconds:
   h=health();h['elapsedSeconds']=round(time.monotonic()-began,3);samples.append(h)
   save('history-load-samples.json',samples)
   log=h['logs'][a.slot-1]
   if time.monotonic()-last_action>=60:
    command('open',a.slot);command('control','format');time.sleep(.1);command('pick','Bin' if actions%2 else 'Hex')
    command('control','label');command('control','label')
    if actions%2:command('hide');menu_open=False
    else:menu_open=True
    actions+=1;last_action=time.monotonic()
    print('LOAD',json.dumps(dict(elapsed=h['elapsedSeconds'],log=log,uiQueueMillis=h['uiQueueMillis'],
          maxRefreshMillis=h['maxRefreshMillis'],maxRefreshQueueMillis=h['maxRefreshQueueMillis'],controlRounds=actions)),flush=True)
   if time.monotonic()>=next_export and log['packets']>0:
    exports.append(export('load-'+str(len(exports)+1)));next_export=time.monotonic()+300
   time.sleep(4)
  if health()['logs'][a.slot-1]['packets']>0:exports.append(export('final'))
  final=health();save('history-load-result.json',dict(passed=True,elapsedSeconds=time.monotonic()-began,samples=len(samples),
      controlRounds=actions,exports=exports,final=final,maxPingQueueMillis=max(h['uiQueueMillis'] for h in samples)))
  save('history-final.json',command('status'));save('history-final-image.json',command('screenshot'))
  print('HISTORY_LOAD_PASSED',json.dumps(final),flush=True)
 except BaseException:
  (out/'stop').touch();raise
