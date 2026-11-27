import mho984.pd.DigitalBus;

final class NativeInput {
    static native void submit(DigitalBus.Capture capture, int channel, byte[] bytes, int bitOffset,
            int sampleCount, long firstSample);
}
