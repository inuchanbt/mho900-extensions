'use strict';

// The host prepends probeParameters with the expected PID and a unique token.
try {
    const parameters = probeParameters;
    send({event: 'script-started', token: parameters.token, pid: Process.id});
    // cmdline is NUL-separated binary data, not a UTF-8 text file.
    const commandLine = new Uint8Array(File.readAllBytes('/proc/self/cmdline'));
    const nameEnd = commandLine.indexOf(0);
    if (nameEnd < 0 || nameEnd > 128) {
        throw new Error('Unexpected process command line');
    }
    const processName = String.fromCharCode.apply(null, commandLine.slice(0, nameEnd));
    if (processName !== 'com.rigol.scope' || Process.id !== parameters.pid) {
        throw new Error('Sparrow process identity mismatch');
    }
    const logWrite = new NativeFunction(
        Module.getExportByName('liblog.so', '__android_log_write'),
        'int', ['int', 'pointer', 'pointer']
    );
    const message = 'LOAD_OK token=' + parameters.token +
        ' pid=' + Process.id + ' process=' + processName + ' arch=' + Process.arch;
    const result = logWrite(4, Memory.allocUtf8String('MHO984_PD_PROBE'),
        Memory.allocUtf8String(message));
    if (result < 0) {
        throw new Error('Android log write failed: ' + result);
    }
    send({event: 'load-ok', token: parameters.token, pid: Process.id,
        process: processName, arch: Process.arch, logResult: result});
} catch (error) {
    send({event: 'load-error', message: String(error), stack: error.stack});
    throw error;
}
