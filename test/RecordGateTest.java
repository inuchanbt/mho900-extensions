import mho984.pd.RecordGate;
import static mho984.pd.RecordGate.Result.*;
public final class RecordGateTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        RecordGate g = new RecordGate("9007199254740992");
        check(g.accept("9007199254740992","9007199254740992",1000,1000,2e-7,2e-7,0,0)==DUPLICATE);
        check(g.accept("9007199254740993","9007199254740994",1000,1000,2e-7,2e-7,0,0)==MISMATCH);
        check(g.accept("9007199254740993","9007199254740993",1000,999,2e-7,2e-7,0,0)==MISMATCH);
        check(g.accept("9007199254740993","9007199254740993",1000,1000,2e-7,2e-7,0,1)==MISMATCH);
        check(g.accept("9007199254740993","9007199254740993",1000,1000,1e-6,1e-6,0,0)==UNSUPPORTED);
        check(g.accept("9007199254740993","9007199254740993",1000,1000,2e-7,2e-7,0,0)==NEW);
        check(g.accept("9007199254740993","9007199254740993",1000,1000,2e-7,2e-7,0,0)==DUPLICATE);
        check(g.accept("0","0",0,0,0,0,0,0)==EMPTY);
        check(g.accept("9007199254740994","9007199254740994",1000,1000,2e-7,2e-7,0,0)==NEW);
        System.out.println("Live record coherence, stale record rejection and 64-bit IDs passed");
    }
}
