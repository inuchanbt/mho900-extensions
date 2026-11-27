import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import mho984.pd.LogicInput;
import mho984.pd.DecodeMenu;
import mho984.pd.DigitalBus;
import mho984.pd.UsbPdBus;
import mho984.pd.UsbPdDecoder.Frame;
import mho984.pd.UsbPdDecoder.Status;

/** Regression fixtures from sigrok-dumps/usb_power_delivery/zy12pds_sink_module.
 * Both recordings use 8-bit samples, with CC1 on bit 2 and CC2 on bit 3.
 */
public final class RecordedTraceTest {
    private static void replay(Path fixture, boolean useJni, double rate, int expectedFrameCount,
            BiConsumer<DecodeMenu, List<DigitalBus.Event>> afterDecode,
            Integer... expectedMillivolts) throws Exception {
        List<Frame> frames = new ArrayList<>();
        List<DigitalBus.Event> events = new ArrayList<>();
        DecodeMenu menu = new DecodeMenu();
        DigitalBus.Capture[] inputs = new DigitalBus.Capture[2];
        for (int lane = 0; lane < 2; lane++) {
            menu.select(lane + 1, UsbPdBus.KEY, lane + 2);
            inputs[lane] = menu.begin(lane + 1, 1, rate, 0, 0, events::add);
        }
        LogicInput cc1 = new LogicInput(2, rate, frames::add);
        LogicInput cc2 = new LogicInput(3, rate, frames::add);
        long sample = 0;
        try (ZipFile zip = new ZipFile(fixture.toFile())) {
            byte[] raw = new byte[8192];
            short[] words = new short[raw.length];
            for (int block = 1; ; block++) {
                ZipEntry entry = zip.getEntry("logic-1-" + block);
                if (entry == null) break;
                try (InputStream in = zip.getInputStream(entry)) {
                    int n;
                    while ((n = in.read(raw)) != -1) {
                        for (int i = 0; i < n; i++) words[i] = (short) (raw[i] & 255);
                        cc1.accept(words, 0, n, sample);
                        cc2.accept(words, 0, n, sample);
                        for (int lane = 0; lane < 2; lane++) {
                            byte[] bits = new byte[(n+7)/8];
                            int channel = lane + 2;
                            for (int i = 0; i < n; i++) {
                                if ((words[i] & (1 << channel)) != 0)
                                    bits[i/8] |= (byte)(0x80 >>> (i%8));
                            }
                            if (useJni) NativeInput.submit(inputs[lane], channel, bits, 0, n, sample);
                            else inputs[lane].acceptChannelBits(channel, ByteBuffer.wrap(bits), 0, n, sample);
                        }
                        sample += n;
                    }
                }
            }
        }
        cc1.finish();
        cc2.finish();
        for (DigitalBus.Capture input : inputs) input.close();
        if (events.size() != frames.size()) throw new AssertionError("event count");
        for (int i = 0; i < events.size(); i++) {
            DigitalBus.Event event = events.get(i);
            Frame frame = frames.get(i);
            Frame packed = ((UsbPdBus.Packet)event).frame;
            if (!menu.isCurrent(event) || event.input.channel != event.input.slot + 1
                    || event.startSample != frame.startSample || event.endSample != frame.endSample
                    || packed.address != frame.address || packed.status != frame.status
                    || !Arrays.equals(packed.wireBytes, frame.wireBytes))
                throw new AssertionError("packed channel/reference mismatch at event " + i);
        }
        Map<String,Integer> counts = new TreeMap<>();
        List<Integer> voltages = new ArrayList<>();
        int[] millivolts = new int[7];
        for (Frame frame : frames) {
            String key = frame.status == Status.OK ? frame.messageName() : frame.status.name();
            counts.put(key, counts.containsKey(key) ? counts.get(key)+1 : 1);
            if (frame.status != Status.OK) throw new AssertionError(key + " at " + frame.startSample);
            if (key.equals("Source_Capabilities")) {
                Arrays.fill(millivolts, 0);
                for (int j = 0; j < ((frame.header() >> 12) & 7); j++) {
                    int pdo = frame.dataObject(j);
                    if ((pdo >>> 30) == 0) millivolts[j] = ((pdo >> 10) & 1023) * 50;
                }
            } else if (key.equals("Request")) {
                int pos = frame.dataObject(0) >>> 28;
                if (pos > 0 && pos <= 7) voltages.add(millivolts[pos-1]);
            }
        }
        System.out.println(fixture.getFileName() + "  frames=" + frames.size() + "  " + counts
                + "  requested mV=" + voltages);
        if (frames.size() != expectedFrameCount || !counts.containsKey("Accept")
                || !counts.containsKey("PS_RDY") || !voltages.equals(Arrays.asList(expectedMillivolts)))
            throw new AssertionError("unexpected packet count or request sequence");
        afterDecode.accept(menu, events);
    }

    public static void main(String[] args) throws Exception {
        replayRecordings(args, (menu, events) -> {});
    }

    static void replayRecordings(String[] args, BiConsumer<DecodeMenu, List<DigitalBus.Event>> afterDecode)
            throws Exception {
        Path dir = Paths.get(args[0]);
        boolean useJni = args.length > 1;
        if (useJni) System.load(args[1]);
        replay(dir.resolve("zy12pds_sink_module-65w_noname_supply.sr"), useJni, 4000000, 10, afterDecode, 9000);
        replay(dir.resolve("zy12pds_sink_module-anker_powerbank.sr"), useJni, 6000000, 52,
                afterDecode, 5000, 5000, 9000, 12000, 15000, 20000, 5000);
    }
}
