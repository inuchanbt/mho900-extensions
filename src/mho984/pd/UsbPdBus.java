package mho984.pd;

import java.nio.ByteBuffer;

public final class UsbPdBus implements DigitalBus {
    public static final String KEY = "mho984.usb-pd";

    @Override public String key() { return KEY; }
    @Override public String label() { return "USB PD"; }

    public static final class Packet extends DigitalBus.Event {
        public final UsbPdDecoder.Frame frame;

        private Packet(Input input, UsbPdDecoder.Frame frame) {
            super(input, frame.startSample, frame.endSample,
                    frame.header() < 0 ? frame.address.label :
                            frame.address.label + " " + frame.messageName(), frame.status.name());
            this.frame = frame;
        }
    }

    @Override public Capture open(Input input, Sink sink) {
        if (sink == null) throw new NullPointerException("sink");
        return new ScopeCapture(input, sink);
    }

    private static final class ScopeCapture implements Capture {
        private final Input input;
        private final LogicInput logic;
        private long nextSample = -1;
        private boolean ended;

        ScopeCapture(Input input, Sink sink) {
            this.input = input;
            logic = new LogicInput(input.channel, input.sampleRateHz,
                    frame -> sink.onEvent(new Packet(input, frame)));
        }

        @Override public void acceptChannelBits(int channel, ByteBuffer bytes, int bitOffset,
                int sampleCount, long firstSample) {
            if (ended) throw new IllegalStateException("capture ended");
            if (channel != input.channel) throw new IllegalArgumentException("wrong digital channel");
            if (firstSample < nextSample) throw new IllegalArgumentException("overlapping sample block");
            try {
                logic.acceptChannelBits(bytes, bitOffset, sampleCount, firstSample);
            } catch (RuntimeException ex) {
                // An output sink can fail after consuming part of the block.
                ended = true;
                throw ex;
            }
            if (sampleCount != 0) nextSample = firstSample + sampleCount;
        }

        @Override public void close() {
            if (!ended) {
                ended = true;
                logic.finish();
            }
        }

        @Override public void cancel() { ended = true; }
    }
}
