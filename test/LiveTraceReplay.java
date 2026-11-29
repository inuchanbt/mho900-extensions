import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Locale;
import mho984.pd.*;

/** Replays an actual device snapshot independently of Android/Frida transport. */
public final class LiveTraceReplay {
    public static void main(String[] args) throws Exception {
        byte[] bits=Files.readAllBytes(Paths.get(args[0]));
        double interval=Double.parseDouble(args[1]), origin=Double.parseDouble(args[4]);
        int count=Integer.parseInt(args[2]), channel=Integer.parseInt(args[3]);
        if(bits.length!=(count+7)/8)throw new IllegalArgumentException("Buffer length");
        DigitalBus.Input input=new DigitalBus.Input(1,channel,1,1.0/interval,0,origin);
        try(DigitalBus.Capture capture=new UsbPdBus().open(input,event->{
            UsbPdDecoder.Frame f=((UsbPdBus.Packet)event).frame;
            StringBuilder hex=new StringBuilder();for(byte b:f.wireBytes)hex.append(String.format(Locale.US,"%02x",b&255));
            System.out.printf(Locale.US,"%d\t%d\t%d\t%s\t%s\t%s\t%d\t%s%n",channel,f.startSample,f.endSample,f.address.label,f.messageName(),f.status,f.header(),hex);
        })) {capture.acceptChannelBits(channel,ByteBuffer.wrap(bits),0,count,0);}
    }
}
