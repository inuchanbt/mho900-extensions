"""Offline evidence check: device/host decode agreement, independent CRC, cleanup.

Run after run-menu-session.py finishes; no hardware connection is made here.
"""
from pathlib import Path
import argparse, hashlib, json, math, re, shutil, subprocess, zlib

ROOT=Path(__file__).resolve().parents[2]
parser=argparse.ArgumentParser()
parser.add_argument('session',type=Path)
parser.add_argument('--record',type=int,default=1)
args=parser.parse_args()
folder=args.session.resolve()
folder.relative_to(ROOT/'build/menu-probe')
state=json.loads((folder/'result.json').read_text())
report=json.loads((folder/f'live-capture-{args.record}.json').read_text())
assert not state.get('controller_active')
for key in ['same_sparrow_process','apk_and_boot_files_unchanged','tombstones_unchanged','temporary_directory_removed','scpi_identity_unchanged']:
    assert state.get(key),key
assert not state.get('remaining_agent_maps') and not state.get('cleanup_error')
assert not state.get('command_errors') and not state.get('error')
assert state['menu_cleanup']['listeners']==0 and not state['menu_cleanup'].get('errors')
assert report['source']=='device-native-LA' and not report.get('error') and not report.get('restoreError')
assert report['measurementSettingsRestored']
assert all(report['before'][q]==report['after'][q] for q in report['before'] if q!=':TRIG:STAT?')
assert (report['before'][':TRIG:STAT?']=='STOP') == (report['after'][':TRIG:STAT?']=='STOP')
capture=report['capture']
assert capture['fresh'] and capture['validFrames']>0
messages=json.loads((folder/'messages.json').read_text())
jdk=Path(shutil.which('java')).parent
subprocess.run([str(jdk/'javac.exe'),'--release','8','-cp',str(ROOT/'build/classes'),'-d',str(ROOT/'build/test-classes'),str(ROOT/'test/LiveTraceReplay.java')],check=True)
replayed=[]; binaries=[]
for lane in capture['lanes']:
    found=[m for m in messages if m.get('payload',{}).get('event')=='USB_PD_LIVE_TRACE'
        and m['payload']['channel']==lane['channel'] and m['payload']['sampleTimeStamp']==lane['sampleTimeStamp']]
    assert found
    message=found[-1]; name=message['binary_file'];assert re.fullmatch(r'capture-\d+\.bin',name)
    path=folder/name
    digest=hashlib.sha256(path.read_bytes()).hexdigest();assert digest==message['binary_sha256']
    binaries.append({'channel':lane['channel'],'file':name,'sha256':digest})
    result=subprocess.run([str(jdk/'java.exe'),'-cp',str(ROOT/'build/classes')+';'+str(ROOT/'build/test-classes'),'LiveTraceReplay',str(path),str(lane['intervalSeconds']),str(lane['samples']),str(lane['channel']),str(lane['originSeconds'])],check=True,capture_output=True,text=True)
    for line in result.stdout.splitlines():
        channel,start,end,address,kind,status,header,wire=line.split('\t')
        replayed.append(dict(channel=int(channel),startSeconds=lane['originSeconds']+int(start)*lane['intervalSeconds'],endSeconds=lane['originSeconds']+int(end)*lane['intervalSeconds'],address=address,message=kind,status=status,header=int(header),wireHex=wire))
assert len(replayed)==len(capture['frames'])
valid=0
for expected,actual in zip(capture['frames'],replayed):
    for key in expected:
        if key.endswith('Seconds'):assert math.isclose(expected[key],actual[key],abs_tol=1e-12)
        else:assert expected[key]==actual[key],(key,expected,actual)
    if actual['status']=='OK':
        wire=bytes.fromhex(actual['wireHex'])
        assert len(wire)>=6 and zlib.crc32(wire[:-4])==int.from_bytes(wire[-4:],'little')
        valid+=1
assert valid==capture['validFrames']
summary={'passed':True,'record':args.record,'frames':len(replayed),'crcValidFrames':valid,'hostDeviceDecodeMatch':True,'independentCrc32':True,'measurementSettingsRestored':True,'sameSparrowProcess':True,'apkAndBootUnchanged':True,'binaries':binaries}
(folder/'live-verification.json').write_text(json.dumps(summary,indent=2)+'\n')
print(json.dumps(summary,indent=2))
