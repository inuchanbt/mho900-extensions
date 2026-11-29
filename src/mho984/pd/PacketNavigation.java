package mho984.pd;

/** Policy and units for navigating a selected packet in the current stopped record. */
public final class PacketNavigation {
    private PacketNavigation() { }
    public static String unavailable(String selectedId, String observedId, boolean running, long ageMillis,
                                     boolean mainYT, double start, double end) {
        if (selectedId == null || selectedId.isEmpty() || selectedId.equals("0")) return "Select a packet";
        if (!mainYT) return "Jump requires the main YT view";
        if (running) return "Stop acquisition to jump";
        if (ageMillis < 0 || ageMillis > 500) return "Waiting for current waveform";
        if (!selectedId.equals(observedId)) return "Waveform replaced; select a current packet";
        if (!Double.isFinite(start) || !Double.isFinite(end) || end <= start
                || Math.abs(start) >= 9000 || Math.abs(end) >= 9000) return "Packet time is out of range";
        return "";
    }
    public static long centerFemtoseconds(double start, double end) {
        if (!Double.isFinite(start) || !Double.isFinite(end) || end <= start
                || Math.abs(start) >= 9000 || Math.abs(end) >= 9000) throw new IllegalArgumentException("Packet time is out of range");
        return Math.round((start + (end - start) / 2) * 1e15);
    }
}
