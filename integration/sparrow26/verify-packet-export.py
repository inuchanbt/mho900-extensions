"""Verify native Save CSV readbacks and teardown from a finished device session.

Offline only. Accepts a session directory or checked-in evidence/packet-export.
The files were copied from the scope after clicking its unchanged Save button.
"""
from pathlib import Path
import argparse,csv,hashlib,io,json,math,zlib

p=argparse.ArgumentParser(description=__doc__)
p.add_argument('session',type=Path)
args=p.parse_args()
root=Path(__file__).resolve().parents[2];folder=args.session.resolve();folder.relative_to(root)
def read(name):return json.loads((folder/name).read_text())

result=read('result.json');assert not result['controller_active']
for name in ['same_sparrow_process','apk_and_boot_files_unchanged','tombstones_unchanged','temporary_directory_removed','scpi_identity_unchanged']:
 assert result[name],name
assert not any(result.get(k) for k in ['error','cleanup_error','command_errors','remaining_agent_maps'])
assert all(c['unchanged'] for c in result['process_checks'])
cleanup=result['menu_cleanup']
assert cleanup['removed'] and cleanup['uiBarrierCompleted'] and not cleanup['errors'] and cleanup['listeners']==0
assert cleanup['decodeReport']['workerStopped'] and not cleanup['decodeReport']['active']
export=cleanup['export']
assert export['workerStopped'] and export['stagingRemoved'] and export['saveUiRestored'] and not export['saveShowing']
assert not export.get('error') and not export.get('restoreError')
assert not str(export.get('decodeDataPath','')).startswith(result['remote_directory'])

initial=read('export-initial.json')
for path in folder.glob('export-*.json'):
 state=json.loads(path.read_text())
 if not isinstance(state,dict) or 'slots' not in state:continue
 assert not state['errors'] and not state['decodeReport'].get('error') and not state['export'].get('error'),path.name
 assert not state['decodeReport'].get('controlCommands')
 assert [(s['stockType'],s['stockOn']) for s in state['slots']]==[(s['stockType'],s['stockOn']) for s in initial['slots']]

checks=[]
expected_columns=['decode_slot','channel','record_id','record_state_at_export','packet_index','start_s','end_s','duration_s',
                  'address','message','status','header_hex','wire_hex','format','display_data','sample_interval_s']
for label,fmt in [('Hex','Hex'),('Dec','Dec'),('Bin','Bin'),('ASCII-frozen','ASCII'),('held','Hex')]:
 state=read('export-saved-'+label+'.json');export=state['export'];saved=export['savedFiles'][0]
 before=read('export-ready.json' if label=='Hex' else 'export-before-'+label+'.json')
 record=before['decodeReport']['packetRecords'][0]
 data=(folder/('export-'+label+'.csv')).read_bytes()
 assert data.startswith(b'\xef\xbb\xbf') and data.endswith(b'\r\n')
 assert hashlib.sha256(data).hexdigest()==saved['sha256']==export['sha256'] and len(data)==saved['bytes']==export['bytes']
 reader=csv.DictReader(io.StringIO(data.decode('utf-8-sig'),newline=''));rows=list(reader)
 assert reader.fieldnames==expected_columns
 assert len(rows)==len(record['frames'])==export['rows']==6
 assert export['format']==fmt and export['recordId']==record['sampleTimeStamp']
 for i,(row,frame) in enumerate(zip(rows,record['frames'])):
  assert row['decode_slot']=='1' and row['channel']=='D1' and row['packet_index']==str(i)
  assert row['record_id']==record['sampleTimeStamp']
  assert row['record_state_at_export']==('held' if label=='held' else 'current')
  for key in ['address','message','status']:assert row[key]==frame[key]
  for col,key in [('start_s','startSeconds'),('end_s','endSeconds')]:assert math.isclose(float(row[col]),frame[key],abs_tol=1e-12)
  assert math.isclose(float(row['duration_s']),frame['endSeconds']-frame['startSeconds'],abs_tol=1e-12)
  assert math.isclose(float(row['sample_interval_s']),record['intervalSeconds'],abs_tol=1e-15)
  assert row['header_hex']==f"0x{frame['header']:04X}" and row['wire_hex'].lower()=='0x'+frame['wireHex']
  wire=bytes.fromhex(frame['wireHex'])
  assert frame['status']=='OK' and zlib.crc32(wire[:-4])==int.from_bytes(wire[-4:],'little')
  display=''.join(chr(b) if 32<=b<=126 else '.' for b in wire) if fmt=='ASCII' else ' '.join(str(b) if fmt=='Dec' else f'{b:08b}' if fmt=='Bin' else f'{b:02X}' for b in wire)
  assert row['format']==fmt and row['display_data']==fmt+': '+display
 checks.append(dict(label=label,format=fmt,rows=len(rows),recordState=export['recordState'],devicePath=saved['path'],sha256=saved['sha256']))

empty=read('export-empty.json');buttons=[v for v in empty['views'] if v['text']=='Export']
assert buttons and not buttons[0]['enabled'] and not empty['decodeReport']['packetRecords']
frozen=read('export-frozen-after-run.json')
assert frozen['decodeReport']['running']
assert frozen['export']['recordId']!=frozen['decodeReport']['channels'][0]['sampleTimeStamp']
assert frozen['export']['sha256']==read('export-saved-ASCII-frozen.json')['export']['sha256']
pending=read('export-active-detach.json')['export'];assert pending['saveShowing'] and pending['rows']==6
assert pending['stagingFile']==cleanup['export']['stagingFile']
persistent=read('export-persistent-files.json');assert persistent['unsavedDialogCreatedNoUserFile']
assert {(f['path'],f['sha256']) for f in persistent['savedFiles'] if f['retainedAfterDetach']}=={(f['devicePath'],f['sha256']) for f in checks}
before=read('measurement-before.json');after=read('measurement-restored.json')
assert all(before[k]==after[k] for k in before if k!=':TRIG:STAT?')
assert (before[':TRIG:STAT?']=='STOP')==(after[':TRIG:STAT?']=='STOP')
summary=dict(passed=True,csvFiles=checks,fourFormats=True,heldRecordMarked=True,exportSnapshotStableAcrossRun=True,
             emptyInputDisablesExport=True,allCsvRowsMatchDeviceFrames=True,independentCrc32=True,
             nativeSaveDialogUsed=True,sameSparrowProcess=True,apkAndBootFilesUnchanged=True,
             openSaveDialogClosedOnDetach=True,stagingFilesRemoved=True,saveModelRestored=True,
             workersStopped=True,noNewTombstones=True,noRemainingFridaMaps=True,
             savedCsvFilesRetainedAfterDetach=True,unsavedDialogCreatedNoUserFile=True,measurementSettingsRestored=True)
(folder/'export-verification.json').write_text(json.dumps(summary,indent=2)+'\n')
print(json.dumps(summary,indent=2))
