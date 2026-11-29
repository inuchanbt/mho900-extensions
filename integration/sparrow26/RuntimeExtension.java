package mho984.pd;

import java.util.ArrayList;
import java.util.List;

/** Session-only state and an on-device check; no Android settings or files. */
public final class RuntimeExtension {
    private final DecodeMenu menu = new DecodeMenu();
    private final boolean[] selected = new boolean[4];

    public String label() { return menu.entries().get(0).label(); }

    public void select(int slot) {
        if (!menu.select(slot, UsbPdBus.KEY, 0)) throw new IllegalStateException("PD bus unavailable");
        selected[slot - 1] = true;
    }

    public void clear(int slot) {
        menu.select(slot, null, -1);
        selected[slot - 1] = false;
    }

    public boolean isSelected(int slot) { return selected[slot - 1]; }

    public static String selfTest() {
        int[] codes = {30,9,20,21,10,11,14,15,18,19,22,23,26,27,28,29};
        int[] body = {0x41, 2, 0x97, 0x0d, 0xb5, 0x46};
        StringBuilder bits = new StringBuilder();
        for (int i = 0; i < 64; i++) bits.append(i % 2);
        for (int s : new int[]{24,24,24,17}) symbol(bits, s);
        for (int b : body) { symbol(bits, codes[b & 15]); symbol(bits, codes[b >> 4]); }
        symbol(bits, 13);
        final List<UsbPdDecoder.Frame> frames = new ArrayList<>();
        UsbPdDecoder decoder = new UsbPdDecoder(6000000, frames::add);
        long tick = 0;
        for (int i = 0; i < bits.length(); i++, tick += 20) {
            decoder.edge(tick);
            if (bits.charAt(i) == '1') decoder.edge(tick + 10);
        }
        decoder.edge(tick);
        decoder.finish();
        if (frames.size() != 1 || frames.get(0).status != UsbPdDecoder.Status.OK
                || frames.get(0).header() != 0x0241
                || !"GoodCRC".equals(frames.get(0).messageName())) {
            throw new IllegalStateException("USB PD known-vector check failed");
        }
        return "GoodCRC header=0x0241 CRC=OK frames=1 source=synthetic";
    }

    private static void symbol(StringBuilder bits, int code) {
        for (int i = 0; i < 5; i++) bits.append((code >> i) & 1);
    }
}
