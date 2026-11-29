import mho984.pd.PacketNavigation;
public final class PacketNavigationTest {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        String id = "9007199254740993";
        check(PacketNavigation.unavailable(id,id,false,500,true,.0002,.0006).isEmpty());
        check(!PacketNavigation.unavailable(id,"9007199254740992",false,0,true,.0002,.0006).isEmpty());
        check(!PacketNavigation.unavailable(id,id,true,0,true,.0002,.0006).isEmpty());
        check(!PacketNavigation.unavailable(id,id,false,501,true,.0002,.0006).isEmpty());
        check(!PacketNavigation.unavailable(id,id,false,0,false,.0002,.0006).isEmpty());
        check(!PacketNavigation.unavailable(null,id,false,0,true,.0002,.0006).isEmpty());
        check(!PacketNavigation.unavailable(id,id,false,0,true,Double.NaN,.0006).isEmpty());
        check(PacketNavigation.centerFemtoseconds(.0002,.0006)==400000000000L);
        check(PacketNavigation.centerFemtoseconds(-.0006,-.0002)==-400000000000L);
        try { PacketNavigation.centerFemtoseconds(10000,10001); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { }
        System.out.println("Packet navigation identity, STOP/freshness guards and time conversion passed");
    }
}
