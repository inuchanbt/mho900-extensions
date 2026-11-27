package mho984.pd.sparrow;

import com.rigol.scope.adapters.TableAdapter;
import com.rigol.scope.views.DecodeInfoView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import mho984.pd.DecodeMenu;
import mho984.pd.DigitalBus;
import mho984.pd.UsbPdBus;
import mho984.pd.UsbPdDecoder;

/** ARM release .26 Sparrow widgets. Call on the UI thread with a stable snapshot of one slot. */
public final class SparrowDisplay {
    private SparrowDisplay() {}

    /** Returns false if the queued display update was superseded. Viewport end is exclusive. */
    public static boolean show(DecodeInfoView wave, TableAdapter table, DecodeMenu menu, DigitalBus.Input record,
            List<UsbPdBus.Packet> packets, long leftSample, int visibleSamples) {
        if (record == null || visibleSamples <= 0 || leftSample > Long.MAX_VALUE - visibleSamples)
            throw new IllegalArgumentException("invalid waveform viewport or record");
        if (menu.currentInput(record.slot) != record) return false;
        long rightSample = leftSample + visibleSamples;
        ArrayList<String[]> labels = new ArrayList<>();
        ArrayList<ArrayList<String>> rows = new ArrayList<>();
        rows.add(row("#", "Time (us)", "CC", "Address", "Message", "ID", "Status"));
        for (UsbPdBus.Packet packet : packets) {
            if (packet.input != record) throw new IllegalArgumentException("mixed acquisition or slot");
            UsbPdDecoder.Frame frame = packet.frame;
            String id = frame.header() < 0 ? "" : Integer.toString((frame.header() >>> 9) & 7);
            rows.add(row(Integer.toString(rows.size()),
                    String.format(Locale.ROOT, "%.3f", record.secondsAt(packet.startSample) * 1e6),
                    "D" + record.channel, frame.address.label, frame.messageName(), id, packet.status));

            long start = Math.max(leftSample, packet.startSample);
            long end = Math.min(rightSample, packet.endSample);
            if (end <= start) continue;
            // DecodeInfoView scales integer x and width by getWidth()/1000f.
            int x = (int) ((start - leftSample) * 1000 / visibleSamples);
            int right = (int) (((end - leftSample) * 1000 + visibleSamples - 1) / visibleSamples);
            int color;
            String label = packet.label;
            switch (frame.status) {
                case OK: color = 0xff43c9e0; break;
                case RESET: color = 0xffffc454; break;
                default:
                    color = 0xffff8072;
                    label += " " + packet.status;
            }
            // The view parses the color as unsigned decimal and the endpoints as signed integers.
            labels.add(new String[]{Integer.toString(x), Integer.toString(right - x),
                    Long.toString(color & 0xffffffffL), label});
        }
        if (menu.currentInput(record.slot) != record) return false;
        wave.setData(labels.toArray(new String[labels.size()][])); // Also invalidates the view.
        table.setData(rows);
        table.notifyDataSetChanged();
        return true;
    }

    private static ArrayList<String> row(String... values) {
        return new ArrayList<>(Arrays.asList(values));
    }
}
