"""Send one command to the local, temporary menu-test controller."""
from pathlib import Path
import json
import sys
import time
import uuid

base = Path(__file__).resolve().parents[2] / 'build/menu-probe'
pointer = base / 'current-session.json'
out = Path(json.loads(pointer.read_text())['directory']) if pointer.exists() else base / 'session'
if out.resolve().parent != base.resolve():
    raise SystemExit('Invalid session directory')
state = json.loads((out / 'result.json').read_text())
if not state.get('controller_active'):
    raise SystemExit('No active menu-test controller')
method = sys.argv[1]
if method == 'stop':
    (out / 'stop').touch()
    print('Cleanup requested')
    raise SystemExit(0)
request_id = uuid.uuid4().hex[:12]
request = {'id': request_id, 'method': method, 'args': [json.loads(arg) for arg in sys.argv[2:]]}
pending = out / 'request.json'
if pending.exists():
    raise SystemExit('Another command is pending')
temporary = out / ('request-' + request_id + '.tmp')
temporary.write_text(json.dumps(request))
temporary.replace(pending)
response = out / ('response-' + request_id + '.json')
deadline = time.monotonic() + 45
while not response.exists() and time.monotonic() < deadline:
    time.sleep(0.1)
if not response.exists():
    raise SystemExit('Controller response timed out: ' + request_id)
result = json.loads(response.read_text())
print(json.dumps(result, ensure_ascii=True, indent=2))
if 'error' in result:
    raise SystemExit(1)
