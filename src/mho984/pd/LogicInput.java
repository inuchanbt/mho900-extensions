package mho984.pd;

import java.nio.ByteBuffer;

/** Adapts digital LA blocks to transitions on one selected CC input. */
public final class LogicInput {
    private final int mask;
    private final UsbPdDecoder decoder;
    private int previous = -1;
    private long nextSample;

    public LogicInput(int channel, double sampleRateHz, UsbPdDecoder.Listener listener) {
        if (channel < 0 || channel > 15) throw new IllegalArgumentException("D0-D15 required");
        mask = 1 << channel;
        decoder = new UsbPdDecoder(sampleRateHz, listener);
    }

    public void accept(short[] words, int offset, int count, long firstSample) {
        if (offset < 0 || count < 0 || offset > words.length - count || firstSample < 0
                || firstSample > Long.MAX_VALUE - count) throw new IllegalArgumentException("range");
        if (count == 0) return;
        startBlock(firstSample);
        for (int i = 0; i < count; i++) {
            level((words[offset + i] & mask) == 0 ? 0 : 1, firstSample + i);
        }
        nextSample = firstSample + count;
    }

    /** A single digital lane in Sparrow .26's decoder-stream format, earliest bit first (MSB).
     * The caller owns the buffer. Only its current position..limit is readable. */
    public void acceptChannelBits(ByteBuffer bytes, int bitOffset, int count, long firstSample) {
        if (bitOffset < 0 || bitOffset > 7 || count < 0 || firstSample < 0
                || firstSample > Long.MAX_VALUE - count
                || (count > 0 && (long) bitOffset + count > 8L * bytes.remaining()))
            throw new IllegalArgumentException("invalid packed-channel range");
        if (count == 0) return;
        startBlock(firstSample);
        int index = bytes.position();
        int remaining = count;
        long sample = firstSample;
        while (remaining > 0) {
            int value = bytes.get(index++) & 255;
            int length = Math.min(8 - bitOffset, remaining);
            if (value == 0 || value == 255) {
                level(value & 1, sample);
            } else {
                for (int i = 0; i < length; i++) {
                    level((value >>> (7 - bitOffset - i)) & 1, sample + i);
                }
            }
            sample += length;
            remaining -= length;
            bitOffset = 0;
        }
        nextSample = sample;
    }

    private void startBlock(long firstSample) {
        if (previous >= 0 && nextSample != firstSample) finish();
    }

    private void level(int value, long sample) {
        if (previous >= 0 && value != previous) decoder.edge(sample);
        previous = value;
    }

    public void finish() {
        decoder.finish();
        previous = -1;
    }
}
