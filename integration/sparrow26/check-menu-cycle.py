"""Exercise visible menu clicks in an already started temporary device session.

Requires run-menu-session.py --experimental. Leaves USB PD selected for teardown;
the controller's final result independently verifies the process and disk hashes.
"""
from pathlib import Path
import argparse
import json
import sys
import time
import uuid

parser = argparse.ArgumentParser()
parser.add_argument('--slot', type=int, choices=range(1, 5), default=1)
parser.add_argument('--leave-spinner', action='store_true')
args = parser.parse_args()
base = Path(__file__).resolve().parents[2] / 'build/menu-probe'
out = Path(json.loads((base / 'current-session.json').read_text())['directory'])
if out.resolve().parent != base.resolve():
    raise SystemExit('Invalid session directory')
if not json.loads((out / 'result.json').read_text()).get('controller_active'):
    raise SystemExit('No active menu controller')
checks = []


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


def state(selected, label):
    time.sleep(0.6)  # Let native binding / ViewPager layout settle.
    value = command('status')
    if value['errors']:
        raise RuntimeError(str(value['errors']))
    assert value['javaMethodHooks'] == 0
    actual = [x['slot'] for x in value['slots'] if x['selected']]
    assert actual == selected, 'Selected slots: expected ' + str(selected) + ', got ' + str(actual)
    assert all(x['stockType'] == 'Decode_Parallel' and not x['stockOn'] for x in value['slots'])
    assert any(v['text'] == label for v in value['views']), 'Missing visible label: ' + label
    checks.append({'selected_slots': selected, 'visible_label': label, 'errors': []})
    return value


try:
    initial = command('install')
    assert not initial['errors'] and initial['javaMethodHooks'] == 0
    assert all(x['stockType'] == 'Decode_Parallel' and not x['stockOn'] for x in initial['slots']), 'Test expects the original off/Parallel state'
    command('open', args.slot)
    state([], 'Parallel')
    choices = command('choices')
    assert len(choices) == 10 and choices[-1]['label'] == 'USB PD'
    time.sleep(0.6)
    choices_image = command('screenshot')
    command('clickchoice', 'USB PD')
    state([args.slot], 'USB PD')
    selected_image = command('screenshot')
    # Native binding creates/reuses pages; exercise a different tab and return.
    command('open', args.slot % 4 + 1)
    state([args.slot], 'Parallel')
    command('open', args.slot)
    state([args.slot], 'USB PD')
    command('choices')
    time.sleep(0.6)
    command('clickchoice', 'Parallel')
    state([], 'Parallel')
    command('choices')
    time.sleep(0.6)
    command('clickchoice', 'USB PD')
    state([args.slot], 'USB PD')
    if args.leave_spinner:
        command('choices')
    report = {'ui_cycle_passed': True, 'slot': args.slot, 'checks': checks,
              'choice_screenshot': choices_image, 'selected_screenshot': selected_image,
              'teardown_with_usb_pd_selected': True, 'teardown_with_spinner_open': args.leave_spinner}
except Exception as error:
    report = {'ui_cycle_passed': False, 'checks': checks, 'error': str(error)}
finally:
    (out / 'cycle-checks.json').write_text(json.dumps(report, indent=2) + '\n')
    (out / 'stop').touch()
print(json.dumps(report, indent=2))
if not report['ui_cycle_passed']:
    sys.exit(1)
