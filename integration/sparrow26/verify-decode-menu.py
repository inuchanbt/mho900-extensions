"""Verify a finished native-control session and independently replay its CC record."""
from pathlib import Path
import argparse,hashlib,json,math,shutil,subprocess,zlib
p=argparse.ArgumentParser();p.add_argument('session',type=Path);args=p.parse_args()
root=Path(__file__).resolve().parents[2];folder=args.session.resolve();folder.relative_to(root/'build/menu-probe')
def read(name):return json.loads((folder/name).read_text())
result=read('result.json');test=read('decode-ui-test.json')
assert test['passedBeforeDetach'] and not result['controller_active']
for key in ['same_sparrow_process','apk_and_boot_files_unchanged','tombstones_unchanged','temporary_directory_removed','scpi_identity_unchanged']:
    assert result[key],key
assert not result.get('error') and not result.get('cleanup_error') and not result.get('command_errors')
assert not result['remaining_agent_maps'] and all(v['unchanged'] for v in result['process_checks'])
cleanup=result['menu_cleanup'];assert cleanup['removed'] and not cleanup['errors'] and cleanup['listeners']==0 and cleanup['uiBarrierCompleted']
assert cleanup['decodeReport']['workerStopped'] and not cleanup['decodeReport']['active']
assert not cleanup['decodeReport']['controlCommands']
for fmt in ['Hex','Dec','Bin','ASCII']:assert read('decode-ui-format-'+fmt+'.json')['slots'][0]['format']==fmt
for path in folder.glob('decode-ui-*.json'):
    state=json.loads(path.read_text())
    if 'slots' not in state:continue
    assert not state['errors'] and not state['decodeReport'].get('error')
    assert not state['decodeReport'].get('controlCommands')
    assert all(s['stockType']=='Decode_Parallel' and not s['stockOn'] for s in state['slots'])
assert read('decode-ui-on.json')['slots'][0]['source']==1
assert read('decode-ui-popup-closed.json')['busDisplayVisible']
assert not read('decode-ui-off.json')['busDisplayVisible']
assert not read('decode-ui-native-return.json')['slots'][1]['usbPdOn']
assert read('decode-ui-active-detach.json')['slots'][0]['usbPdOn']
summary=dict(passed=True,nativeControls=True,formats=['Hex','Dec','Bin','ASCII'],twoSlots=True,
             nativeBusReturnStopsSlot=True,popupClosedDisplay=True,activeDetach=True,
             noAcquisitionWrites=True,sameSparrowProcess=True,apkAndBootFilesUnchanged=True,packetRecords=[])
packet_file=folder/'decode-ui-packets.json'
if packet_file.exists():
    messages=read('messages.json');jdk=Path(shutil.which('java')).parent
    subprocess.run([str(jdk/'javac.exe'),'--release','8','-cp',str(root/'build/classes'),'-d',str(root/'build/test-classes'),str(root/'test/LiveTraceReplay.java')],check=True)
    for record in read('decode-ui-packets.json')['decodeReport']['packetRecords']:
        m=next(m for m in messages if m.get('payload',{}).get('event')=='USB_PD_DECODE_TRACE'
               and m['payload']['sampleTimeStamp']==record['sampleTimeStamp'] and m['payload']['channel']==record['channel'])
        binary=folder/m['binary_file'];assert binary.parent==folder and binary.suffix=='.bin'
        assert hashlib.sha256(binary.read_bytes()).hexdigest()==m['binary_sha256']
        replay=subprocess.run([str(jdk/'java.exe'),'-cp',str(root/'build/classes')+';'+str(root/'build/test-classes'),'LiveTraceReplay',str(binary),str(record['intervalSeconds']),str(record['samples']),str(record['channel']),str(record['originSeconds'])],check=True,text=True,capture_output=True)
        lines=replay.stdout.splitlines();assert len(lines)==len(record['frames']);valid=0
        for expected,line in zip(record['frames'],lines):
            channel,start,end,address,kind,status,header,wire=line.split('\t')
            assert (int(channel),address,kind,status,int(header),wire)==tuple(expected[k] for k in ['channel','address','message','status','header','wireHex'])
            for index,key in [(start,'startSeconds'),(end,'endSeconds')]:
                assert math.isclose(record['originSeconds']+int(index)*record['intervalSeconds'],expected[key],abs_tol=1e-12)
            if status=='OK':
                data=bytes.fromhex(wire);assert zlib.crc32(data[:-4])==int.from_bytes(data[-4:],'little');valid+=1
        assert valid==record['validFrames']
        summary['packetRecords'].append(dict(channel=record['channel'],recordId=record['sampleTimeStamp'],frames=len(lines),crcValidFrames=valid,file=binary.name,sha256=m['binary_sha256']))
summary['hostReplayAndIndependentCrc32']=bool(summary['packetRecords'])
(folder/'decode-ui-verification.json').write_text(json.dumps(summary,indent=2)+'\n')
print(json.dumps(summary,indent=2))
