import mho984.pd.WaveformTimeline;
public final class WaveformTimelineTest {
    static void check(boolean v) { if (!v) throw new AssertionError(); }
    static void near(double a,double b) { check(Math.abs(a-b)<1e-8); }
    public static void main(String[] args) {
        WaveformTimeline wide=new WaveformTimeline(.02,.05,1000);
        near(wide.x(0),250); near(wide.x(.05),500); near(wide.x(.15),1000);
        near(wide.x(.0008558),254.279);
        WaveformTimeline zoom=new WaveformTimeline(.001,.005,1000);
        near(zoom.x(.0008558),85.58);
        double[] clip=zoom.clip(-.001,.002);near(clip[0],0);near(clip[1],200);
        check(zoom.clip(.010,.011)==null);check(zoom.clip(-.002,0)==null);
        check(zoom.clip(Double.NaN,.002)==null);check(zoom.clip(.002,.001)==null);
        check(WaveformTimeline.current("9007199254740993","9007199254740993",true,500));
        check(!WaveformTimeline.current("9007199254740993","9007199254740992",false,0));
        check(!WaveformTimeline.current("1","1",true,501));check(WaveformTimeline.current("1","1",false,9000));
        check(!WaveformTimeline.current("0","0",false,0));
        System.out.println("Waveform projection, clipping and acquisition identity checks passed");
    }
}
