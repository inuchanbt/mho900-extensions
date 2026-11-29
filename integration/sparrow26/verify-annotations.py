"""Verify saved device annotations, acquisition identities, teardown, and CC replay.

Run after the controller has finished. Reads evidence only; never contacts the scope.
The session must contain zoom/detail/pan, Label/Bus OFF, RUN, new-record and detach
snapshots named annotations-*.json, plus the controller's messages and packed bits.
"""
from pathlib import Path
import argparse
import gzip
import hashlib
import json
import math
import shutil
import subprocess
import tempfile
import zlib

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
for key in ['same_sparrow_process', 'apk_and_boot_files_unchanged',
            'tombstones_unchanged', 'temporary_directory_removed', 'scpi_identity_unchanged']:
    assert result[key], key
assert not any(result.get(k) for k in ['error', 'cleanup_error', 'command_errors', 'remaining_agent_maps'])
assert all(c['unchanged'] for c in result['process_checks'])
assert result['selinux_before'] == result['selinux_after']
cleanup = result['menu_cleanup']
assert cleanup['removed'] and cleanup['annotationsRemoved'] and cleanup['uiBarrierCompleted']
assert not cleanup['errors'] and cleanup['listeners'] == 0
assert cleanup['decodeReport']['workerStopped'] and not cleanup['decodeReport']['active']

snapshots = {}
records = {}
for file in sorted(folder.glob('annotations-*.json')):
    state = json.loads(file.read_text())
    if not isinstance(state, dict) or 'slots' not in state:
        continue
    snapshots[file.stem] = state
    assert not state['errors'] and not state['decodeReport'].get('error'), file.name
    assert not state['decodeReport']['controlCommands']
    assert all(not s['stockOn'] and s['stockType'] == 'Decode_Parallel' for s in state['slots'])
    layer = state['annotations']
    assert not layer.get('error'), file.name
    for record in state['decodeReport']['channels']:
        if record['frames']:
            key = (record['channel'], record['sampleTimeStamp'], record['samples'],
                   record['intervalSeconds'], record['originSeconds'])
            records[key] = record
    for item in layer['annotations']:
        slot = state['slots'][item['slot'] - 1]
        assert slot['selected'] and slot['usbPdOn'] and slot['label']
        record = next(r for r in state['decodeReport']['channels'] if r['channel'] == item['channel'])
        observation = next(s for s in layer['slots'] if s['slot'] == item['slot'])
        assert observation['current']
        assert record['sampleTimeStamp'] == item['recordId'] == observation['observedRecordId']
        assert any(f['message'] == item['message'] and f['status'] == item['status']
                   and math.isclose(f['startSeconds'], item['startSeconds'], abs_tol=1e-12)
                   and math.isclose(f['endSeconds'], item['endSeconds'], abs_tol=1e-12)
                   for f in record['frames'])
        left, right = layer['leftSeconds'], layer['rightSeconds']
        x, _, width, _ = layer['plot']
        for bound, seconds in [('xStart', max(left, item['startSeconds'])),
                               ('xEnd', min(right, item['endSeconds']))]:
            assert abs(item[bound] - (x + (seconds - left) / (right - left) * width)) < .001
        assert x <= item['xStart'] < item['xEnd'] <= x + width
        assert item['label'].endswith(f"@{item['startSeconds'] * 1e6:+.3f} us")
    visible = [a for a in layer['annotations'] if a['labelVisible']]
    for i, a in enumerate(visible):
        for b in visible[i + 1:]:
            if a['slot'] == b['slot'] and a['labelRow'] == b['labelRow']:
                assert a['labelLeft'] + a['labelWidth'] <= b['labelLeft'] or b['labelLeft'] + b['labelWidth'] <= a['labelLeft']

zoom = snapshots['annotations-zoom']['annotations']
assert len(zoom['annotations']) == 6 and all(a['labelVisible'] for a in zoom['annotations'])
for name, messages in [('detail', ['Request', 'GoodCRC']), ('pan', ['Accept', 'GoodCRC'])]:
    layer = snapshots['annotations-' + name]['annotations']
    assert [a['message'] for a in layer['annotations']] == messages
for name in ['label-off', 'bus-off']:
    assert not snapshots['annotations-' + name]['annotations']['annotations']
assert snapshots['annotations-back-on']['annotations']['annotations']
waiting = snapshots['annotations-run-wait']['annotations']
assert waiting['running'] and waiting['annotations']
updated = snapshots['annotations-new-record']
assert updated['decodeReport']['running'] and not updated['annotations']['annotations']
latest = updated['decodeReport']['channels'][0]
held = updated['decodeReport']['packetRecords'][0]
assert latest['sampleTimeStamp'] != held['sampleTimeStamp'] and not latest['frames'] and held['frames']
assert snapshots['annotations-active-detach']['slots'][0]['usbPdOn']

messages = read('messages.json')
jdk = Path(shutil.which('java')).parent
subprocess.run([str(jdk / 'javac.exe'), '--release', '8', '-cp', str(root / 'build/classes'),
                '-d', str(root / 'build/test-classes'), str(root / 'test/LiveTraceReplay.java')], check=True)
replays = []
for key, record in records.items():
    def matches(message):
        r = message.get('payload', {})
        return (r.get('event') == 'USB_PD_DECODE_TRACE'
                and (r['channel'], r['sampleTimeStamp'], r['samples'], r['intervalSeconds'], r['originSeconds']) == key)
    message = next(m for m in messages if matches(m))
    binary = folder / message['binary_file']
    assert binary.parent == folder and binary.suffix == '.bin'
    data = binary.read_bytes() if binary.exists() else gzip.decompress(binary.with_suffix('.bin.gz').read_bytes())
    assert hashlib.sha256(data).hexdigest() == message['binary_sha256']
    bits = ''.join(f'{b:08b}' for b in data)[:record['samples']]
    assert bits.count('0') == record['zeros'] and bits.count('1') == record['ones']
    assert sum(a != b for a, b in zip(bits, bits[1:])) == record['edges']
    with tempfile.TemporaryDirectory(prefix='annotations-replay-', dir=root / 'build') as scratch:
        replay_file = Path(scratch) / binary.name
        replay_file.write_bytes(data)
        replay = subprocess.run([str(jdk / 'java.exe'), '-cp', str(root / 'build/classes') + ';' + str(root / 'build/test-classes'),
                                 'LiveTraceReplay', str(replay_file), str(record['intervalSeconds']), str(record['samples']),
                                 str(record['channel']), str(record['originSeconds'])], check=True, text=True, capture_output=True)
    lines = replay.stdout.splitlines()
    assert len(lines) == len(record['frames'])
    valid = 0
    for frame, line in zip(record['frames'], lines):
        channel, start, end, address, kind, status, header, wire = line.split('\t')
        assert (int(channel), address, kind, status, int(header), wire) == tuple(frame[k] for k in ['channel', 'address', 'message', 'status', 'header', 'wireHex'])
        for sample, bound in [(start, 'startSeconds'), (end, 'endSeconds')]:
            assert math.isclose(record['originSeconds'] + int(sample) * record['intervalSeconds'], frame[bound], abs_tol=1e-12)
        if status == 'OK':
            wire_bytes = bytes.fromhex(wire)
            assert zlib.crc32(wire_bytes[:-4]) == int.from_bytes(wire_bytes[-4:], 'little')
            valid += 1
    assert valid == record['validFrames']
    replays.append(dict(channel=record['channel'], recordId=record['sampleTimeStamp'],
                        samples=record['samples'], intervalSeconds=record['intervalSeconds'], originSeconds=record['originSeconds'],
                        frames=len(lines), crcValidFrames=valid, file=binary.name, sha256=message['binary_sha256']))

summary = dict(passed=True, snapshotCount=len(snapshots), coordinateTolerancePixels=.001,
               zoomPanAndClipping=True, nativeLabelAndBusSwitches=True, runWaitAnnotations=True,
               staleAnnotationsClearedOnNewRecord=True, eventTableRetainsSeparatePacketRecord=True,
               hostReplayAndIndependentCrc32=True, replayedViews=replays,
               sameSparrowProcess=True, apkAndBootFilesUnchanged=True, annotationsRemoved=True,
               workerStopped=True, temporaryDirectoryRemoved=True, noRemainingFridaMaps=True,
               noNewTombstones=True, noAcquisitionWritesByDecoder=True)
(folder / 'annotations-verification.json').write_text(json.dumps(summary, indent=2) + '\n')
print(json.dumps(summary, indent=2))
