"""Exercise native Decode controls and passive acquisition; no acquisition writes.

Start run-menu-session.py --experimental first. Configure the scope normally for
PD traffic before this test. The controller always receives a cleanup request.
"""
from pathlib import Path
import argparse,json,time,uuid

p=argparse.ArgumentParser()
p.add_argument('--wait-packets',type=int,default=0,help='Seconds to wait for a real CRC-valid record (0 skips traffic assertion).')
args=p.parse_args()
if not 0<=args.wait_packets<=900:p.error('wait-packets must be 0..900')
base=Path(__file__).resolve().parents[2]/'build/menu-probe'
out=Path(json.loads((base/'current-session.json').read_text())['directory'])
assert out.resolve().parent==base.resolve()
assert json.loads((out/'result.json').read_text())['controller_active']

def command(method,*arguments):
    ident=uuid.uuid4().hex[:12];pending=out/'request.json'
    if pending.exists():raise RuntimeError('Another command is pending')
    tmp=out/('request-'+ident+'.tmp');tmp.write_text(json.dumps(dict(id=ident,method=method,args=arguments)));tmp.replace(pending)
    reply=out/('response-'+ident+'.json');end=time.monotonic()+45
    while not reply.exists() and time.monotonic()<end:time.sleep(.1)
    value=json.loads(reply.read_text())
    if 'error' in value:raise RuntimeError(value['error'])
    return value['result']

def save(name,value):
    (out/name).write_text(json.dumps(value,indent=2)+'\n')

def status(name):
    value=command('status')
    assert not value['errors'],value['errors']
    assert not value['decodeReport'].get('error'),value['decodeReport']
    assert not value['decodeReport'].get('controlCommands'),value['decodeReport']
    assert all(not s['stockOn'] and s['stockType']=='Decode_Parallel' for s in value['slots'])
    save(name+'.json',value)
    return value

def select(slot):
    command('open',slot);time.sleep(.3);choices=command('choices');time.sleep(.4)
    assert any(x['label']=='USB PD' for x in choices)
    command('clickchoice','USB PD')

manifest={}
try:
    initial=command('install');assert not initial['errors'];save('decode-ui-initial.json',initial)
    assert all(not s['stockOn'] and s['stockType']=='Decode_Parallel' for s in initial['slots'])
    select(1)
    command('control','source');time.sleep(.3);command('pick','D1')
    for fmt in ['Dec','Bin','ASCII','Hex']:
        command('control','format');time.sleep(.3);command('pick',fmt)
        assert status('decode-ui-format-'+fmt)['slots'][0]['format']==fmt
    command('control','on');command('control','table');time.sleep(2)
    s=status('decode-ui-on');assert s['slots'][0]['usbPdOn'] and s['slots'][0]['source']==1
    assert s['slots'][0]['eventTable'] and s['busDisplayVisible']
    manifest['menuImage']=command('screenshot')
    command('control','label');assert not status('decode-ui-label-off')['slots'][0]['label']
    command('control','label')
    select(2);command('control','source');time.sleep(.3);command('pick','D0');command('control','on');time.sleep(2)
    s=status('decode-ui-two-slots');assert s['slots'][0]['usbPdOn'] and s['slots'][1]['usbPdOn']
    command('choices');time.sleep(.4);command('clickchoice','Parallel');time.sleep(1)
    s=status('decode-ui-native-return');assert not s['slots'][1]['selected'] and not s['slots'][1]['usbPdOn']
    assert s['slots'][0]['usbPdOn']
    command('open',1);time.sleep(.4);command('hide');time.sleep(.4)
    s=status('decode-ui-popup-closed');assert s['busDisplayVisible']
    print('DECODE_UI_READY: D1 enabled; generate PD traffic.',flush=True)
    if args.wait_packets:
        end=time.monotonic()+args.wait_packets
        while time.monotonic()<end:
            time.sleep(2);s=command('status');assert not s['errors'] and not s['decodeReport'].get('error')
            records=s['decodeReport'].get('packetRecords',[])
            if any(r['validFrames']>0 for r in records):
                save('decode-ui-packets.json',s);manifest['packetImage']=command('screenshot');break
        else:raise RuntimeError('No CRC-valid device record before timeout')
    command('open',1);time.sleep(.4);command('control','on');time.sleep(1)
    s=status('decode-ui-off');assert not s['slots'][0]['usbPdOn'] and not s['busDisplayVisible']
    command('control','on');time.sleep(2)
    s=status('decode-ui-active-detach');assert s['slots'][0]['usbPdOn']
    manifest['passedBeforeDetach']=True
finally:
    save('decode-ui-test.json',manifest);(out/'stop').touch()
print(json.dumps(manifest,indent=2))
