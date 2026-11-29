"""Offline checks for finished history/UI load-test evidence (including native CSVs)."""
from pathlib import Path
import argparse,csv,gzip,hashlib,io,json,zlib

p=argparse.ArgumentParser(description=__doc__);p.add_argument('directory',type=Path);a=p.parse_args()
root=Path(__file__).resolve().parents[2];folder=a.directory.resolve();folder.relative_to(root)
def read(name):return json.loads((folder/name).read_text())

controller=read('result.json');load=read('history-load-result.json');samples=read('history-load-samples.json')
assert not controller['controller_active'] and load['passed'] and load['elapsedSeconds']>=1200
for key in ['same_sparrow_process','apk_and_boot_files_unchanged','tombstones_unchanged','temporary_directory_removed','scpi_identity_unchanged']:assert controller[key],key
assert not any(controller.get(k) for k in ['error','cleanup_error','command_errors','remaining_agent_maps'])
assert all(c['unchanged'] for c in controller['process_checks'])
cleanup=controller['menu_cleanup'];assert cleanup['removed'] and cleanup['uiBarrierCompleted'] and not cleanup['errors'] and cleanup['listeners']==0
assert cleanup['decodeReport']['workerStopped'] and cleanup['export']['workerStopped'] and cleanup['export']['stagingRemoved'] and cleanup['export']['saveUiRestored']
assert cleanup['annotationsRemoved'] and cleanup['tableRowsRemoved'] and not cleanup['export']['saveShowing']
assert read('history-manual-touch.json')['confirmedByUser']
assert load['controlRounds']>=18 and len(samples)>=150
for s in samples:
 assert s['pid']==controller['sparrow_pid_before'] and not s['errors'] and not s['decodeError']
 assert s['uiQueueMillis']<1000 and s['maxRefreshMillis']<1000 and s['maxRefreshQueueMillis']<1000
 assert all(v['packets']<=10000 and v['records']<=256 for v in s['logs'])
assert load['final']['logs'][0]['packets']>0 and load['final']['logs'][0]['records']>1
exports=[]
for e in load['exports']:
 label=e['label'];saved=read('history-'+label+'-saved.json')['export']
 f=folder/('history-'+label+'.csv');data=f.read_bytes() if f.exists() else gzip.decompress((folder/(f.name+'.gz')).read_bytes())
 assert data.startswith(b'\xef\xbb\xbf') and data.endswith(b'\r\n')
 assert hashlib.sha256(data).hexdigest()==e['sha256']==saved['sha256']==saved['savedFiles'][0]['sha256']
 assert saved['writerThread']=='USB-PD-CSV' and saved['snapshotAcquisition']=='immutable O(1) handle'
 rows=list(csv.DictReader(io.StringIO(data.decode('utf-8-sig'),newline='')))
 assert len(rows)==e['rows']==saved['rows'] and len({r['record_id'] for r in rows})==e['records']==saved['recordCount']
 good=0
 for row in rows:
  assert row['record_state_at_export']=='accumulated' and row['channel']=='D1'
  wire=bytes.fromhex(row['wire_hex'][2:])
  if row['status']=='OK' and len(wire)>=6:
   assert zlib.crc32(wire[:-4])==int.from_bytes(wire[-4:],'little');good+=1
 assert good==e['crcVerified'] and e['frozenSnapshotStable']
 exports.append(dict(rows=len(rows),records=e['records'],writerMillis=e['writerMillis'],crcVerified=good,sha256=e['sha256']))
assert len(exports)>=3
anr=read('anr-test.json');assert anr['traceUnchanged'] and not anr['newAnrOrCrashEvents']
before=read('measurement-before.json');after=read('measurement-restored.json')
assert all(before[k]==after[k] for k in before if k!=':TRIG:STAT?')
assert (before[':TRIG:STAT?']=='STOP')==(after[':TRIG:STAT?']=='STOP')
for name,seconds in [('host-stress.txt',120),('android-independent-stress.txt',60)]:
 result=next(json.loads(line) for line in (folder/name).read_text().splitlines() if line.startswith('{'))
 assert result['passed'] and result['stressSeconds']==seconds and result['channels']==4 and result['packetsPerChannel']==10000 and result['recordsPerChannel']==256
 assert result['concurrentCsvExports']>8
summary=dict(passed=True,elapsedSeconds=load['elapsedSeconds'],uiSamples=len(samples),controlRounds=load['controlRounds'],
             maxUiPingQueueMillis=max(s['uiQueueMillis'] for s in samples),maxRefreshMillis=max(s['maxRefreshMillis'] for s in samples),
             maxRefreshQueueMillis=max(s['maxRefreshQueueMillis'] for s in samples),exports=exports,
             sameSparrowProcess=True,noNewAnrOrCrashEvents=True,apkAndBootFilesUnchanged=True,measurementSettingsRestored=True,
             workersStopped=True,temporaryFilesRemoved=True,pcAndIndependentAndroidCapacityStressPassed=True)
(folder/'history-load-verification.json').write_text(json.dumps(summary,indent=2)+'\n');print(json.dumps(summary,indent=2))
