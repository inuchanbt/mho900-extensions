import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import mho984.pd.LogicInput;
import mho984.pd.UsbPdDecoder;
import mho984.pd.UsbPdDecoder.Address;
import mho984.pd.UsbPdDecoder.Frame;
import mho984.pd.UsbPdDecoder.Status;

public final class DecoderTest {
    private static final int[] CODE = {30,9,20,21,10,11,14,15,18,19,22,23,26,27,28,29};
    private static final int[] SOP = {24,24,24,17};
    private static final byte[] GOOD_CRC = {0x41,2,(byte)0x97,0x0d,(byte)0xb5,0x46};

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static void symbol(StringBuilder bits, int value) {
        for (int j = 0; j < 5; j++) bits.append((value >> j) & 1);
    }

    private static StringBuilder packet(int[] ordered, byte[] body) {
        StringBuilder bits = new StringBuilder();
        for (int j = 0; j < 64; j++) bits.append(j % 2);
        for (int s : ordered) symbol(bits, s);
        if (body != null) {
            for (byte b : body) {
                symbol(bits, CODE[b & 15]);
                symbol(bits, CODE[(b & 255) >> 4]);
            }
            symbol(bits, 13);
        }
        return bits;
    }

    private static Frame fromBits(CharSequence bits) {
        List<Frame> frames = new ArrayList<>();
        UsbPdDecoder decoder = new UsbPdDecoder(6000000, frames::add);
        long t = 0;
        for (int i = 0; i < bits.length(); i++) {
            decoder.edge(t);
            if (bits.charAt(i) == '1') decoder.edge(t + 10);
            t += 20;
        }
        decoder.edge(t);
        decoder.finish();
        check(frames.size() == 1, "expected one frame, got " + frames.size());
        return frames.get(0);
    }

    private static byte[] withCrc(int header, byte[] data) {
        byte[] wire = new byte[data.length + 6];
        wire[0] = (byte) header;
        wire[1] = (byte) (header >>> 8);
        System.arraycopy(data, 0, wire, 2, data.length);
        CRC32 crc = new CRC32();
        crc.update(wire, 0, data.length + 2);
        for (int i = 0; i < 4; i++) wire[data.length + 2 + i] = (byte) (crc.getValue() >>> (8*i));
        return wire;
    }

    static short[] goodCrcD15Samples() {
        StringBuilder bits = packet(SOP, GOOD_CRC);
        // Inverted CC on D15; unrelated activity on the other inputs.
        short[] words = new short[12 + 20 * bits.length()];
        int level = 0x8000;
        for (int i = 0; i < words.length; i++) {
            int tick = i - 7;
            if (tick >= 0 && (tick % 20 == 0 || (tick % 20 == 10
                    && bits.charAt(tick / 20) == '1'))) level ^= 0x8000;
            words[i] = (short) (level | (i & 0x7fff));
        }
        return words;
    }

    private static void captureBlocks() {
        short[] words = goodCrcD15Samples();
        List<Frame> frames = new ArrayList<>();
        LogicInput input = new LogicInput(15, 6000000, frames::add);
        for (int offset = 0; offset < words.length; offset += 59) {
            input.accept(words, offset, Math.min(59, words.length - offset), 8000000000L + offset);
        }
        input.finish();
        check(frames.size() == 1 && frames.get(0).status == Status.OK, "block boundaries and D15");
        check(frames.get(0).startSample == 8000001287L, "absolute SOP sample");
        frames.clear();
        input.accept(words, 0, 2000, 0);
        input.accept(words, 2000, words.length - 2000, 2050);
        check(frames.size() == 1 && frames.get(0).status == Status.INCOMPLETE, "gap in capture");
        input.finish();
        input.accept(words, 0, words.length, 0);
        input.finish();
        check(frames.size() == 2 && frames.get(1).status == Status.OK, "new acquisition");
    }

    public static void main(String[] args) {
        StringBuilder bits = packet(SOP, GOOD_CRC);
        Frame sample = fromBits(bits);
        check(sample.status == Status.OK && sample.header() == 0x0241
                && sample.messageName().equals("GoodCRC") && Arrays.equals(sample.wireBytes, GOOD_CRC),
                "USB PD specification figure 5.3");
        check(sample.startSample == 64*20 && sample.endSample == bits.length()*20, "frame bounds");
        captureBlocks();
        int[][] ordered = {SOP, {24,24,6,6}, {24,6,24,6}, {24,25,25,6}, {24,25,6,17},
                {7,7,7,25}, {7,24,7,6}};
        Address[] expected = Address.values();
        for (int i = 0; i < ordered.length; i++) {
            Frame frame = fromBits(packet(ordered[i], i < 5 ? GOOD_CRC : null));
            check(frame.address == expected[i] && frame.status == (i < 5 ? Status.OK : Status.RESET),
                    "ordered set " + i);
        }
        byte[] corrupt = GOOD_CRC.clone();
        corrupt[5] ^= 1;
        check(fromBits(packet(SOP, corrupt)).status == Status.CRC_ERROR, "bad CRC");
        check(fromBits(packet(SOP, withCrc(0x1001, new byte[0]))).status == Status.LENGTH_ERROR,
                "inconsistent NDO");
        check(fromBits(bits.subSequence(0, bits.length()-2)).status == Status.INCOMPLETE, "cut EOP");
        StringBuilder illegal = packet(SOP, null);
        symbol(illegal, 0);
        check(fromBits(illegal).status == Status.SYMBOL_ERROR, "invalid 5-bit symbol");
        byte[] extended = new byte[262];
        extended[0] = 4;
        extended[1] = 1;
        Frame longFrame = fromBits(packet(SOP, withCrc(0x8011, extended)));
        check(longFrame.status == Status.OK && "EPR_Source_Capabilities".equals(longFrame.messageName()),
                "260-byte unchunked extended payload");
        check(fromBits(packet(SOP, withCrc(0x9011, new byte[]{28,(byte)0x88,1,2}))).status
                == Status.OK, "last chunk");
        check(fromBits(packet(SOP, withCrc(0x9011, new byte[]{0,(byte)0x8c,0,0}))).status
                == Status.OK, "request chunk");
        check(fromBits(packet(SOP, withCrc(0x9011, new byte[]{28,(byte)0x80,1,2}))).status
                == Status.LENGTH_ERROR, "chunk length");
        System.out.println("Decoder checks passed");
    }
}
