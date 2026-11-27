# The native bridge looks up this method by name and JNI descriptor.
-keepclassmembers class * implements mho984.pd.DigitalBus$Capture {
    public void acceptChannelBits(int, java.nio.ByteBuffer, int, int, long);
}
