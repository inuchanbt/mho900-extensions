package mho984.pd;

/** Trigger-relative seconds to the scope's ten-division main time axis. */
public final class WaveformTimeline {
    public final double leftSeconds, rightSeconds, width;
    public WaveformTimeline(double secondsPerDivision, double offsetSeconds, double width) {
        if (!(secondsPerDivision > 0) || !Double.isFinite(secondsPerDivision)
                || !Double.isFinite(offsetSeconds) || !(width > 0) || !Double.isFinite(width))
            throw new IllegalArgumentException("Invalid time axis");
        this.leftSeconds = offsetSeconds - 5 * secondsPerDivision;
        this.rightSeconds = offsetSeconds + 5 * secondsPerDivision;
        this.width = width;
    }
    public double x(double seconds) { return (seconds - leftSeconds) / (rightSeconds - leftSeconds) * width; }
    public double[] clip(double start, double end) {
        if (!Double.isFinite(start) || !Double.isFinite(end) || end <= start || end <= leftSeconds || start >= rightSeconds) return null;
        return new double[]{x(Math.max(start, leftSeconds)), x(Math.min(end, rightSeconds))};
    }
    public static boolean current(String decoded, String observed, boolean running, long ageMillis) {
        return decoded != null && !decoded.equals("0") && decoded.equals(observed)
                && ageMillis >= 0 && (!running || ageMillis <= 500);
    }
}
