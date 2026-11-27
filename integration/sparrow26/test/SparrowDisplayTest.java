import com.rigol.scope.adapters.TableAdapter;
import com.rigol.scope.views.DecodeInfoView;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import mho984.pd.DecodeMenu;
import mho984.pd.DigitalBus;
import mho984.pd.UsbPdBus;
import mho984.pd.sparrow.SparrowDisplay;

public class SparrowDisplayTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void checkRecording(DecodeMenu menu, List<DigitalBus.Event> events) {
        for (int slot = 1; slot <= 2; slot++) {
            DigitalBus.Input input = menu.currentInput(slot);
            List<UsbPdBus.Packet> packets = new ArrayList<>();
            long end = 1;
            for (DigitalBus.Event event : events) {
                if (event.input == input) {
                    packets.add((UsbPdBus.Packet) event);
                    end = Math.max(end, event.endSample);
                }
            }
            DecodeInfoView wave = new DecodeInfoView();
            TableAdapter table = new TableAdapter();
            check(SparrowDisplay.show(wave, table, menu, input, packets, 0, Math.toIntExact(end)));
            check(wave.data.length == packets.size() && table.data.size() == packets.size() + 1);
            for (int i = 0; i < packets.size(); i++) {
                UsbPdBus.Packet packet = packets.get(i);
                check(wave.data[i][3].equals(packet.label));
                List<String> row = table.data.get(i + 1);
                check(row.get(2).equals("D" + input.channel) && row.get(4).equals(packet.frame.messageName()));
                check(Math.abs(Double.parseDouble(row.get(1)) - input.secondsAt(packet.startSample) * 1e6) < 0.00051);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        short[] samples = DecoderTest.goodCrcD15Samples();
        byte[] lane = new byte[(samples.length + 7) / 8];
        for (int i = 0; i < samples.length; i++) {
            if (samples[i] < 0) lane[i / 8] |= (byte) (0x80 >>> (i % 8));
        }
        List<UsbPdBus.Packet> packets = new ArrayList<>();
        DecodeMenu menu = new DecodeMenu();
        menu.select(1, UsbPdBus.KEY, 15);
        long base = 9000000000L;
        try (DigitalBus.Capture capture = menu.begin(1, 8, 6000000, base + 2000, 0,
                e -> packets.add((UsbPdBus.Packet)e))) {
            capture.acceptChannelBits(15, ByteBuffer.wrap(lane), 0, samples.length, base);
        }
        check(packets.size() == 1);
        UsbPdBus.Packet packet = packets.get(0);
        DecodeInfoView wave = new DecodeInfoView();
        TableAdapter table = new TableAdapter();
        long duration = packet.endSample - packet.startSample;
        int span = Math.toIntExact(2 * duration);
        check(SparrowDisplay.show(wave, table, menu, packet.input, packets, packet.startSample - duration, span));
        check(wave.data.length == 1 && wave.data[0].length == 4);
        check(Arrays.equals(wave.data[0], new String[]{"500", "500", "4282632672", "SOP GoodCRC"}));
        check(table.refreshes == 1 && table.data.size() == 2);
        check(table.data.get(1).equals(Arrays.asList("1", "-118.833", "D15", "SOP", "GoodCRC", "1", "OK")));
        SparrowDisplay.show(wave, table, menu, packet.input, packets, packet.startSample + 1, 8);
        check(wave.data[0][0].equals("0") && wave.data[0][1].equals("1000"));
        SparrowDisplay.show(wave, table, menu, packet.input, packets, packet.endSample, 8);
        check(wave.data.length == 0 && table.data.size() == 2);
        menu.begin(1, 9, 6000000, 0, 0, e -> {}).close();
        DigitalBus.Input other = menu.currentInput(1);
        check(!SparrowDisplay.show(wave, table, menu, packet.input, Collections.emptyList(), 0, 10));
        check(table.refreshes == 3);
        try {
            SparrowDisplay.show(wave, table, menu, other, packets, 0, 10);
            throw new AssertionError("stale record");
        } catch (IllegalArgumentException expected) {
            check(table.refreshes == 3);
        }
        check(SparrowDisplay.show(wave, table, menu, other, Collections.emptyList(), 0, 10));
        check(table.refreshes == 4 && table.data.size() == 1 && wave.data.length == 0);
        if (args.length > 0) RecordedTraceTest.replayRecordings(args, SparrowDisplayTest::checkRecording);
        System.out.println("Sparrow .26 display contract passed (host widget doubles)");
    }
}
