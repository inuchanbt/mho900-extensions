import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import mho984.pd.DecodeMenu;
import mho984.pd.DigitalBus;
import mho984.pd.UsbPdBus;
import mho984.pd.UsbPdDecoder;

public final class DecodeMenuTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable operation) {
        try { operation.run(); }
        catch (RuntimeException ex) {
            if (type.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    public static void main(String[] args) {
        DecodeMenu menu = new DecodeMenu();
        check(menu.entries().size() == 1 && menu.entries().get(0).label().equals("USB PD"), "menu");
        rejects(IllegalArgumentException.class, () -> menu.register(new UsbPdBus()));
        check(menu.select(4, UsbPdBus.KEY, 15), "select USB PD");
        short[] words = DecoderTest.goodCrcD15Samples();
        // Place the known frame 5 bits into the first byte and the buffer 3 bytes into a slab.
        ByteBuffer slab = ByteBuffer.allocateDirect(4 + (words.length + 12) / 8);
        for (int i = 0; i < words.length; i++) {
            int bit = i + 5;
            if (words[i] < 0) {
                int at = 3 + bit/8;
                slab.put(at, (byte)(slab.get(at) | (0x80 >>> (bit%8))));
            }
        }
        long base = 9000000000L;
        List<DigitalBus.Event> events = new ArrayList<>();
        DigitalBus.Capture first = menu.begin(4, 51, 6000000, base + 2000, 0, events::add);
        rejects(IllegalArgumentException.class, () -> first.acceptChannelBits(14, slab, 0, 1, base));
        for (int i = 0; i < words.length; i += 97) {
            int bit = 5 + i;
            int samples = Math.min(97, words.length-i);
            ByteBuffer range = slab.asReadOnlyBuffer();
            int position = 3 + bit/8;
            range.position(position);
            range.limit(position + (bit%8 + samples + 7)/8);
            first.acceptChannelBits(15, range, bit%8, samples, base+i);
            check(range.position() == position, "buffer cursor moved");
        }
        first.close();
        first.close();
        check(events.size() == 1 && menu.isCurrent(events.get(0)), "commit once");
        UsbPdBus.Packet packet = (UsbPdBus.Packet) events.get(0);
        check(packet.input.slot == 4 && packet.input.recordId == 51 && packet.input.channel == 15,
                "event routing");
        check(packet.startSample == base+1287 && packet.label.equals("SOP GoodCRC")
                && packet.status.equals("OK") && packet.frame.header() == 0x241, "annotation and row");
        check(Math.abs(packet.input.secondsAt(packet.startSample) - (-713.0 / 6000000)) < 1e-14,
                "trigger-relative time");
        rejects(IllegalStateException.class, () -> first.acceptChannelBits(15, slab, 0, 1, base));
        DigitalBus.Capture cut = menu.begin(4, 52, 6000000, 0, 0, events::add);
        slab.position(3);
        cut.acceptChannelBits(15, slab, 5, 2000, 0);
        rejects(IllegalArgumentException.class, () -> cut.acceptChannelBits(15, slab, 5, 10, 1999));
        cut.close();
        check(!menu.isCurrent(packet) && events.size() == 2
                && events.get(1).status.equals("INCOMPLETE"), "partial and old result");
        DigitalBus.Capture changed = menu.begin(4, 53, 6000000, 0, 0, events::add);
        changed.acceptChannelBits(15, slab, 5, 2000, 0);
        menu.select(4, UsbPdBus.KEY, 0);
        changed.close();
        check(events.size() == 2, "no stale partial on channel change");
        DigitalBus.Capture other = menu.begin(4, 54, 6000000, 0, 0, events::add);
        check(!menu.select(4, null, -1), "release to stock decoder");
        rejects(IllegalStateException.class, () -> other.acceptChannelBits(0, slab, 0, 1, 0));
        rejects(IllegalStateException.class, () -> menu.begin(4, 55, 6000000, 0, 0, events::add));
        if (args.length != 0) {
            System.load(args[0]);
            menu.select(1, UsbPdBus.KEY, 15);
            DigitalBus.Capture nativeRecord = menu.begin(1, 56, 6000000, 0, 0, events::add);
            byte[] bytes = new byte[slab.remaining()];
            slab.get(bytes);
            rejects(IllegalArgumentException.class, () ->
                    NativeInput.submit(nativeRecord, 15, new byte[1], 5, 4, 0));
            NativeInput.submit(nativeRecord, 15, bytes, 5, words.length, 0);
            nativeRecord.close();
            UsbPdBus.Packet fromNative = (UsbPdBus.Packet)events.get(2);
            check(fromNative.frame.status == UsbPdDecoder.Status.OK &&
                    Arrays.equals(packet.frame.wireBytes, fromNative.frame.wireBytes), "JNI bridge");
        }
        System.out.println("Decode menu, source selection, bit ranges and event timing passed"
                + (args.length == 0 ? "" : " (JNI included)"));
    }
}
