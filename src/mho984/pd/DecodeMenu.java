package mho984.pd;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Register, select and feed captures on a serialized acquisition queue.
 * The rendering thread may call isCurrent when consuming queued events. */
public final class DecodeMenu {
    private final Map<String, DigitalBus> types = new LinkedHashMap<>();
    private final DigitalBus[] selected = new DigitalBus[4];
    private final int[] channels = new int[4];
    private final DigitalBus.Capture[] active = new DigitalBus.Capture[4];
    private final AtomicReferenceArray<DigitalBus.Input> records = new AtomicReferenceArray<>(4);

    public DecodeMenu() { register(new UsbPdBus()); }

    public void register(DigitalBus type) {
        String key = type.key();
        if (key == null || key.isEmpty() || type.label() == null || type.label().isEmpty())
            throw new IllegalArgumentException("bus key and menu label are required");
        if (types.containsKey(key)) throw new IllegalArgumentException("duplicate bus key: " + key);
        types.put(key, type);
    }

    /** Append these choices to the host menu. Native numeric enum values stay host-owned. */
    public List<DigitalBus> entries() {
        return Collections.unmodifiableList(new ArrayList<>(types.values()));
    }

    /** Unknown keys (including null for a stock entry) release the slot and return false. */
    public boolean select(int slot, String key, int channel) {
        int i = index(slot);
        DigitalBus type = types.get(key);
        if (type != null && (channel < 0 || channel > 15))
            throw new IllegalArgumentException("D0-D15 required");
        if (selected[i] == type && channels[i] == channel) return type != null;
        discard(i);
        selected[i] = type;
        channels[i] = channel;
        return type != null;
    }

    /** Call once per acquisition, even when sample indices restart at zero. */
    public DigitalBus.Capture begin(int slot, long recordId, double sampleRateHz, long anchorSample,
            double anchorSeconds, DigitalBus.Sink sink) {
        int i = index(slot);
        if (selected[i] == null) throw new IllegalStateException("no extension selected");
        discard(i);
        DigitalBus.Input info = new DigitalBus.Input(slot, channels[i], recordId, sampleRateHz,
                anchorSample, anchorSeconds);
        DigitalBus.Capture replacement = selected[i].open(info, sink);
        records.set(i, info);
        active[i] = replacement;
        return replacement;
    }

    /** Reject queued rows/annotations belonging to a previous acquisition or selection. */
    public boolean isCurrent(DigitalBus.Event event) {
        return currentInput(event.input.slot) == event.input;
    }

    /** Snapshot identity for a slot, including acquisitions that have emitted no events. */
    public DigitalBus.Input currentInput(int slot) { return records.get(index(slot)); }

    private void discard(int i) {
        records.set(i, null);
        if (active[i] != null) active[i].cancel();
        active[i] = null;
    }

    private static int index(int slot) {
        if (slot < 1 || slot > 4) throw new IllegalArgumentException("Decode1-Decode4 required");
        return slot - 1;
    }
}
