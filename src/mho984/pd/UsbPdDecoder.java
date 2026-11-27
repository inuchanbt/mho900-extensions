package mho984.pd;

import java.util.Arrays;
import java.util.zip.CRC32;

/** A single CC input and acquisition record. All positions are hardware sample indices. */
public final class UsbPdDecoder {
    public interface Listener {
        void onFrame(Frame frame);
    }

    public enum Status { OK, RESET, CRC_ERROR, LENGTH_ERROR, SYMBOL_ERROR, INCOMPLETE }

    public enum Address {
        SOP("SOP", 24, 24, 24, 17),
        SOP_PRIME("SOP'", 24, 24, 6, 6),
        SOP_DOUBLE_PRIME("SOP\"", 24, 6, 24, 6),
        DEBUG_PRIME("SOP' Debug", 24, 25, 25, 6),
        DEBUG_DOUBLE_PRIME("SOP\" Debug", 24, 25, 6, 17),
        HARD_RESET("Hard Reset", 7, 7, 7, 25),
        CABLE_RESET("Cable Reset", 7, 24, 7, 6);

        public final String label;
        private final int bits;

        Address(String label, int a, int b, int c, int d) {
            this.label = label;
            bits = a | (b << 5) | (c << 10) | (d << 15);
        }
    }

    public static final class Frame {
        public final Address address;
        public final Status status;
        public final long startSample;
        public final long endSample;
        /** All complete bytes after the ordered set, including the CRC when present. */
        public final byte[] wireBytes;

        private Frame(Address address, Status status, long start, long end, byte[] bytes) {
            this.address = address;
            this.status = status;
            this.startSample = start;
            this.endSample = end;
            this.wireBytes = bytes;
        }

        public int header() {
            return wireBytes.length >= 2 ? le16(wireBytes, 0) : -1;
        }

        /** Reads a verified, non-extended data object. The first wire object has index 0. */
        public int dataObject(int index) {
            int header = header();
            if (status != Status.OK || (header & 0x8000) != 0) {
                throw new IllegalStateException("a CRC-valid non-extended message is required");
            }
            if (index < 0 || index >= ((header >>> 12) & 7)) {
                throw new IndexOutOfBoundsException("data object index");
            }
            int at = 2 + index * 4;
            return le16(wireBytes, at) | (le16(wireBytes, at + 2) << 16);
        }

        public String messageName() {
            int header = header();
            if (header < 0) return address.label;
            int type = header & 31;
            if ((header & 0x8000) != 0) {
                if (type == 30) return "Vendor_Defined_Extended";
                return name(EXTENDED, type, "Extended");
            }
            if ((header & 0x7000) != 0) return name(DATA, type, "Data");
            return name(CONTROL, type, "Control");
        }
    }

    private static final String[] CONTROL = {null, "GoodCRC", "GotoMin", "Accept", "Reject",
        "Ping", "PS_RDY", "Get_Source_Cap", "Get_Sink_Cap", "DR_Swap", "PR_Swap",
        "VCONN_Swap", "Wait", "Soft_Reset", "Data_Reset", "Data_Reset_Complete",
        "Not_Supported", "Get_Source_Cap_Extended", "Get_Status", "FR_Swap", "Get_PPS_Status",
        "Get_Country_Codes", "Get_Sink_Cap_Extended", "Get_Source_Info", "Get_Revision"};
    private static final String[] DATA = {null, "Source_Capabilities", "Request", "BIST",
        "Sink_Capabilities", "Battery_Status", "Alert", "Get_Country_Info", "Enter_USB",
        "EPR_Request", "EPR_Mode", "Source_Info", "Revision", null, null, "Vendor_Defined"};
    private static final String[] EXTENDED = {null, "Source_Capabilities_Extended", "Status",
        "Get_Battery_Cap", "Get_Battery_Status", "Battery_Capabilities", "Get_Manufacturer_Info",
        "Manufacturer_Info", "Security_Request", "Security_Response", "Firmware_Update_Request",
        "Firmware_Update_Response", "PPS_Status", "Country_Info", "Country_Codes",
        "Sink_Capabilities_Extended", "Extended_Control", "EPR_Source_Capabilities",
        "EPR_Sink_Capabilities"};
    // Table 5.2, indexed by the received 5-bit symbol. K-codes are handled separately.
    private static final int[] NIBBLES = {-1,-1,-1,-1,-1,-1,-1,-1, -1,1,4,5,-1,-1,6,7,
        -1,-1,8,9,2,3,10,11, -1,-1,12,13,14,15,0,-1};
    private static final Address[] ADDRESSES = Address.values();
    private static final int MAX_EXTENDED_DATA = 260;
    private final byte[] bytes = new byte[2 + 2 + MAX_EXTENDED_DATA + 4];
    private final long[] bitStarts = new long[20];
    private final double samplesPerBit;
    private final Listener listener;
    private long previousEdge = -1;
    private long halfStart = -1;
    private long history;
    private int historyBits;
    private int oldestBit;
    private Address address;
    private long frameStart;
    private int symbol;
    private int symbolBits;
    private int lowNibble = -1;
    private int byteCount;

    public UsbPdDecoder(double sampleRateHz, Listener listener) {
        if (!(sampleRateHz >= 3000000) || Double.isInfinite(sampleRateHz)) {
            throw new IllegalArgumentException("At least 3 MSa/s required");
        }
        if (listener == null) throw new NullPointerException("listener");
        this.samplesPerBit = sampleRateHz / 300000.0;
        this.listener = listener;
    }

    /** Supply every transition on the selected digital channel, in acquisition order. */
    public void edge(long sample) {
        if (sample < 0 || sample <= previousEdge) throw new IllegalArgumentException("edge order");
        long start = previousEdge;
        previousEdge = sample;
        if (start < 0) return;
        double width = (sample - start) / samplesPerBit;
        if (width >= 0.22 && width < 0.75) {
            if (halfStart < 0) {
                halfStart = start;
            } else {
                bit(1, halfStart, sample);
                halfStart = -1;
            }
        } else if (width >= 0.75 && width <= 1.4) {
            if (halfStart >= 0) endSequence(Status.INCOMPLETE, start);
            bit(0, start, sample);
        } else {
            endSequence(Status.INCOMPLETE, start);
        }
    }

    /** End this capture or a discontinuous segment. Never join edges across captures. */
    public void finish() {
        endSequence(Status.INCOMPLETE, previousEdge);
        previousEdge = -1;
    }

    private void bit(int bit, long start, long end) {
        if (address == null) {
            // The oldest 16 bits must be the alternating tail of the preamble.
            // The following 20 must be an exact ordered set (LSB first on the wire).
            history = (history >>> 1) | ((long) bit << 35);
            if (historyBits < 36) historyBits++;
            bitStarts[oldestBit] = start;
            oldestBit = (oldestBit + 1) % bitStarts.length;
            if (historyBits < 36 || (history & 0xffff) != 0xaaaa) return;
            for (Address candidate : ADDRESSES) {
                if (candidate.bits != (int) (history >>> 16)) continue;
                address = candidate;
                frameStart = bitStarts[oldestBit];
                if (candidate == Address.HARD_RESET || candidate == Address.CABLE_RESET) {
                    endSequence(Status.RESET, end);
                }
                break;
            }
            return;
        }
        symbol |= bit << symbolBits++;
        if (symbolBits < 5) return;
        int value = symbol;
        symbol = 0;
        symbolBits = 0;
        if (value == 13) {
            endSequence(checkFrame(), end);
        } else if (NIBBLES[value] < 0) {
            endSequence(Status.SYMBOL_ERROR, end);
        } else if (lowNibble < 0) {
            lowNibble = NIBBLES[value];
        } else if (byteCount == bytes.length) {
            endSequence(Status.LENGTH_ERROR, end);
        } else {
            bytes[byteCount++] = (byte) ((NIBBLES[value] << 4) | lowNibble);
            lowNibble = -1;
        }
    }

    private Status checkFrame() {
        if (lowNibble >= 0 || byteCount < 6) return Status.LENGTH_ERROR;
        int header = le16(bytes, 0);
        int payloadLength = 4 * ((header >>> 12) & 7);
        if ((header & 0x8000) != 0) {
            if (byteCount < 8) return Status.LENGTH_ERROR;
            int ext = le16(bytes, 2);
            int dataSize = ext & 0x1ff;
            if (dataSize > MAX_EXTENDED_DATA) return Status.LENGTH_ERROR;
            if ((ext & 0x8000) == 0) {
                payloadLength = 2 + dataSize;
            } else {
                int chunk = (ext >>> 11) & 15;
                boolean request = (ext & 0x400) != 0;
                int remaining = dataSize - chunk * 26;
                if (chunk > 9 || (request && dataSize != 0)
                        || (!request && (remaining < 0 || (chunk > 0 && remaining == 0)))) {
                    return Status.LENGTH_ERROR;
                }
                int chunkData = request ? 0 : Math.min(26, remaining);
                int padded = ((2 + chunkData + 3) / 4) * 4;
                if (payloadLength != padded) return Status.LENGTH_ERROR;
            }
        }
        if (byteCount != 2 + payloadLength + 4) return Status.LENGTH_ERROR;
        int crcAt = byteCount - 4;
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, crcAt);
        long received = le16(bytes, crcAt) | ((long) le16(bytes, crcAt + 2) << 16);
        return crc.getValue() == received ? Status.OK : Status.CRC_ERROR;
    }

    private void endSequence(Status status, long end) {
        Frame frame = address == null ? null : new Frame(address, status, frameStart, end,
                Arrays.copyOf(bytes, byteCount));
        address = null;
        halfStart = -1;
        history = 0;
        historyBits = 0;
        oldestBit = 0;
        symbol = 0;
        symbolBits = 0;
        lowNibble = -1;
        byteCount = 0;
        if (frame != null) listener.onFrame(frame);
    }

    private static int le16(byte[] b, int i) {
        return (b[i] & 255) | ((b[i + 1] & 255) << 8);
    }

    private static String name(String[] names, int type, String group) {
        if (type < names.length && names[type] != null) return names[type];
        return group + " 0x" + Integer.toHexString(type);
    }
}
