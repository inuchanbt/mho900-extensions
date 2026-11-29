from pathlib import Path
import argparse
import hashlib
import json
import re
import shlex
import socket
import subprocess
import sys
import threading
import time
import uuid

parser = argparse.ArgumentParser(description='Temporary Sparrow .26 menu session with process/hash checks and cleanup.')
parser.add_argument('--experimental', action='store_true', help='Run the experimental device session (not stable for measurement use).')
parser.add_argument('--script', help='Workspace JavaScript RPC script; defaults to the menu extension.')
parser.add_argument('--keep-loaded', action='store_true', help='Keep the temporary session until stop is requested or the device disconnects.')
parser.add_argument('--decode-trace-limit', type=int, default=8, help='Maximum packed waveform evidence files per decode selection (1–64).')
args = parser.parse_args()
if not args.experimental:
    parser.error('Pass --experimental for the development device test. See README for the supported firmware and current limits.')
if not 1 <= args.decode_trace_limit <= 64:
    parser.error('--decode-trace-limit must be in 1..64')
ROOT = Path(__file__).resolve().parents[2]
TOOLS = ROOT / 'build/runtime-probe'
TOKEN = uuid.uuid4().hex
OUT = ROOT / 'build/menu-probe' / ('session-' + TOKEN)
OUT.mkdir(parents=True)
ADB = [str(ROOT / 'build/inspection/platform-tools/adb.exe'), '-P', '5044']
PEER = ['-s', '192.168.0.242:55555']
REMOTE = '/data/local/tmp/mho984-pd-probe-' + TOKEN
script = (Path(args.script).resolve() if args.script else ROOT / 'integration/sparrow26/menu-extension.js')
script.relative_to(ROOT)
result = {'token': TOKEN, 'remote_directory': REMOTE, 'loaded': False}
process = None
created = False
baseline = {}
session = None
script_handle = None
forward = None
sys.path.insert(0, str(TOOLS / 'python'))
import frida


def timed_call(label, function):
    print(label, flush=True)
    cancel = frida.Cancellable()
    timer = threading.Timer(20, cancel.cancel)
    timer.start()
    try:
        with cancel:
            return function()
    finally:
        timer.cancel()


def adb(arguments, timeout=30, check=True):
    reply = subprocess.run(ADB + arguments, capture_output=True, timeout=timeout)
    if check and reply.returncode:
        raise RuntimeError(reply.stderr.decode('utf-8', 'replace'))
    return reply.stdout


def shell(command, root=False, check=True):
    if root:
        command = 'su -c ' + shlex.quote(command)
    return adb(PEER + ['shell', command], check=check).decode('utf-8', 'replace').strip()


def read_remote(path, root=False):
    command = 'cat ' + shlex.quote(path)
    if root:
        command = 'su -c ' + shlex.quote(command)
    return adb(PEER + ['exec-out', command], 60)


def fingerprint(paths):
    names = list(paths)
    output = shell('busybox sha256sum ' + shlex.join(names), check=False)
    hashes = {}
    for line in output.splitlines():
        match = re.fullmatch(r'([0-9a-f]{64})\s+(/.*)', line)
        if match:
            hashes[match[2]] = match[1]
    if set(hashes) == set(names):
        result['fingerprint_method'] = 'existing device BusyBox sha256sum'
        return hashes
    result['fingerprint_method'] = 'host SHA-256 of complete APK/boot-file reads'
    return {path: hashlib.sha256(read_remote(path)).hexdigest() for path in names}


def sparrow_pid():
    matches = [line.split()[1] for line in shell('ps').splitlines()
               if line.split() and line.split()[-1] == 'com.rigol.scope']
    if len(matches) != 1 or not matches[0].isdigit():
        raise RuntimeError('A unique running Sparrow process was not found')
    return int(matches[0])


try:
    usb = subprocess.check_output(['pnputil', '/enum-devices', '/connected', '/bus', 'USB'])
    serials = set(re.findall(r'USB\\VID_1AB1&PID_0452\\([\w-]+)', usb.decode('mbcs', 'replace'), re.I))
    with socket.create_connection(('192.168.0.242', 5555), 5) as connection:
        connection.settimeout(5)
        connection.sendall(b'*IDN?\n')
        with connection.makefile('rb') as stream:
            identity = stream.readline(400).decode().strip().split(',')
    if len(identity) < 4 or identity[1] != 'MHO984' or identity[2] not in serials:
        raise RuntimeError('USB and LAN device identity did not match')
    print(adb(['connect', '192.168.0.242:55555']).decode().strip(), flush=True)
    pid = sparrow_pid()
    result['sparrow_pid_before'] = pid
    before_stat = read_remote(f'/proc/{pid}/stat').decode().rsplit(') ', 1)[1].split()[19]
    result['sparrow_start_ticks_before'] = before_stat
    result['tombstones_before'] = shell('ls -l /data/tombstones', root=True)
    result['process_checks'] = []
    result['selinux_before'] = shell('getenforce')
    if result['selinux_before'] != 'Disabled':
        raise RuntimeError('The previously observed runtime environment changed')
    apk = shell('pm path com.rigol.scope').removeprefix('package:').strip()
    if not re.fullmatch(r'/data/app/com\.rigol\.scope-\d+/base\.apk', apk):
        raise RuntimeError('Unexpected active APK path')
    baseline = fingerprint([apk, '/rigol/shell/bootApp.sh', '/rigol/shell/start_rigol_app.sh', '/init.rc'])
    reference = hashlib.sha256((ROOT / 'build/inspection/Sparrow-installed.apk').read_bytes()).hexdigest()
    if baseline[apk] != reference:
        raise RuntimeError('Current APK bytes differ from the previously verified copy')
    result['hashes_before'] = baseline
    result['source_sha256'] = {name: hashlib.sha256((ROOT / name).read_bytes()).hexdigest()
                              for name in [str(script.relative_to(ROOT)),
                                           'integration/sparrow26/RuntimeMenu.java',
                                           'integration/sparrow26/RuntimeCapture.java',
                                           'integration/sparrow26/RuntimeDecode.java',
                                           'integration/sparrow26/RuntimeAnnotations.java',
                                           'integration/sparrow26/RuntimeExport.java',
                                           'src/mho984/pd/PacketCsv.java',
                                           'src/mho984/pd/PacketHistory.java',
                                           'src/mho984/pd/WaveformReplay.java',
                                           'src/mho984/pd/WaveformTimeline.java',
                                           'src/mho984/pd/PacketNavigation.java',
                                           'src/mho984/pd/RecordGate.java',
                                           'build/menu-probe/runtime-dex/classes.dex']}
    (OUT / 'before.json').write_text(json.dumps(result, indent=2))
    print('Baseline read; Sparrow PID', pid, flush=True)
    shell('mkdir ' + shlex.quote(REMOTE))
    created = True
    adb(PEER + ['push', str(TOOLS / 'frida-server'), REMOTE + '/frida-server'], 120)
    adb(PEER + ['push', str(ROOT / 'build/menu-probe/runtime-dex/classes.dex'), REMOTE + '/decoder.dex'])
    shell('mkdir ' + REMOTE + '/oat')
    shell('chown 1000:1000 ' + REMOTE + '/oat', root=True)
    parameters = {'pid': pid, 'token': TOKEN, 'dexPath': REMOTE + '/decoder.dex', 'cacheDir': REMOTE + '/oat',
                  'decodeTraceLimit': args.decode_trace_limit}

    shell('chmod 700 ' + shlex.quote(REMOTE + '/frida-server'))
    result['injector_version'] = shell(REMOTE + '/frida-server --version', root=True)
    print('Injector', result['injector_version'], flush=True)
    command = 'echo $$ > ' + REMOTE + '/injector.pid; exec ' + shlex.join([
        REMOTE + '/frida-server', '--listen', '127.0.0.1:28499', '--disable-preload'])
    stdout = (OUT / 'injector.stdout.log').open('wb')
    stderr = (OUT / 'injector.stderr.log').open('wb')
    process = subprocess.Popen(ADB + PEER + ['shell', 'su -c ' + shlex.quote(command)],
                               stdout=stdout, stderr=stderr, stdin=subprocess.DEVNULL)
    forward = adb(PEER + ['forward', 'tcp:0', 'tcp:28499']).decode().strip()
    if not forward.isdigit():
        raise RuntimeError('ADB did not allocate a forwarding port')
    time.sleep(2)
    device = frida.get_device_manager().add_remote_device('127.0.0.1:' + forward)
    session = timed_call('Attaching to Sparrow', lambda: device.attach(pid))
    messages = []
    def on_message(message, data):
        if data is not None:
            binary_name = 'capture-' + str(len(messages)) + '.bin'
            (OUT / binary_name).write_bytes(data)
            message = dict(message, binary_file=binary_name, binary_sha256=hashlib.sha256(data).hexdigest())
        messages.append(message)
        (OUT / 'messages.json').write_text(json.dumps(messages, indent=2))
        print(json.dumps(message), flush=True)
    def load_script():
        source = 'const config = ' + json.dumps(parameters) + ';\n' + script.read_text()
        (OUT / ('script-' + str(time.time_ns()) + '.js')).write_text(source)
        handle = timed_call('Creating menu script', lambda: session.create_script(source, runtime='qjs'))
        handle.on('message', on_message)
        timed_call('Loading menu script', handle.load)
        return handle
    script_handle = load_script()
    result['loaded'] = True
    result['controller_active'] = True
    (OUT / 'result.json').write_text(json.dumps(result, indent=2))
    (ROOT / 'build/menu-probe/current-session.json').write_text(json.dumps({'directory': str(OUT)}))
    print('CONTROLLER_READY ' + str(OUT), flush=True)
    deadline = float('inf') if args.keep_loaded else time.monotonic() + 1800
    while time.monotonic() < deadline and not (OUT / 'stop').exists():
        request_path = OUT / 'request.json'
        if request_path.exists():
            request = json.loads(request_path.read_text())
            request_path.unlink()
            response = {'id': request['id']}
            try:
                method = request['method']
                if method == 'reload':
                    timed_call('Cleaning menu hooks', script_handle.exports_sync.cleanup)
                    timed_call('Unloading script', script_handle.unload)
                    script_handle = None
                    script_handle = load_script()
                    response['result'] = 'reloaded'
                elif method == 'screenshot':
                    image = adb(PEER + ['exec-out', 'screencap -p'])
                    if not image.startswith(b'\x89PNG'): raise RuntimeError('Invalid screenshot')
                    capture = OUT / ('screen-' + str(request['id']) + '.png')
                    capture.write_bytes(image)
                    response['result'] = str(capture)
                else:
                    response['result'] = timed_call(method, lambda: getattr(script_handle.exports_sync, method)(*request.get('args', [])))
                current_pid = sparrow_pid()
                current_stat = read_remote(f'/proc/{current_pid}/stat').decode().rsplit(') ', 1)[1].split()[19]
                result['process_checks'].append({'method': method, 'args': request.get('args', []),
                    'pid': current_pid, 'start_ticks': current_stat,
                    'unchanged': current_pid == pid and current_stat == before_stat})
            except Exception as command_error:
                response['error'] = str(command_error)
                result.setdefault('command_errors', []).append({'method': request['method'], 'error': str(command_error)})
            (OUT / ('response-' + str(request['id']) + '.json')).write_text(json.dumps(response, indent=2))
            print('COMMAND_DONE ' + str(request['id']) + (' ERROR' if 'error' in response else ' OK'), flush=True)
        if process.poll() is not None: raise RuntimeError('Frida server exited unexpectedly')
        time.sleep(0.25)

except Exception as error:
    result['error'] = str(error)
    print('Probe result:', str(error), flush=True)
finally:
    cleanup_errors = []
    def attempt(label, function):
        try:
            return function()
        except Exception as error:
            cleanup_errors.append(label + ': ' + str(error))
            print(cleanup_errors[-1], flush=True)
    if script_handle is not None:
        result['menu_cleanup'] = attempt('Restore menu', lambda: timed_call('Restoring menu UI', script_handle.exports_sync.cleanup))
        attempt('Unload script', lambda: timed_call('Unloading script', script_handle.unload))
    if session is not None:
        attempt('Detach', lambda: timed_call('Detaching', session.detach))
    def stop_server():
        if process is None:
            return
        injector_pid = shell('cat ' + REMOTE + '/injector.pid', root=True, check=False).strip()
        if injector_pid.isdigit() and process.poll() is None:
            command_line = read_remote('/proc/' + injector_pid + '/cmdline', root=True).replace(b'\0', b' ')
            if (REMOTE + '/frida-server').encode() not in command_line:
                raise RuntimeError('Injector PID identity changed')
            shell('kill -INT ' + injector_pid, root=True)
        process.wait(timeout=15)
        stdout.close(); stderr.close()
        result['injector_exit'] = process.returncode
    attempt('Stop server', stop_server)
    def verify_device():
        if not baseline:
            return
        # Also observe after detachment; the former fault occurred during teardown.
        time.sleep(10)
        result['post_detach_observation_seconds'] = 10
        after_pid = sparrow_pid()
        after_stat = read_remote(f'/proc/{after_pid}/stat').decode().rsplit(') ', 1)[1].split()[19]
        result['same_sparrow_process'] = after_pid == pid and before_stat == after_stat
        result['sparrow_pid_after'] = after_pid
        result['sparrow_start_ticks_after'] = after_stat
        result['hashes_after'] = fingerprint(baseline)
        result['apk_and_boot_files_unchanged'] = baseline == result['hashes_after']
        result['selinux_after'] = shell('getenforce')
        maps = read_remote(f'/proc/{after_pid}/maps', root=True).decode()
        result['remaining_agent_maps'] = [line for line in maps.splitlines() if 'frida' in line.lower()]
        result['tombstones_after'] = shell('ls -l /data/tombstones', root=True)
        result['tombstones_unchanged'] = result['tombstones_before'] == result['tombstones_after']
        with socket.create_connection(('192.168.0.242', 5555), 5) as connection:
            connection.settimeout(5)
            connection.sendall(b'*IDN?\n')
            with connection.makefile('rb') as stream:
                after_identity = stream.readline(400).decode().strip().split(',')
        result['scpi_identity_unchanged'] = after_identity == identity
        image = adb(PEER + ['exec-out', 'screencap -p'])
        if not image.startswith(b'\x89PNG'): raise RuntimeError('Invalid final screenshot')
        (OUT / 'after-detach.png').write_bytes(image)
        logs = shell("logcat -d -v threadtime -s MHO984_USB_PD:I '*:S'")
        (OUT / 'device.log').write_text('\n'.join(line for line in logs.splitlines() if TOKEN in line) + '\n')
    attempt('Verify device', verify_device)
    def remove_scratch():
        if not created:
            return
        if not re.fullmatch(r'/data/local/tmp/mho984-pd-probe-[0-9a-f]{32}', REMOTE):
            raise RuntimeError('Invalid owned temporary path')
        shell('rm -rf ' + shlex.quote(REMOTE), root=True)
        shell('test ! -e ' + shlex.quote(REMOTE), root=True)
        result['temporary_directory_removed'] = True
    attempt('Remove owned scratch directory', remove_scratch)
    if cleanup_errors:
        result['cleanup_error'] = cleanup_errors
    result['controller_active'] = False
    (OUT / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
    if forward is not None:
        adb(PEER + ['forward', '--remove', 'tcp:' + forward], check=False)
    adb(['disconnect', '192.168.0.242:55555'], check=False)
    adb(['kill-server'], check=False)
print(json.dumps(result, indent=2), flush=True)
if (result.get('error') or result.get('cleanup_error') or result.get('command_errors') or not result['loaded']
        or not result.get('same_sparrow_process') or not result.get('apk_and_boot_files_unchanged')
        or result.get('remaining_agent_maps') or not result.get('scpi_identity_unchanged')
        or not result.get('tombstones_unchanged')
        or result.get('menu_cleanup', {}).get('errors')
        or result.get('menu_cleanup', {}).get('listeners', 0) != 0
        or any(not check['unchanged'] for check in result.get('process_checks', []))):
    raise SystemExit(1)
