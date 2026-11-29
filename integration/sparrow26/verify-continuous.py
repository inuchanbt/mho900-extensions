"""Validate completed RUN sessions, active teardown and replay captured PD records."""
from pathlib import Path
import argparse,hashlib,json,math,re,shutil,subprocess,zlib

ROOT=Path(__file__).resolve().parents[2]
p=argparse.ArgumentParser();p.add_argument('session',type=Path);args=p.parse_args()
folder=args.session.resolve();folder.relative_to(ROOT/'build/menu-probe')
state=json.loads((folder/'result.json').read_text())
assert not state['controller_active']
for key in ['same_sparrow_process','apk_and_boot_files_unchanged','tombstones_unchanged','temporary_directory_removed','scpi_identity_unchanged']:
    assert state[key],key
assert not state.get('error') and not state.get('command_errors') and not state.get('cleanup_error')
assert not state['remaining_agent_maps']
assert not state['menu_cleanup']['errors'] and state['menu_cleanup']['listeners']==0
assert state['menu_cleanup']['uiBarrierCompleted']
normal=json.loads((folder/'continuous-normal-stop.json').read_text())['captureReport']
active=json.loads((folder/'continuous-before-active-detach.json').read_text())
assert active['captureBusy'] and active['captureReport']['active']
final=state['menu_cleanup']['captureReport']
for r in [normal,final]:
    assert r['mode']=='continuous' and not r['active'] and r['cancelled']
    assert not r.get('error') and not r.get('restoreError') and r['measurementSettingsRestored']
    assert all(v==r['after'][q] for q,v in r['before'].items() if q!=':TRIG:STAT?')
    assert (r['before'][':TRIG:STAT?']=='STOP')==(r['after'][':TRIG:STAT?']=='STOP')
    commands=r['controlCommands'];begin=commands.index('[LIVE_BEGIN]');end=commands.index('[LIVE_END]')
    assert begin<end and not commands[begin+1:end], 'Measurement mutations during LIVE'
    assert ':RUN' in commands[:begin] and ':STOP' in commands[end+1:]
    assert r['records']>=3 and r['pausedPolls']==0
    ids=[x['recordId'] for x in r['recentRecords']];assert len(set(ids))==len(ids)
    assert all(x['runningBefore'] is True and x['runningAfter'] is True for x in r['recentRecords'])
assert final['sequence']==normal['sequence']+1

captures={};screens=[]
for path in sorted(folder.glob('continuous-packets-*.json')):
    snap=json.loads(path.read_text());r=snap['captureReport']
    assert snap['captureBusy'] and r['active'] and not snap['errors']
    assert any('LIVE ' in v['text'] for v in snap['views'])
    for c in r['recentPacketCaptures']:
        if c['validFrames']:
            captures[c['recordId']]=c
assert len(captures)>=2
messages=json.loads((folder/'messages.json').read_text())
jdk=Path(shutil.which('java')).parent
subprocess.run([str(jdk/'javac.exe'),'--release','8','-cp',str(ROOT/'build/classes'),'-d',str(ROOT/'build/test-classes'),str(ROOT/'test/LiveTraceReplay.java')],check=True)
verified=[]
for key,c in captures.items():
    assert c['fresh'] and c['runningBefore'] and c['runningAfter']
    replayed=[];binaries=[]
    for lane in c['lanes']:
        m=next(m for m in messages if m.get('payload',{}).get('event')=='USB_PD_LIVE_TRACE'
               and m['payload']['sampleTimeStamp']==key and m['payload']['channel']==lane['channel'])
        info=m['payload'];assert info['mode']=='continuous' and info['runningBefore'] is True and info['runningAfter'] is True
        name=m['binary_file'];assert re.fullmatch(r'capture-\d+\.bin',name)
        binary=folder/name;digest=hashlib.sha256(binary.read_bytes()).hexdigest();assert digest==m['binary_sha256']
        binaries.append(dict(channel=lane['channel'],file=name,sha256=digest))
        done=subprocess.run([str(jdk/'java.exe'),'-cp',str(ROOT/'build/classes')+';'+str(ROOT/'build/test-classes'),'LiveTraceReplay',str(binary),str(lane['intervalSeconds']),str(lane['samples']),str(lane['channel']),str(lane['originSeconds'])],check=True,capture_output=True,text=True)
        for line in done.stdout.splitlines():
            channel,start,end,address,kind,status,header,wire=line.split('\t')
            replayed.append(dict(channel=int(channel),startSeconds=lane['originSeconds']+int(start)*lane['intervalSeconds'],endSeconds=lane['originSeconds']+int(end)*lane['intervalSeconds'],address=address,message=kind,status=status,header=int(header),wireHex=wire))
    assert len(replayed)==len(c['frames'])
    valid=0
    for expected,actual in zip(c['frames'],replayed):
        for field in expected:
            if field.endswith('Seconds'):assert math.isclose(expected[field],actual[field],abs_tol=1e-12)
            else:assert expected[field]==actual[field],field
        if actual['status']=='OK':
            data=bytes.fromhex(actual['wireHex']);assert len(data)>=6
            assert zlib.crc32(data[:-4])==int.from_bytes(data[-4:],'little');valid+=1
    assert valid==c['validFrames']
    verified.append(dict(recordId=key,recordNumber=c['recordNumber'],frames=len(replayed),crcValidFrames=valid,binaries=binaries))
summary=dict(passed=True,records=normal['records'],durationSeconds=normal['elapsedSeconds'],duplicatePolls=normal['duplicatePolls'],mismatchedPairsDiscarded=normal['mismatchedPairs'],observedFrames=normal['observedFrames'],observedCrcValidFrames=normal['observedCrcValidFrames'],normalStopRestored=True,restartAndActiveDetachRestored=True,noMeasurementMutationsDuringLive=True,sameSparrowProcess=True,apkAndBootFilesUnchanged=True,verifiedPacketRecords=verified,hostDeviceDecodeMatch=True,independentCrc32=True)
(folder/'continuous-verification.json').write_text(json.dumps(summary,indent=2)+'\n')
print(json.dumps(summary,indent=2))
