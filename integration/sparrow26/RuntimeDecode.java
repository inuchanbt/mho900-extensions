package mho984.pd;

import android.util.Base64;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Decode the user's current records. This worker never writes acquisition settings. */
final class RuntimeDecode {
    private final Runnable changed;
    private final Map<Integer, JSONObject> latest = new HashMap<>();
    private final Map<Integer, JSONObject> packets = new HashMap<>();
    private final PacketHistory history=new PacketHistory();
    private final WaveformReplay[] replays = new WaveformReplay[16];
    private long displayRevision;
    private volatile int[] channels = new int[0];
    private volatile long revision;
    private volatile boolean closed;
    private volatile String phase = "", response;
    private volatile CountDownLatch pending;
    private volatile JSONObject report = new JSONObject();
    private volatile JSONObject observed = new JSONObject();
    private volatile long observedAt;
    private Thread worker;

    RuntimeDecode(Runnable changed) { this.changed = changed; }
    synchronized void channels(int[] values) {
        int[] next = values.clone(); Arrays.sort(next);
        for (int c : next) if (c < 0 || c > 15) throw new IllegalArgumentException("D0-D15 required");
        if (Arrays.equals(channels, next)) return;
        channels = next; revision++; latest.clear(); packets.clear();
        try { report = copyReport().put("active", next.length > 0); } catch (Exception error) { throw new IllegalStateException(error); }
        if ((worker == null || !worker.isAlive()) && next.length > 0) {
            worker = new Thread(this::run, "USB-PD-decode"); worker.start();
        }
    }
    String phase() { return phase; }
    synchronized void accept(String value) {
        if (pending == null || phase.isEmpty()) return;
        response = value; phase = ""; pending.countDown();
    }
    synchronized JSONObject latest(int channel) { return latest.get(channel); }
    synchronized JSONObject packets(int channel) { return packets.get(channel); }
    PacketHistory.Snapshot history(int channel) {return history.snapshot(channel);}
    private void remember(JSONObject record, String historyId)throws Exception {
        // Called by decode worker outside RuntimeDecode's short UI-facing lock.
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())throw new IllegalStateException("History append on UI thread");
        List<PacketCsv.Row> rows=new ArrayList<>();JSONArray frames=record.getJSONArray("frames");
        for(int i=0;i<frames.length();i++){
            JSONObject f=frames.getJSONObject(i);rows.add(new PacketCsv.Row(f.getDouble("startSeconds"),f.getDouble("endSeconds"),
                    f.getString("address"),f.getString("message"),f.getString("status"),f.getInt("header"),f.getString("wireHex")));
        }
        history.append(record.getInt("channel"),historyId,record.getDouble("intervalSeconds"),rows);
    }
    private JSONObject copyReport()throws Exception {
        // Reports and their published lane objects are immutable after publication.
        JSONObject source=report,copy=new JSONObject();Iterator<String> keys=source.keys();
        while(keys.hasNext()){String key=keys.next();copy.put(key,source.get(key));}return copy;
    }
    JSONObject report() { return report; }
    void observe(String value) throws Exception { observed = new JSONObject(value); observedAt = android.os.SystemClock.uptimeMillis(); }
    JSONObject observed() { return observed; }
    long observationAge() { return android.os.SystemClock.uptimeMillis() - observedAt; }
    void shutdown() throws Exception {
        closed = true; phase = "";
        CountDownLatch latch = pending; if (latch != null) latch.countDown();
        if (worker != null) { worker.interrupt(); worker.join(5000); }
        if (worker != null && worker.isAlive()) throw new IllegalStateException("Decode worker still running");
        synchronized (this) { latest.clear(); packets.clear(); channels = new int[0]; }
        report = copyReport().put("active", false).put("workerStopped", true);
    }
    private void run() {
        int records = 0, frames = 0, valid = 0, mismatches = 0, replayAliases = 0;
        JSONObject lastReplay = null;
        long seenGeneration = -1;
        try {
            while (!closed) {
                int[] wanted; long generation;
                synchronized (this) { wanted = channels.clone(); generation = revision; }
                if (wanted.length == 0) { Thread.sleep(150); continue; }
                StringBuilder request = new StringBuilder("DECODE:").append(generation).append(":");
                for (int i = 0; i < wanted.length; i++) { if (i > 0) request.append(','); request.append(wanted[i]); }
                CountDownLatch latch = new CountDownLatch(1);
                synchronized (this) { response = null; pending = latch; phase = request.toString(); }
                if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Native decode snapshot timed out");
                if (closed) break;
                JSONObject value = new JSONObject(response);
                if (generation != revision) continue;
                if (value.has("error")) throw new IllegalStateException(value.getString("error"));
                boolean running = value.optBoolean("runningAfter");
                long now = SystemClock.elapsedRealtime();
                if (generation != seenGeneration) {
                    // Keep history across input changes; the replay window needs a continuous observation.
                    Arrays.fill(replays, null);
                    seenGeneration = generation;
                }
                if (value.optBoolean("mismatch")) mismatches++;
                JSONObject unchanged = value.optJSONObject("unchangedRecords");
                for (int channel : wanted) {
                    WaveformReplay replay = replays[channel];
                    if (replay == null) replays[channel] = replay = new WaveformReplay();
                    replay.observeRunState(running, now);
                    if (unchanged != null) replay.stillDisplayed(unchanged.optString(Integer.toString(channel)), now);
                }
                JSONArray lanes = value.optJSONArray("lanes");
                if (lanes != null) for (int i = 0; i < lanes.length(); i++) {
                    JSONObject lane = lanes.getJSONObject(i);
                    byte[] packed = Base64.decode(lane.optString("packed"), Base64.DEFAULT);
                    JSONObject decoded = decode(lane, packed);
                    if(generation!=revision||closed)break;
                    int channel = decoded.getInt("channel");
                    int frameCount = decoded.getJSONArray("frames").length();
                    if (frameCount > 0) {
                        String nativeId = decoded.getString("sampleTimeStamp");
                        WaveformReplay.Match match = replays[channel].identify(nativeId, decoded.getInt("samples"),
                                decoded.getDouble("originSeconds"), decoded.getDouble("intervalSeconds"), packed, now);
                        if (match.newAlias) {
                            replayAliases++;
                            lastReplay = new JSONObject().put("channel", channel).put("recordId", nativeId)
                                    .put("historyRecordId", match.recordId).put("frames", frameCount).put("running", running);
                        }
                        remember(decoded, match.recordId);
                    }
                    decoded.put("displayRevision",++displayRevision);
                    synchronized (this) {
                        if (generation != revision || closed) break;
                        latest.put(decoded.getInt("channel"), decoded);
                        JSONObject previous = packets.get(decoded.getInt("channel"));
                        int count = decoded.getJSONArray("frames").length();
                        // Panning a stopped record must not replace its wide event table with a small crop.
                        if (count > 0 && (previous == null
                                || !previous.getString("sampleTimeStamp").equals(decoded.getString("sampleTimeStamp"))
                                || count > previous.getJSONArray("frames").length())) packets.put(decoded.getInt("channel"), decoded);
                    }
                    records++; frames += decoded.getJSONArray("frames").length(); valid += decoded.getInt("validFrames");
                }
                JSONObject next = new JSONObject();
                next.put("mode", "decode"); next.put("active", wanted.length > 0);
                next.put("running", value.optBoolean("runningAfter")); next.put("records", records);
                next.put("observedFrames", frames); next.put("observedCrcValidFrames", valid);
                next.put("replayAliases", replayAliases); next.put("lastReplay", lastReplay);
                next.put("mismatchedSnapshots", mismatches); next.put("controlCommands", new JSONArray());
                next.put("channels", new JSONArray());
                next.put("packetRecords", new JSONArray());
                synchronized (this) { for (int c : wanted) if (latest.containsKey(c)) next.getJSONArray("channels").put(latest.get(c)); }
                synchronized (this) { for (int c : wanted) if (packets.containsKey(c)) next.getJSONArray("packetRecords").put(packets.get(c)); }
                if (generation == revision) { report = next; changed.run(); }
                Thread.sleep(250);
            }
        } catch (InterruptedException ignored) {
        } catch (Exception error) {
            try { report = new JSONObject().put("error", error.toString()).put("controlCommands", new JSONArray()); }
            catch (Exception ignored) { }
            if (!closed) changed.run();
        } finally { phase = ""; pending = null; }
    }
    private static JSONObject decode(JSONObject lane, byte[] bits) throws Exception {
        int channel = lane.getInt("channel"), count = lane.getInt("samples");
        double interval = lane.getDouble("intervalSeconds"), origin = lane.getDouble("originSeconds");
        lane.remove("packed");
        JSONArray frames = new JSONArray(); int valid = 0;
        lane.put("frames", frames); lane.put("validFrames", 0);
        if (count == 0) { lane.put("status", "No LA record — enable the input in Logic"); return lane; }
        if (!(interval > 0) || !Double.isFinite(interval) || !Double.isFinite(origin) || 1 / interval < 3000000) {
            lane.put("status", "Sample rate too low — use at least 3 MSa/s"); return lane;
        }
        if (lane.has("flat")) {
            int level = lane.getInt("flat");
            if ((level != 0 && level != 1) || lane.getInt("edges") != 0
                    || lane.getInt("zeros") != (level == 0 ? count : 0) || lane.getInt("ones") != (level == 1 ? count : 0))
                throw new IllegalArgumentException("Invalid constant record");
        } else {
            if (count < 0 || count > 5000000 || bits.length != (count + 7) / 8) throw new IllegalArgumentException("Invalid record length");
            List<UsbPdBus.Packet> packets = new ArrayList<>();
            DigitalBus.Input input = new DigitalBus.Input(1, channel, 0, 1 / interval, 0, origin);
            try (DigitalBus.Capture capture = new UsbPdBus().open(input, event -> packets.add((UsbPdBus.Packet) event))) {
                capture.acceptChannelBits(channel, ByteBuffer.wrap(bits), 0, count, 0);
            }
            for (UsbPdBus.Packet packet : packets) {
                UsbPdDecoder.Frame f = packet.frame;
                if (f.status == UsbPdDecoder.Status.OK) valid++;
                JSONObject row = new JSONObject(); row.put("channel", channel);
                row.put("startSeconds", input.secondsAt(f.startSample)); row.put("endSeconds", input.secondsAt(f.endSample));
                row.put("address", f.address.label); row.put("message", f.messageName());
                row.put("status", f.status.name()); row.put("header", f.header());
                StringBuilder wire = new StringBuilder(); for (byte b : f.wireBytes) wire.append(String.format(Locale.US, "%02x", b & 255));
                row.put("wireHex", wire.toString()); frames.put(row);
            }
        }
        lane.put("validFrames", valid);
        lane.put("status", frames.length() == 0 ? "No USB PD packets in this record" : frames.length() + " packets / " + valid + " CRC OK");
        return lane;
    }
}
