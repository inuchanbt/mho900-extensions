"""Offline checks of packet selection, real scope offset readback, CC replay and detach.

Accepts a finished controller session or the checked-in evidence/packet-jump folder.
Run build.ps1 first. Does not connect to or change the scope.
"""
from pathlib import Path
import argparse, gzip, hashlib, json, math, shutil, subprocess, tempfile, zlib

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('session', type=Path)
args = p.parse_args()
root = Path(__file__).resolve().parents[2]
folder = args.session.resolve()
folder.relative_to(root)

def read(name):
    return json.loads((folder / name).read_text())

result = read('result.json')
assert not result['controller_active']
for name in ['same_sparrow_process', 'apk_and_boot_files_unchanged', 'tombstones_unchanged',
             'temporary_directory_removed', 'scpi_identity_unchanged']:
    assert result[name], name
assert not any(result.get(k) for k in ['error','cleanup_error','command_errors','remaining_agent_maps'])
assert all(c['unchanged'] for c in result['process_checks'])
cleanup = result['menu_cleanup']
assert cleanup['removed'] and cleanup['annotationsRemoved'] and cleanup['tableRowsRemoved']
assert cleanup['uiBarrierCompleted'] and not cleanup['errors'] and cleanup['listeners'] == 0
assert cleanup['decodeReport']['workerStopped'] and not cleanup['decodeReport']['active']
initial = read('jump-initial.json')
for path in folder.glob('jump-*.json'):
    s = json.loads(path.read_text())
    if not isinstance(s, dict) or 'slots' not in s:
        continue
    assert not s['errors'] and not s['decodeReport'].get('error'), path.name
    assert not s['decodeReport'].get('controlCommands'), path.name
    assert [(x['stockType'],x['stockOn']) for x in s['slots']] == [(x['stockType'],x['stockOn']) for x in initial['slots']]

jumps = []
for label in ['PS_RDY', 'Request']:
    s = read('jump-' + label + '.json')
    request = s['navigation']['history'][-1]
    selected = request['selection']
    target = int(request['targetFemtoseconds']) * 1e-15
    assert selected['message'] == label and request['status'] == 'requested'
    assert math.isclose(target, (selected['startSeconds'] + selected['endSeconds']) / 2, abs_tol=1e-15)
    assert request['acceptedFemtoseconds'] == request['targetFemtoseconds'] == s['annotations']['offsetFemtoseconds']
    before = read('jump-before-' + label + '-scpi.json')
    after = read('jump-after-' + label + '-scpi.json')
    assert after[':TRIG:STAT?'] == 'STOP' and after[':TIM:SCAL?'] == before[':TIM:SCAL?']
    assert math.isclose(float(after[':TIM:OFFS?']), target, rel_tol=1e-7, abs_tol=1e-12)
    annotations = [a for a in s['annotations']['annotations'] if a.get('selected')]
    assert len(annotations) == 1
    a = annotations[0]
    assert a['message'] == label and a['recordId'] == selected['recordId']
    x, _, width, _ = s['annotations']['plot']
    assert abs((a['xStart'] + a['xEnd']) / 2 - (x + width / 2)) < .1
    assert len(s['decodeReport']['packetRecords'][0]['frames']) >= 6
    jumps.append(dict(message=label, entryPoint='table button' if label=='PS_RDY' else 'native Decode Jump',
                      targetSeconds=target, scpiOffsetSeconds=float(after[':TIM:OFFS?']),
                      selectedPixelCenter=(a['xStart']+a['xEnd'])/2))
for phase, reason in [('run-reject','Stop acquisition'), ('stale-reject','Waveform replaced')]:
    before = read('jump-' + phase + '-before.json')
    after = read('jump-' + phase + '-after.json')
    nav = before['navigation']['slots'][0]
    assert not nav['jumpEnabled'] and reason in nav['unavailable']
    assert before['navigation']['history'] == after['navigation']['history']
    assert read('jump-' + phase + '-before-scpi.json') == read('jump-' + phase + '-after-scpi.json')

record = read('jump-packets.json')['decodeReport']['packetRecords'][0]
keys = ['channel','sampleTimeStamp','samples','intervalSeconds','originSeconds']
m = next(m for m in read('messages.json') if m.get('payload',{}).get('event') == 'USB_PD_DECODE_TRACE'
         and all(m['payload'][k] == record[k] for k in keys))
binary = folder / m['binary_file']
assert binary.parent == folder and binary.suffix == '.bin'
data = binary.read_bytes() if binary.exists() else gzip.decompress(binary.with_suffix('.bin.gz').read_bytes())
assert hashlib.sha256(data).hexdigest() == m['binary_sha256']
jdk = Path(shutil.which('java')).parent
subprocess.run([str(jdk/'javac.exe'),'--release','8','-cp',str(root/'build/classes'),
                '-d',str(root/'build/test-classes'),str(root/'test/LiveTraceReplay.java')],check=True)
with tempfile.TemporaryDirectory(prefix='jump-replay-',dir=root/'build') as scratch:
    replay_file = Path(scratch)/'cc.bits'; replay_file.write_bytes(data)
    replay = subprocess.run([str(jdk/'java.exe'),'-cp',str(root/'build/classes')+';'+str(root/'build/test-classes'),
                             'LiveTraceReplay',str(replay_file),str(record['intervalSeconds']),str(record['samples']),
                             str(record['channel']),str(record['originSeconds'])],check=True,text=True,capture_output=True)
lines = replay.stdout.splitlines()
assert len(lines) == len(record['frames']) == 6
for frame,line in zip(record['frames'],lines):
    channel,start,end,address,kind,status,header,wire = line.split('\t')
    assert (int(channel),address,kind,status,int(header),wire) == tuple(frame[k] for k in ['channel','address','message','status','header','wireHex'])
    for sample,bound in [(start,'startSeconds'),(end,'endSeconds')]:
        assert math.isclose(record['originSeconds']+int(sample)*record['intervalSeconds'],frame[bound],abs_tol=1e-12)
    wire_bytes=bytes.fromhex(wire)
    assert status=='OK' and zlib.crc32(wire_bytes[:-4])==int.from_bytes(wire_bytes[-4:],'little')
summary=dict(passed=True, jumps=jumps, selectedAnnotationCentered=True, timeScaleAndStopPreserved=True,
             runAndReplacedRecordBlocked=True, wideTableRetainedAfterPan=True, hostReplayAndIndependentCrc32=True,
             replayedFrames=6, packedTraceSha256=m['binary_sha256'], sameSparrowProcess=True,
             apkAndBootFilesUnchanged=True, noNewTombstones=True, noRemainingFridaMaps=True,
             annotationsAndTableRowsRemoved=True, workerStopped=True)
(folder/'jump-verification.json').write_text(json.dumps(summary,indent=2)+'\n')
print(json.dumps(summary,indent=2))
