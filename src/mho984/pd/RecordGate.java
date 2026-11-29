package mho984.pd;

/** Rejects torn pairs, repeated records and unsuitable clocks before live decoding. */
public final class RecordGate {
    public enum Result { NEW, EMPTY, MISMATCH, UNSUPPORTED, DUPLICATE }
    private String previous;
    public RecordGate(String baseline) { previous = baseline; }
    public Result accept(String a, String b, int na, int nb, double da, double db, double ta, double tb) {
        if (a == null || b == null || na == 0 || nb == 0 || "0".equals(a) || "0".equals(b)) return Result.EMPTY;
        if (!a.equals(b) || na != nb || da != db || ta != tb) return Result.MISMATCH;
        if (na < 0 || na > 5000000 || !(da > 0) || 1.0 / da < 3000000
                || Double.isInfinite(da) || Double.isNaN(ta) || Double.isInfinite(ta)) return Result.UNSUPPORTED;
        if (a.equals(previous)) return Result.DUPLICATE;
        previous = a;
        return Result.NEW;
    }
}
