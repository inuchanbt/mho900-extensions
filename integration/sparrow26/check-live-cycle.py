"""Exercise the visible USB PD capture button in an active temporary session.

Start run-menu-session.py --experimental first. This script always requests cleanup.
Use --wait-seconds 120 --first-channel 1 while reconnecting an otherwise idle CC2 link.
"""
from pathlib import Path
import argparse,json,time,uuid
parser=argparse.ArgumentParser()
parser.add_argument('--wait-seconds',type=int,default=4,choices=range(1,121),metavar='1..120')
parser.add_argument('--first-channel',type=int,choices=[0,1],default=0)
parser.add_argument('--allow-idle',action='store_true')
args=parser.parse_args()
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


try:
 initial=command('install'); assert not initial['errors']
 command('open',1);time.sleep(.5)
 choices=command('choices');assert choices[-1]['label']=='USB PD'
 time.sleep(.5);command('clickchoice','USB PD');time.sleep(.5)
 previous=command('capturereport').get('sequence',0)
 command('capture',args.wait_seconds,args.first_channel)
 deadline=time.monotonic()+args.wait_seconds*(2-args.first_channel)+40
 while time.monotonic()<deadline:
  time.sleep(2);state=command('status')
  assert not state['errors']
  report=state['captureReport']
  if state['captureBusy'] or report.get('sequence',0)<=previous:continue
  record=out/('live-capture-'+str(report['sequence'])+'.json')
  record.write_text(json.dumps(report,indent=2)+'\n')
  image=command('screenshot')
  assert not report.get('error') and not report.get('restoreError'),report
  assert report['measurementSettingsRestored']
  assert report['capture']['fresh']
  assert args.allow_idle or report['capture']['validFrames']>0,'No CRC-valid PD traffic captured'
  assert any('Captured CC1 / CC2:' in v['text'] for v in state['views'])
  print(json.dumps({'report':str(record),'screenshot':image,'summary':report['capture']['summary']}))
  break
 else:raise RuntimeError('Acquisition did not complete')
finally:
 (out/'stop').touch()
