'use strict';

// No Java method replacements, registered JNI callbacks, or Frida UI Runnables.
// Ordinary Java listeners and a Java Handler own every UI operation.
let Menu = null, factory = null;
function inJava(work) {
    return new Promise((resolve, reject) => Java.perform(() => {
        try { resolve(work()); } catch (error) { reject(error); }
    }));
}
function parse(value) { return JSON.parse(String(value)); }
function invoke(method, args = []) {
    return inJava(() => {
        if (!Menu) throw new Error('Extension not installed');
        return parse(Menu[method](...args));
    });
}
const moduleName='libscope-auklet.so';
function fn(name,ret,args) {
 const address=Module.getExportByName(moduleName,name);
 return new NativeFunction(address,ret,args);
}
const ctor=fn('_ZN9CScopeWfmC1Ev','void',['pointer']);
const dtor=fn('_ZN9CScopeWfmD1Ev','void',['pointer']);
const trace=fn('_Z20DrvWaveform_GetTrace4ChanR9CScopeWfmji','int',['int','pointer','uint','int']);
const length=fn('_ZN9CScopeWfm9getLengthEv','int',['pointer']);
const start=fn('_ZN9CScopeWfm8getStartEv','int',['pointer']);
const bpp=fn('_ZN9CScopeWfm6getBppEv','int',['pointer']);
const point=fn('_ZNK9CScopeWfm8getPointEv','pointer',['pointer']);
const rate=fn('_ZN13CScopeWfmAttr13getSampleRateEv','int64',['pointer']);
const tick=fn('_ZN13CScopeWfmAttr9getlltIncEv','int64',['pointer']);
const origin=fn('_ZN13CScopeWfmAttr7getllt0Ev','int64',['pointer']);
const real=fn('_ZN9CMathReal8toDoubleEv','double',['pointer']);
const stamp=fn('_ZN9CScopeWfm12getTimeStampEv','uint64',['pointer']);
const sampleStamp=fn('_ZN9CScopeWfm18getSampleTimeStampEv','uint64',['pointer']);
const running=fn('_Z14API_GetRunningv','bool',[]);
const compareBytes=new NativeFunction(Module.getExportByName('libc.so','memcmp'),'int',['pointer','pointer','ulong']);
const clearBytes=new NativeFunction(Module.getExportByName('libc.so','memset'),'pointer',['pointer','int','ulong']);
// Pure packing of caller-owned trace copies; no hooks or callbacks into vendor code.
const packingModule=new CModule(`
int pack16(const unsigned short *s, unsigned int n, unsigned char *bits, char *out, unsigned int *counts) {
 const char alphabet[]="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
 unsigned int bytes=(n+7)/8,i,j=0;counts[0]=counts[1]=counts[2]=0;
 for(i=0;i<bytes;i++)bits[i]=0;
 for(i=0;i<n;i++) {
  if(s[i]>1)return -1;
  counts[s[i]]++;if(i && s[i]!=s[i-1])counts[2]++;
  if(s[i])bits[i/8]|=1<<(7-(i%8));
 }
 for(i=0;i<bytes;i+=3) {
  unsigned int a=bits[i],b=i+1<bytes?bits[i+1]:0,c=i+2<bytes?bits[i+2]:0;
  out[j++]=alphabet[a>>2];out[j++]=alphabet[((a&3)<<4)|(b>>4)];
  out[j++]=i+1<bytes?alphabet[((b&15)<<2)|(c>>6)]:'=';out[j++]=i+2<bytes?alphabet[c&63]:'=';
 }
 out[j]=0;return j;
}
`);
const packNative=new NativeFunction(packingModule.pack16,'int',['pointer','uint','pointer','pointer','pointer']);
let flatSize=0,flatZero=null,flatOne=null;
// GetTrace locks the driver and deep-copies into these caller-owned objects.
// A pair is published only when both copied records have identical identities/clocks.
let liveRecord = null, liveEvidenceRecords = 0;
let decodeRevision = '', decodeRecords = {}, decodeEvidence = 0;
function decodeSnapshot(phase) {
 const parts=phase.split(':'), channels=parts[2].split(',').map(Number);
 if(channels.length<1 || channels.length>4 || channels.some(c=>!Number.isInteger(c)||c<0||c>15))throw new Error('Invalid decode inputs');
 if(decodeRevision!==parts[1]) {decodeRevision=parts[1];decodeRecords={};decodeEvidence=0;}
 const runningBefore=!!running(), copies=[];
 try {
  for(const channel of channels)copies.push(copyTrace(channel));
  const runningAfter=!!running(), first=copies[0].result;
  observeRecords(copies,runningAfter);
  if(runningBefore!==runningAfter || copies.some(c=>c.result.sampleTimeStamp!==first.sampleTimeStamp))
   return {mismatch:true,runningBefore,runningAfter};
  const lanes=[], unchangedRecords={};
  for(const copy of copies) {
   const r=copy.result, key=[r.sampleTimeStamp,r.samples,r.intervalSeconds,r.originSeconds].join('/');
   if(decodeRecords[r.channel]===key){unchangedRecords[r.channel]=r.sampleTimeStamp;continue;}
   const data=packTrace(copy);decodeRecords[r.channel]=key;lanes.push(r);
   if(data && r.edges>30 && decodeEvidence<(config.decodeTraceLimit || 8)) {
    decodeEvidence++;const info=Object.assign({},r);delete info.packed;
    send({event:'USB_PD_DECODE_TRACE',format:'MSB-first packed bits',mode:'decode',runningBefore,runningAfter,...info},data);
   }
  }
  // Packing/decoding must not authorize annotations for a superseded waveform.
  const observed=[];
  try {for(const channel of channels)observed.push(copyTrace(channel));observeRecords(observed,!!running());}
  finally {for(const copy of observed)dtor(copy.wave);}
  return {lanes,unchangedRecords,runningBefore,runningAfter};
 } finally {for(const copy of copies)dtor(copy.wave);}
}
function observeRecords(copies,isRunning) {
 const records={};for(const copy of copies)records[copy.result.channel]=copy.result.sampleTimeStamp;
 Menu.observeRecords(JSON.stringify({running:isRunning,records}));
}
function copyTrace(channel) {
 const w=Memory.alloc(0x168); ctor(w);
 try {
  const rc=trace(channel+9,w,0,5);
  const n=length(w), offset=start(w), bytes=bpp(w), base=real(w.add(0x10));
  if(rc!==0 || n<0 || n>5000000 || offset<0 || bytes!==2 || offset+n>w.add(0x100).readS32())
   throw new Error('Unexpected native trace contract: '+JSON.stringify({rc,n,offset,bytes}));
  return {wave:w,result:{channel,rc,samples:n,start:offset,bytesPerSample:bytes,
   hardwareSampleRate:String(rate(w)),timeUnitSeconds:base,intervalSeconds:Number(tick(w))*base,
   originSeconds:Number(origin(w))*base,timeStamp:String(stamp(w)),sampleTimeStamp:String(sampleStamp(w)),packed:''}};
 } catch(error) {dtor(w);throw error;}
}
function packTrace(copy) {
 const r=copy.result, n=r.samples;
 if(!n)return null;
 const pointer=point(copy.wave);
 if(pointer.isNull())throw new Error('Missing trace data');
 const source=pointer.add(r.start*2), level=source.readU16();
 if(flatSize!==n) {
  flatZero=Memory.alloc(n*2);clearBytes(flatZero,0,n*2);
  flatOne=Memory.alloc(n*2);flatOne.writeByteArray(new Uint16Array(n).fill(1).buffer);flatSize=n;
 }
 if((level===0 || level===1) && compareBytes(source,level?flatOne:flatZero,n*2)===0) {
  Object.assign(r,{flat:level,zeros:level?0:n,ones:level?n:0,edges:0});
  // No sample-by-sample JavaScript/Java work for a verified constant input.
  return new Uint8Array(Math.ceil(n/8)).fill(level?255:0).buffer;
 }
 const count=Math.ceil(n/8),packed=Memory.alloc(count),encoded=Memory.alloc(Math.ceil(count/3)*4+1),stats=Memory.alloc(12);
 const bytes=packNative(source,n,packed,encoded,stats);
 if(bytes<0)throw new Error('Non-binary LA samples');
 Object.assign(r,{zeros:stats.readU32(),ones:stats.add(4).readU32(),edges:stats.add(8).readU32()});
 r.packed=encoded.readUtf8String(bytes);
 return packed.readByteArray(count);
}
function nativeSnapshot(phase) {
 if(phase.startsWith('DECODE:'))return decodeSnapshot(phase);
 const live=phase==='LIVE', baseline=phase==='LIVE_BASELINE';
 const runningBefore=!!running();
 if(live && !runningBefore)return {paused:true};
 if(!live && !baseline && runningBefore)throw new Error('STOP acquisition before single snapshot');
 let a=null,b=null;
 try {
  a=copyTrace(0);b=copyTrace(1);
  const x=a.result,y=b.result;
  if(baseline){liveRecord=x.sampleTimeStamp;liveEvidenceRecords=0;}
  const runningAfter=!!running();
  if(live && !runningAfter)return {paused:true};
  if(x.sampleTimeStamp!==y.sampleTimeStamp || x.samples!==y.samples || x.intervalSeconds!==y.intervalSeconds || x.originSeconds!==y.originSeconds) {
   if(live)return {mismatch:true};
   throw new Error('CC lanes are from different acquisitions');
  }
  if(live && x.sampleTimeStamp===liveRecord && x.samples>0)return {duplicate:true,recordId:liveRecord};
  let data=[];
  if(phase==='READY' || live)data=[packTrace(a),packTrace(b)];
  if(live && x.samples>0)liveRecord=x.sampleTimeStamp;
  // Bound disk/log evidence in long sessions; decoding itself always stays on-device.
  const save=!live || ((x.edges>30 || y.edges>30) && liveEvidenceRecords<8);
  if(save && data.length) {
   if(live)liveEvidenceRecords++;
   for(let i=0;i<2;i++)if(data[i]) {
    const info=Object.assign({},i===0?x:y);delete info.packed;
    send({event:'USB_PD_LIVE_TRACE',format:'MSB-first packed bits',token:config.token,pid:Process.id,
      mode:live?'continuous':'single',runningBefore,runningAfter,...info},data[i]);
   }
  }
  return {lanes:[x,y],runningBefore,runningAfter};
 } finally {if(a)dtor(a.wave);if(b)dtor(b.wave);}
}

function encode64(bytes) {
 const alphabet='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
 let out=[];
 for(let i=0;i<bytes.length;i+=3) {
  const a=bytes[i], b=bytes[i+1]||0, c=bytes[i+2]||0;
  out.push(alphabet[a>>>2],alphabet[((a&3)<<4)|(b>>>4)],i+1<bytes.length?alphabet[((b&15)<<2)|(c>>>6)]:'=',i+2<bytes.length?alphabet[c&63]:'=');
 }
 return out.join('');
}
let pollTimer=null, pollWork=null;
function pollCapture() {
 if(pollWork || !Menu) return;
 pollWork=inJava(()=>{
  const phase=String(Menu.capturePhase());
  if(!phase) return;
  let value;
  try { value=nativeSnapshot(phase); }
  catch(error) { value={error:String(error)}; }
  Menu.acceptCapture(JSON.stringify(value));
 }).catch(error=>send({event:'USB_PD_POLL_ERROR',error:String(error)})).finally(()=>{pollWork=null;});
}

rpc.exports = {
    install(decoderOnly = false) {
        decoderOnly = decoderOnly === true;
        return inJava(() => {
            if (Menu || Process.id !== config.pid) throw new Error('Unexpected process/session');
            const app = Java.use('android.app.ActivityThread').currentApplication();
            if (String(app.getPackageName()) !== 'com.rigol.scope') throw new Error('Wrong process');
            const loader = Java.use('dalvik.system.DexClassLoader').$new(
                config.dexPath, config.cacheDir, null, app.getClassLoader());
            factory = Java.ClassFactory.get(loader);
            factory.cacheDir = config.cacheDir;
            factory.codeCacheDir = config.cacheDir;
            Menu = factory.use('mho984.pd.RuntimeMenu');
            const result = parse(Menu.install(config.token, decoderOnly, config.cacheDir));
            pollTimer=setInterval(pollCapture,100);
            send({event:'USB_PD_JAVA_MENU_INSTALLED', pid:Process.id, token:config.token,
                javaMethodHooks:0, decoderOnly});
            return result;
        });
    },
    open(slot = 1) { return invoke('open', [slot]); },
    choices() { return invoke('choices'); },
    clickchoice(label) { return invoke('clickChoice', [label]); },
    capture(seconds = 4, channel = 0) { return invoke('capture', [seconds, channel]); },
    live() { return invoke('live'); },
    stoplive() { return invoke('stopLive'); },
    control(name) { return invoke('control', [name]); },
    pick(label) { return invoke('pick', [label]); },
    hide() { return invoke('hide'); },
    tablerow(slot, row) { return invoke('tableRow', [slot, row]); },
    tablejump(slot) { return invoke('tableJump', [slot]); },
    savecsv() { return invoke('saveCsv'); },
    cancelexport() { return invoke('cancelExport'); },
    capturereport() { return invoke('captureReport'); },
    status() { return Menu ? invoke('status') : {installed:false}; },
    health() { return invoke('health'); },
    async cleanup() {
        if(pollTimer) {clearInterval(pollTimer);pollTimer=null;}
        if(pollWork) await pollWork;
        return inJava(() => {
            if (!Menu) return {removed:true, listeners:0};
            const result = parse(Menu.cleanup());
            Menu.barrier();
            result.uiBarrierCompleted = true;
            send({event:'USB_PD_JAVA_MENU_REMOVED', pid:Process.id, token:config.token, ...result});
            Menu = null;
            factory = null;
            flatZero=null;flatOne=null;flatSize=0;
            return result;
        });
    }
};
