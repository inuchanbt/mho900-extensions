package mho984.pd;

import android.util.Base64;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A temporary, passive acquisition. All I/O and decoding run inside Sparrow. */
final class RuntimeCapture {
    private final String token;
    private final Runnable changed;
    private Thread worker;
    private volatile boolean cancelled, closed, continuous;
    private volatile String phase = "", message = "CC1: D0 / CC2: D1 — ready", rows = "Capture CC to acquire and decode both inputs.";
    private volatile CountDownLatch pending;
    private volatile String response;
    private volatile JSONObject report = new JSONObject();
    private long sequence;
    private int slot;
    private int waitSeconds = 4, firstChannel;

    RuntimeCapture(String token, Runnable changed) { this.token = token; this.changed = changed; }
    synchronized boolean busy() { return worker != null && worker.isAlive(); }
    boolean live() { return continuous && busy(); }
    boolean stopping() { return cancelled && busy(); }
    String message() { return message; }
    String rows() { return rows; }
    String phase() { return phase; }
    JSONObject report() { return report; }
    synchronized void configure(int seconds, int channel) {
        if (busy() || seconds < 1 || seconds > 120 || channel < 0 || channel > 1) throw new IllegalArgumentException("Invalid capture request");
        waitSeconds = seconds; firstChannel = channel;
    }
    synchronized void start(int slot) {
        start(slot, false);
    }
    synchronized void startLive(int slot) { start(slot, true); }
    private synchronized void start(int slot, boolean live) {
        if (closed || busy()) return;
        this.slot = slot;
        continuous = live;
        cancelled = false;
        report = new JSONObject();
        rows = live ? "Waiting for new RUN records on CC1 / D0 and CC2 / D1..." : "Acquiring CC1 / D0 and CC2 / D1...";
        worker = new Thread(this::run, "USB-PD-capture");
        worker.start();
    }
    synchronized void accept(String value) {
        if (pending == null || phase.isEmpty()) return;
        response = value; phase = ""; pending.countDown();
    }
    synchronized void requestStop() {
        if (cancelled) return;
        cancelled = true; phase = "";
        if (pending != null) pending.countDown();
        if (worker != null) worker.interrupt();
    }
    void shutdown() throws Exception {
        Thread thread;
        synchronized (this) {
            closed = true;
            requestStop();
            thread = worker;
        }
        if (thread != null) thread.join(15000);
        if (thread != null && thread.isAlive()) throw new IllegalStateException("Capture restore still running");
        if (report.has("restoreError")) throw new IllegalStateException(report.optString("restoreError"));
    }
    private void update(String value) { message = value; if (!closed) changed.run(); }
    private void check() throws InterruptedException { if (cancelled) throw new InterruptedException("Capture cancelled"); }
    private JSONObject requestValue(String name) throws Exception {
        check();
        CountDownLatch latch = new CountDownLatch(1);
        synchronized (this) { response = null; pending = latch; phase = name; }
        if (!latch.await(10, TimeUnit.SECONDS)) throw new IOException("Native snapshot timed out");
        check();
        JSONObject answer = new JSONObject(response);
        if (answer.has("error")) throw new IOException(answer.getString("error"));
        return answer;
    }
    private JSONArray request(String name) throws Exception { return requestValue(name).getJSONArray("lanes"); }
    private void run() {
        JSONObject result = new JSONObject();
        Map<String,String> before = new LinkedHashMap<>();
        List<String> commands = new ArrayList<>();
        Scpi io = null;
        boolean changedSettings = false;
        try {
            put(result, "sequence", ++sequence); put(result, "source", "device-native-LA");
            put(result, "mode", continuous ? "continuous" : "single");
            update("Saving settings / acquiring D0 + D1...");
            io = new Scpi(commands);
            for (String q : queries()) before.put(q, io.query(q));
            put(result, "before", new JSONObject(before));
            check();
            changedSettings = true;
            if (!continuous) { io.write(":STOP"); Thread.sleep(150); }
            JSONArray baseline = request(continuous ? "LIVE_BASELINE" : "BEFORE");
            io.write(":TIM:ROLL 0"); io.write(":TIM:MODE MAIN");
            io.write(":LA:ENAB ON"); io.write(":LA:DIG:ENAB D0,ON"); io.write(":LA:DIG:ENAB D1,ON");
            io.write(":LA:POD1:THR 0.8"); io.write(":ACQ:MDEP 10M");
            io.write(":TIM:SCAL 0.02"); io.write(":TIM:OFFS 0.05");
            io.write(":TRIG:MODE PULS"); io.write(":TRIG:PULS:POL NEG");
            io.write(":TRIG:PULS:WHEN GLES"); io.write(":TRIG:PULS:UWID 0.0000045"); io.write(":TRIG:PULS:LWID 0.000001");
            Map<String,String> configured = new LinkedHashMap<>();
            for (String q : queries()) configured.put(q, io.query(q));
            configured.put(":ACQ:SRAT?", io.query(":ACQ:SRAT?"));
            put(result, "configured", new JSONObject(configured));
            if (continuous) {
                io.write(":TRIG:PULS:SOUR D1"); io.write(":TRIG:PULS:LEV 0.8");
                io.write(":TRIG:SWE AUTO"); io.write(":RUN");
                commands.add("[LIVE_BEGIN]");
                try { runLive(result, baseline, commands, io); }
                finally { commands.add("[LIVE_END]"); }
                return;
            }
            JSONArray attempts = new JSONArray(); put(result, "attempts", attempts);
            JSONObject best = null;
            for (int trigger = firstChannel; trigger < 3; trigger++) {
                check();
                update(trigger < 2 ? "Waiting for CC" + (trigger + 1) + " traffic..." : "Capturing idle levels...");
                io.write(":STOP"); io.write(":TRIG:PULS:SOUR D" + Math.min(trigger, 1));
                io.write(":TRIG:PULS:LEV 0.8");
                JSONArray states = new JSONArray();
                if (trigger < 2) {
                    io.write(":SING"); Thread.sleep(300);
                    long end = System.nanoTime() + waitSeconds * 1000000000L;
                    while (System.nanoTime() < end) {
                        check(); String state = io.query(":TRIG:STAT?"); states.put(state);
                        if ("STOP".equals(state)) break;
                        Thread.sleep(150);
                    }
                } else {
                    io.write(":TRIG:SWE AUTO"); io.write(":RUN"); Thread.sleep(1200);
                    states.put(io.query(":TRIG:STAT?"));
                }
                io.write(":STOP"); Thread.sleep(200);
                JSONArray lanes = request("READY");
                JSONObject decoded = decode(lanes, baseline);
                put(decoded, "triggerChannel", trigger < 2 ? trigger : -1);
                put(decoded, "triggerStates", states); attempts.put(decoded);
                if (best == null || quality(decoded) >= quality(best)) best = decoded;
                if (decoded.getInt("validFrames") > 0) break;
            }
            if (best != null) {
                put(result, "capture", best);
                rows = best.getString("displayRows");
                update(best.getString("summary"));
            }
        } catch (InterruptedException error) {
            put(result, "cancelled", true); update(continuous ? "Live stopped; restoring settings..." : "Capture cancelled");
        } catch (Exception error) {
            put(result, "error", error.toString()); update("Capture failed: " + error.getMessage());
        } finally {
            // Interrupting acquisition must never interrupt restoration.
            Thread.interrupted(); phase = ""; pending = null;
            if (changedSettings) {
                try {
                    if (io != null) io.close();
                    io = new Scpi(commands);
                    io.write(":STOP");
                    io.write(":TRIG:PULS:WHEN GLES");
                    for (String q : new String[]{":TRIG:PULS:SOUR?",":TRIG:PULS:POL?",":TRIG:PULS:UWID?",":TRIG:PULS:LWID?",":TRIG:PULS:WHEN?",":TRIG:PULS:LEV?"})
                        io.write(q.substring(0,q.length()-1)+" "+before.get(q));
                    for (String q : new String[]{":TRIG:MODE?",":TRIG:EDGE:SOUR?",":TRIG:EDGE:SLOP?",":TRIG:SWE?",":TIM:SCAL?",":TIM:OFFS?",":TIM:ROLL?",":TIM:MODE?",":ACQ:MDEP?",":LA:POD1:THR?"}) {
                        String value = before.get(q);
                        if (q.equals(":ACQ:MDEP?")) value = depth(value);
                        io.write(q.substring(0, q.length()-1) + " " + value);
                    }
                    for (int i=0;i<16;i++) io.write(":LA:DIG:ENAB D"+i+","+before.get(":LA:DIG:ENAB? D"+i));
                    io.write(":LA:ENAB " + before.get(":LA:ENAB?"));
                    if (!"STOP".equals(before.get(":TRIG:STAT?"))) io.write(":RUN");
                    Thread.sleep(300);
                    Map<String,String> after = new LinkedHashMap<>(); boolean restored = true;
                    for (String q : queries()) {
                        String value = io.query(q); after.put(q, value);
                        if (!q.equals(":TRIG:STAT?") && !value.equals(before.get(q))) restored = false;
                    }
                    put(result, "after", new JSONObject(after)); put(result, "measurementSettingsRestored", restored);
                    if (!restored) throw new IOException("Measurement settings differ after restoration");
                } catch (Exception error) { put(result, "restoreError", error.toString()); update("Restore failed: " + error.getMessage()); }
            }
            if (io != null) try { io.close(); } catch (Exception ignored) { }
            put(result, "controlCommands", new JSONArray(commands));
            put(result, "active", false);
            if (continuous && !result.has("error") && !result.has("restoreError"))
                update("LIVE stopped | " + result.optInt("records") + " records | settings restored");
            report = result;
            Log.i("MHO984_USB_PD", token + " USB_PD_CAPTURE_COMPLETE " + (continuous ? message : result));
            if (!closed) changed.run();
        }
    }
    private void runLive(JSONObject result, JSONArray baseline, List<String> commands, Scpi io) throws Exception {
        RecordGate gate = new RecordGate(baseline.getJSONObject(0).getString("sampleTimeStamp"));
        Deque<JSONObject> history = new ArrayDeque<>(), recent = new ArrayDeque<>();
        int records=0, duplicates=0, mismatches=0, empty=0, paused=0, unsupported=0, valid=0, frames=0;
        long started=System.nanoTime(); String status="RUN";
        put(result,"active",true);
        while (true) {
            check();
            JSONObject snapshot=requestValue("LIVE");
            if (snapshot.optBoolean("paused")) { paused++; status="STOP - waiting for RUN"; }
            else if (snapshot.optBoolean("duplicate")) duplicates++;
            else if (snapshot.optBoolean("mismatch")) mismatches++;
            else {
                JSONArray lanes=snapshot.getJSONArray("lanes");
                JSONObject a=lanes.getJSONObject(0), b=lanes.getJSONObject(1);
                RecordGate.Result decision=gate.accept(a.getString("sampleTimeStamp"),b.getString("sampleTimeStamp"),a.getInt("samples"),b.getInt("samples"),a.getDouble("intervalSeconds"),b.getDouble("intervalSeconds"),a.getDouble("originSeconds"),b.getDouble("originSeconds"));
                if (decision==RecordGate.Result.NEW) {
                    JSONObject decoded=decode(lanes,baseline); records++;
                    put(decoded,"recordNumber",records); put(decoded,"recordId",a.getString("sampleTimeStamp"));
                    put(decoded,"runningBefore",snapshot.getBoolean("runningBefore")); put(decoded,"runningAfter",snapshot.getBoolean("runningAfter"));
                    valid+=decoded.getInt("validFrames"); frames+=decoded.getJSONArray("frames").length();
                    put(result,"capture",decoded);
                    JSONObject observation=new JSONObject();
                    for(String key:new String[]{"recordNumber","recordId","runningBefore","runningAfter","validFrames"})put(observation,key,decoded.get(key));
                    put(observation,"elapsedSeconds",(System.nanoTime()-started)/1e9);
                    recent.addLast(observation);while(recent.size()>16)recent.removeFirst();
                    if(decoded.getJSONArray("frames").length()>0) {
                        history.addFirst(decoded);while(history.size()>4)history.removeLast();
                        Log.i("MHO984_USB_PD",token+" USB_PD_LIVE_RECORD "+observation);
                    }
                    StringBuilder text=new StringBuilder("Latest record #"+records+" | CC1: "+a.optInt("edges")+" edges | CC2: "+b.optInt("edges")+" edges\nRecent packets (record / trigger-relative time):\n");
                    int shown=0;
                    for(JSONObject record:history) {
                        JSONArray values=record.getJSONArray("frames");
                        for(int i=0;i<values.length() && shown<60;i++,shown++) {
                            JSONObject f=values.getJSONObject(i);
                            text.append(String.format(Locale.US,"R%d CC%d %+.1f us  %s  %s  %s\n",record.getInt("recordNumber"),f.getInt("channel")+1,f.getDouble("startSeconds")*1e6,f.getString("address"),f.getString("message"),f.getString("status")));
                        }
                    }
                    if(history.isEmpty())text.append("No USB PD packets observed yet.");
                    rows=text.toString();
                    if(records%5==0)status=io.query(":TRIG:STAT?");else status="RUN";
                } else if(decision==RecordGate.Result.DUPLICATE)duplicates++;
                else if(decision==RecordGate.Result.MISMATCH)mismatches++;
                else if(decision==RecordGate.Result.EMPTY)empty++;
                else { unsupported++; status="sample rate below 3 MSa/s"; }
            }
            put(result,"records",records);put(result,"duplicatePolls",duplicates);put(result,"mismatchedPairs",mismatches);
            put(result,"emptyPolls",empty);put(result,"pausedPolls",paused);put(result,"unsupportedPolls",unsupported);
            put(result,"observedFrames",frames);put(result,"observedCrcValidFrames",valid);
            put(result,"elapsedSeconds",(System.nanoTime()-started)/1e9);
            put(result,"recentRecords",new JSONArray(recent));put(result,"recentPacketCaptures",new JSONArray(history));
            put(result,"controlCommands",new JSONArray(commands));
            report=new JSONObject(result.toString()); // Immutable snapshot for the UI and RPC reader.
            update("LIVE "+status+" | R"+records+" | "+valid+" CRC OK");
            Thread.sleep(250);
        }
    }
    private JSONObject decode(JSONArray lanes, JSONArray baseline) throws Exception {
        if (lanes.length()!=2) throw new IOException("Both CC lanes required");
        JSONObject a=lanes.getJSONObject(0), b=lanes.getJSONObject(1);
        if (!a.getString("sampleTimeStamp").equals(b.getString("sampleTimeStamp")) || a.getInt("samples")!=b.getInt("samples")
                || a.getDouble("intervalSeconds")!=b.getDouble("intervalSeconds") || a.getDouble("originSeconds")!=b.getDouble("originSeconds"))
            throw new IOException("CC lanes are from different acquisitions");
        JSONArray frames = new JSONArray(), metadata = new JSONArray();
        StringBuilder display = new StringBuilder(); int valid = 0; boolean fresh = true;
        for (int channel=0;channel<2;channel++) {
            JSONObject lane=lanes.getJSONObject(channel);
            if (lane.getInt("channel")!=channel) throw new IOException("Unexpected CC channel");
            String encoded=lane.getString("packed"); lane.remove("packed"); metadata.put(lane);
            int count=lane.getInt("samples");
            boolean current=count>0 && !lane.getString("sampleTimeStamp").equals(baseline.getJSONObject(channel).getString("sampleTimeStamp"));
            fresh &= current;
            final List<UsbPdBus.Packet> packets=new ArrayList<>();
            if (current && lane.has("flat")) {
                int level=lane.getInt("flat");
                if((level!=0 && level!=1) || lane.getInt("edges")!=0
                        || lane.getInt("zeros")!=(level==0?count:0) || lane.getInt("ones")!=(level==1?count:0))
                    throw new IOException("Invalid flat-line snapshot");
            } else if (current) {
                byte[] bits=Base64.decode(encoded,Base64.DEFAULT);
                if (bits.length!=(count+7)/8 || lane.getDouble("intervalSeconds")<=0) throw new IOException("Invalid sample buffer");
                DigitalBus.Input input=new DigitalBus.Input(slot,channel,sequence,1.0/lane.getDouble("intervalSeconds"),0,lane.getDouble("originSeconds"));
                try (DigitalBus.Capture capture=new UsbPdBus().open(input,event->packets.add((UsbPdBus.Packet)event))) {
                    capture.acceptChannelBits(channel,ByteBuffer.wrap(bits),0,count,0);
                }
            }
            int laneValid=0;
            for (UsbPdBus.Packet p:packets) if(p.frame.status==UsbPdDecoder.Status.OK) laneValid++;
            display.append(String.format(Locale.US,"CC%d / D%d: %,d samples, %,d edges, %d frames (%d CRC OK)%s\n",channel+1,channel,count,lane.optInt("edges"),packets.size(),laneValid,current?"":" — no fresh record"));
            valid+=laneValid;
            for (UsbPdBus.Packet p:packets) {
                UsbPdDecoder.Frame f=p.frame;
                JSONObject row=new JSONObject(); put(row,"channel",channel); put(row,"startSeconds",p.input.secondsAt(f.startSample));
                put(row,"endSeconds",p.input.secondsAt(f.endSample)); put(row,"address",f.address.label); put(row,"message",f.messageName());
                put(row,"status",f.status.name()); put(row,"header",f.header()); put(row,"wireHex",hex(f.wireBytes)); frames.put(row);
                if(frames.length()<=60) display.append(String.format(Locale.US,"  %+.3f us  %s  %s  ID%d  %s\n",p.input.secondsAt(f.startSample)*1e6,f.address.label,f.messageName(),(f.header()>>9)&7,f.status));
            }
        }
        JSONObject result=new JSONObject(); put(result,"lanes",metadata); put(result,"frames",frames); put(result,"validFrames",valid); put(result,"fresh",fresh);
        put(result,"displayRows",display.toString());
        put(result,"summary","Captured CC1 / CC2: "+frames.length()+" frames, "+valid+" CRC OK"+(fresh?"":" (no fresh acquisition)"));
        return result;
    }
    private static long quality(JSONObject value) throws Exception {
        long edges=0; JSONArray lanes=value.getJSONArray("lanes");
        for(int i=0;i<lanes.length();i++)edges+=lanes.getJSONObject(i).optInt("edges");
        return value.getInt("validFrames")*1000000000L+value.getJSONArray("frames").length()*10000000L+edges+(value.getBoolean("fresh")?1:0);
    }
    private static String hex(byte[] data) { StringBuilder b=new StringBuilder(); for(byte v:data)b.append(String.format(Locale.US,"%02x",v&255));return b.toString(); }
    private static void put(JSONObject target,String key,Object value) { try { target.put(key,value); } catch(Exception e) { throw new IllegalArgumentException(e); } }
    private static List<String> queries() {
        List<String> q=new ArrayList<>(Arrays.asList(":LA:ENAB?",":LA:POD1:THR?",":TIM:SCAL?",":TIM:OFFS?",":TIM:ROLL?",":TIM:MODE?",":ACQ:MDEP?",":TRIG:MODE?",":TRIG:EDGE:SOUR?",":TRIG:EDGE:SLOP?",":TRIG:SWE?",":TRIG:STAT?"));
        q.addAll(Arrays.asList(":TRIG:PULS:SOUR?",":TRIG:PULS:POL?",":TRIG:PULS:UWID?",":TRIG:PULS:LWID?",":TRIG:PULS:WHEN?",":TRIG:PULS:LEV?"));
        for(int i=0;i<16;i++)q.add(":LA:DIG:ENAB? D"+i);return q;
    }
    private static String depth(String text) {
        if(text.equalsIgnoreCase("AUTO"))return "AUTO";
        long n=(long)Double.parseDouble(text);
        if(n>=1000000 && n%1000000==0)return (n/1000000)+"M";
        if(n>=1000 && n%1000==0)return (n/1000)+"k";
        throw new IllegalArgumentException("Unsupported saved memory depth: "+text);
    }
    private static final class Scpi implements AutoCloseable {
        final Socket socket=new Socket(); final BufferedReader reader; final OutputStream output;
        final List<String> commands;
        Scpi(List<String> commands) throws IOException {
            this.commands=commands;
            socket.connect(new InetSocketAddress("127.0.0.1",5555),2000);socket.setSoTimeout(2000);
            reader=new BufferedReader(new InputStreamReader(socket.getInputStream(),"US-ASCII"));output=socket.getOutputStream();
        }
        void write(String value) throws IOException,InterruptedException { if(!value.contains("?"))commands.add(value);output.write((value+"\n").getBytes("US-ASCII"));output.flush();Thread.sleep(40); }
        String query(String value) throws Exception { write(value);String s=reader.readLine();if(s==null)throw new EOFException("SCPI closed");return s.trim(); }
        public void close() throws IOException { socket.close(); }
    }
}
