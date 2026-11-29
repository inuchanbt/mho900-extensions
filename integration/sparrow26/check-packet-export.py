"""Exercise the native Export/Save controls through a temporary session.

Start run-menu-session.py --experimental first. setup installs USB PD on D1,
with the stock Decode1 Bus Status already OFF.
hex needs a stopped D1 record with six CRC-valid packets; empty checks D0 then
returns to D1. formats saves Dec/Bin and prepares an ASCII snapshot. Separately
run acquisition until the record changes, then frozen-save saves that snapshot.
held saves the held table and leaves another Save dialog open. Restore any test
acquisition settings before detach, which requests full temporary cleanup.

Save uses the native dialog's current destination and creates new USBPD*.csv
files there. Saved files are kept. This script does not set acquisition or boot
configuration and does not replace the APK. Offline verification is separate.
"""
from pathlib import Path
import argparse,csv,hashlib,io,json,math,shlex,subprocess,time,uuid,zlib

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('phase',choices=['setup','hex','empty','formats','frozen-save','held','detach'])
args=parser.parse_args()
root=Path(__file__).resolve().parents[2];base=root/'build/menu-probe'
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

def snapshot(name,image=False):
 s=command('status');save('export-'+name+'.json',s)
 assert not s['errors'] and not s['decodeReport'].get('error') and not s['export'].get('error'),s['export']
 if image:save('export-'+name+'-image.json',command('screenshot'))
 return s

def prepare(fmt,label):
 command('cancelexport');command('open',1);command('control','format');time.sleep(.3);command('pick',fmt)
 snapshot('before-'+label);command('control','export')
 for _ in range(40):
  time.sleep(.25);s=command('status')
  if not s['export']['busy']:break
 s=snapshot('dialog-'+label,True);assert s['export']['saveShowing'] and s['export']['state']=='save-dialog'
 return s

def save_file(label):
 s=command('savecsv');save('export-saved-'+label+'.json',s);save('export-saved-'+label+'-image.json',command('screenshot'))
 e=s['export'];f=e['savedFiles'][0];assert f['sha256']==e['sha256']
 remote=Path(f['path']);assert remote.name.startswith(e['prefix']) and remote.suffix=='.csv'
 data=subprocess.check_output([str(root/'build/inspection/platform-tools/adb.exe'),'-P','5044','-s','192.168.0.242:55555','exec-out','cat '+shlex.quote(f['path'])])
 assert hashlib.sha256(data).hexdigest()==e['sha256'];(out/('export-'+label+'.csv')).write_bytes(data)
 rows=list(csv.DictReader(io.StringIO(data.decode('utf-8-sig'),newline='')))
 before=json.loads((out/('export-ready.json' if label=='Hex' else 'export-before-'+label+'.json')).read_text())
 r=before['decodeReport']['packetRecords'][0];assert len(rows)==len(r['frames'])==6
 for row,frame in zip(rows,r['frames']):
  assert row['record_id']==r['sampleTimeStamp'] and row['message']==frame['message'] and row['status']==frame['status']
  assert row['record_state_at_export']==e['recordState'] and row['format']==e['format']
  assert math.isclose(float(row['start_s']),frame['startSeconds'],abs_tol=1e-12)
  assert math.isclose(float(row['end_s']),frame['endSeconds'],abs_tol=1e-12)
  assert row['wire_hex'].lower()=='0x'+frame['wireHex']
  wire=bytes.fromhex(frame['wireHex']);assert zlib.crc32(wire[:-4])==int.from_bytes(wire[-4:],'little')
  fmt=e['format'];display=''.join(chr(b) if 32<=b<=126 else '.' for b in wire) if fmt=='ASCII' else ' '.join(str(b) if fmt=='Dec' else f'{b:08b}' if fmt=='Bin' else f'{b:02X}' for b in wire)
  assert row['display_data']==fmt+': '+display
 print(json.dumps({'label':label,'file':f,'format':e['format'],'recordState':e['recordState'],'rows':len(rows),'match':True}),flush=True)

phase=args.phase
if phase=='setup':
 initial=command('install');save('export-initial.json',initial)
 assert not initial['slots'][0]['stockOn'],'Stock Decode1 must already be OFF; no native bus state was changed'
 command('open',1);command('choices');time.sleep(.3);command('clickchoice','USB PD');selected=command('status')
 assert selected['slots'][0]['selected'],'USB PD selection was not accepted'
 command('control','source');time.sleep(.3);command('pick','D1');command('control','on');command('control','table');time.sleep(2)
 s=snapshot('ready',True);print('Ready',s['pid'],s['slots'],flush=True)
elif phase=='hex':
 s=snapshot('ready',True);assert len(s['decodeReport']['packetRecords'][0]['frames'])==6
 prepare('Hex','Hex');save_file('Hex')
elif phase=='empty':
 command('cancelexport');command('open',1);command('control','source');time.sleep(.3);command('pick','D0');time.sleep(2)
 s=snapshot('empty');assert not s['decodeReport']['packetRecords']
 buttons=[v for v in s['views'] if v['text']=='Export'];assert buttons and not buttons[0]['enabled']
 command('control','source');time.sleep(.3);command('pick','D1');time.sleep(2);snapshot('input-restored')
elif phase=='formats':
 for fmt in ['Dec','Bin']:prepare(fmt,fmt);save_file(fmt)
 prepare('ASCII','ASCII-frozen');print('ASCII snapshot prepared; scope may now RUN before native Save.',flush=True)
elif phase=='frozen-save':
 s=snapshot('frozen-after-run');e=s['export'];current=s['decodeReport']['channels'][0]
 assert e['recordId']!=current['sampleTimeStamp'] and e['recordState']=='current'
 save_file('ASCII-frozen')
elif phase=='held':
 s=prepare('Hex','held');assert s['export']['recordState']=='held';save_file('held')
 prepare('Hex','pending-detach');print('Native Save dialog left open for cleanup verification.',flush=True)
elif phase=='detach':
 s=snapshot('active-detach',True);assert s['export']['saveShowing']
 (out/'stop').touch();print('Cleanup requested',flush=True)
