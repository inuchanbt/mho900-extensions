package mho984.pd;

import java.nio.ByteBuffer;

/** Contract between the scope's Decode menu, acquisition worker, and renderer. */
public interface DigitalBus {
    String key();
    String label();
    Capture open(Input input, Sink sink);

    final class Input {
        public final int slot, channel;
        public final long recordId, anchorSample;
        public final double sampleRateHz, anchorSeconds;

        /** anchorSeconds is the time on the waveform at anchorSample (e.g. the trigger). */
        public Input(int slot, int channel, long recordId, double sampleRateHz,
                long anchorSample, double anchorSeconds) {
            if (slot < 1 || slot > 4 || channel < 0 || channel > 15 || anchorSample < 0
                    || !(sampleRateHz > 0) || Double.isInfinite(sampleRateHz)
                    || Double.isNaN(anchorSeconds) || Double.isInfinite(anchorSeconds))
                throw new IllegalArgumentException("invalid decode input or timebase");
            this.slot = slot;
            this.channel = channel;
            this.recordId = recordId;
            this.sampleRateHz = sampleRateHz;
            this.anchorSample = anchorSample;
            this.anchorSeconds = anchorSeconds;
        }

        public double secondsAt(long sample) {
            return anchorSeconds + (sample - anchorSample) / sampleRateHz;
        }
    }

    interface Capture extends AutoCloseable {
        /** One source lane. bitOffset is relative to bit 7 of bytes.position().
         * firstSample is the absolute index of that first valid bit. Consume synchronously;
         * neither the buffer nor any view of it may be retained after this method returns. */
        void acceptChannelBits(int channel, ByteBuffer bytes, int bitOffset, int sampleCount,
                long firstSample);
        /** End of record. May emit a final incomplete packet. */
        @Override void close();
        /** Discard partial decoder state on source/record replacement. */
        void cancel();
    }

    class Event {
        public final Input input;
        public final long startSample, endSample;
        public final String label, status;

        public Event(Input input, long startSample, long endSample, String label, String status) {
            this.input = input;
            this.startSample = startSample;
            this.endSample = endSample;
            this.label = label;
            this.status = status;
        }
    }

    interface Sink {
        /** Both waveform annotation and table row refer to this event. */
        void onEvent(Event event);
    }
}
