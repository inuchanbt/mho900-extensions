import mho984.pd.PacketCsv;
import mho984.pd.PacketHistory;
import mho984.pd.WaveformReplay;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class PacketHistoryTest {
    static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    static PacketCsv.Row row(double start,String wire){return new PacketCsv.Row(start,start+.0003,"SOP","Request","OK",0x1082,wire);}
    static void add(PacketHistory history,int channel,String record,double time){history.append(channel,record,2e-7,Collections.singletonList(row(time,"82103cd04250a88d0a1c")));}
    static final class Sink extends Writer {
        long chars,lines;
        public void write(char[] data,int start,int length){chars+=length;for(int i=start;i<start+length;i++)if(data[i]=='\n')lines++;}
        public void write(int c){chars++;if(c=='\n')lines++;}
        public void write(String s){chars+=s.length();for(int i=0;i<s.length();i++)if(s.charAt(i)=='\n')lines++;}
        public void flush(){}public void close(){}
    }
    static void functional()throws Exception {
        PacketHistory h=new PacketHistory(2,4);PacketHistory.Snapshot empty=h.snapshot(1);
        add(h,1,"9007199254740993",-.001);PacketHistory.Snapshot frozen=h.snapshot(1);
        add(h,1,"9007199254740993",-.001+1e-7); // re-reading a slightly shifted crop
        check(h.snapshot(1)==frozen,"Duplicate must not publish/copy a new history");
        add(h,1,"9007199254740993",.002);add(h,1,"9007199254740994",-.001);
        add(h,1,"9007199254740995",.004);
        check(h.snapshot(1).packets==3&&h.snapshot(1).records==2&&h.snapshot(1).full,"Record cap");
        add(h,1,"9007199254740994",.005);add(h,1,"9007199254740994",.007);
        check(h.snapshot(1).packets==4,"Packet cap");check(empty.packets==0&&frozen.packets==1,"Frozen handles changed");
        StringWriter oldCsv=new StringWriter();frozen.writeCsv(oldCsv,1,"Hex",()->false);
        check(oldCsv.toString().split("\r\n").length==2&&oldCsv.toString().contains("9007199254740993"),"Frozen CSV");
        StringWriter csv=new StringWriter();h.snapshot(1).writeCsv(csv,1,"Hex",()->false);
        String[] lines=csv.toString().split("\r\n");check(lines.length==5,"All bounded rows");
        check(lines[1].contains("\"0\"")&&lines[3].contains("9007199254740994"),"Distinct record IDs");
        add(h,0,"1",0);check(h.snapshot(0).packets==1&&h.snapshot(1).packets==4,"Channel isolation");
        try{h.snapshot(1).writeCsv(new Sink(),1,"Hex",()->true);throw new AssertionError("Cancellation ignored");}
        catch(InterruptedIOException expected){}

        // Hold the writer lock deliberately. A UI read/export handle must not wait for it.
        PacketHistory blocked=new PacketHistory();CountDownLatch inside=new CountDownLatch(1),release=new CountDownLatch(1);
        AtomicReference<Throwable> error=new AtomicReference<>();
        Thread writer=new Thread(()->{try{blocked.append(1,"1",2e-7,new AbstractList<PacketCsv.Row>(){
            public int size(){return 1;}
            public PacketCsv.Row get(int index){inside.countDown();try{release.await();}catch(InterruptedException e){throw new RuntimeException(e);}return row(0,"8100");}
        });}catch(Throwable e){error.set(e);}});
        writer.start();check(inside.await(2,TimeUnit.SECONDS),"Writer did not acquire lock");
        ExecutorService reader=Executors.newSingleThreadExecutor();
        try{check(reader.submit(()->blocked.snapshot(1).packets).get(1,TimeUnit.SECONDS)==0,"Read under writer lock");}
        finally{release.countDown();writer.join(2000);reader.shutdownNow();}
        check(error.get()==null&&!writer.isAlive(),"Blocked writer failed");
        System.out.println("History caps, repeat/crop deduplication, 64-bit IDs, immutable exports, cancellation and lock-free reads passed");
    }
    static void replay() {
        PacketHistory history = new PacketHistory();
        WaveformReplay input = new WaveformReplay();
        byte[] wave = {(byte) 0x92, (byte) 0x83};
        byte[] different = {(byte) 0x92, (byte) 0x82};
        WaveformReplay.Match single = input.identify("100", 16, -.01, 2e-7, wave, 0);
        add(history, 1, single.recordId, .001);
        PacketHistory.Snapshot saved = history.snapshot(1);
        input.observeRunState(true, 360000);
        WaveformReplay.Match resumed = input.identify("101", 16, -.01, 2e-7, wave, 360500);
        check(resumed.newAlias && resumed.recordId.equals("100"), "Long STOP then replay in RUN");
        add(history, 1, resumed.recordId, .001);
        WaveformReplay.Match run = input.identify("102", 16, -.01, 2e-7, wave, 361200);
        check(run.newAlias && run.recordId.equals("100"), "Replay another ID within RUN");
        add(history, 1, run.recordId, .001);
        check(history.snapshot(1) == saved, "Neither alias may change CSV snapshot or counters");

        // A crop of an aliased record may reveal a packet that was not in the old view.
        WaveformReplay.Match crop = input.identify("102", 8, -.03, 2e-7, new byte[]{0x71}, 361300);
        check(!crop.newAlias && crop.recordId.equals("100"), "Same native ID retains alias during cropping");
        add(history, 1, crop.recordId, .002);
        check(history.snapshot(1).records == 1 && history.snapshot(1).packets == 2, "New packet in crop");

        input.identify("103", 16, -.01, 2e-7, wave, 362000);
        WaveformReplay.Match newWave = input.identify("104", 16, -.01, 2e-7, different, 362300);
        check(!newWave.newAlias && newWave.recordId.equals("104"), "One sample differs despite equal decoded packets");
        add(history, 1, newWave.recordId, .001);
        check(history.snapshot(1).records == 2, "Independent acquisition survives");
        WaveformReplay.Match newAxis = input.identify("105", 16, -.0101, 2e-7, different, 362500);
        check(!newAxis.newAlias, "Exact samples on a different time axis");
        WaveformReplay.Match later = input.identify("106", 16, -.0101, 2e-7, different, 365000);
        check(!later.newAlias, "An old pattern does not make a later acquisition a replay");
        input.stillDisplayed("106", 380000);
        check(input.identify("107", 16, -.0101, 2e-7, different, 380500).newAlias,
                "Same displayed acquisition stays eligible while actually observed");
        check(!new WaveformReplay().identify("200", 16, -.01, 2e-7, wave, 380500).newAlias, "Independent input");
        System.out.println("Waveform replay checks passed for STOP-to-RUN, RUN, alias crops, distinct acquisitions and expiry");
    }
    static void stress(int seconds)throws Exception {
        PacketHistory h=new PacketHistory();AtomicReference<Throwable> error=new AtomicReference<>();
        CountDownLatch filled=new CountDownLatch(1);AtomicBoolean stop=new AtomicBoolean();AtomicLong exports=new AtomicLong(),writes=new AtomicLong();
        long began=System.nanoTime(),deadline=began+TimeUnit.SECONDS.toNanos(seconds);
        Thread producer=new Thread(()->{try{
            for(int c=0;c<4;c++)for(int r=0;r<256;r++){
                List<PacketCsv.Row> rows=new ArrayList<>();int n=r==255?55:39; // 10000 rows/channel
                for(int p=0;p<n;p++)rows.add(row(p*.001,"82103cd04250a88d0a1c"));
                h.append(c,Integer.toString(1000+r),2e-7,rows);
            }
            filled.countDown();
            while(!stop.get()){
                for(int c=0;c<4;c++){add(h,c,"1255",0);add(h,c,"99999",0);writes.addAndGet(2);}
                Thread.yield();
            }
        }catch(Throwable e){error.compareAndSet(null,e);filled.countDown();}},"history-producer");
        Thread exporter=new Thread(()->{try{
            while(!stop.get())for(int c=0;c<4&&!stop.get();c++){
                PacketHistory.Snapshot frozen=h.snapshot(c);Sink sink=new Sink();frozen.writeCsv(sink,1,"Bin",()->false);
                check(sink.lines==frozen.packets+1,"Concurrent export row count");exports.incrementAndGet();
            }
        }catch(Throwable e){error.compareAndSet(null,e);}},"history-exporter");
        producer.start();exporter.start();long reads=0,maxBatchNanos=0;
        try{
            while(System.nanoTime()<deadline&&error.get()==null){
                long t=System.nanoTime();
                for(int i=0;i<4096;i++){
                    PacketHistory.Snapshot view=h.snapshot(i&3);
                    check(view.packets<=10000&&view.records<=256,"Unbounded history");reads++;
                }
                maxBatchNanos=Math.max(maxBatchNanos,System.nanoTime()-t);Thread.yield();
            }
        }finally{stop.set(true);producer.join(5000);exporter.join(10000);}
        check(!producer.isAlive()&&!exporter.isAlive(),"Worker did not stop");
        if(error.get()!=null)throw new AssertionError("Concurrent stress failed",error.get());
        check(filled.getCount()==0,"Not filled");
        for(int c=0;c<4;c++)check(h.snapshot(c).packets==10000&&h.snapshot(c).records==256&&h.snapshot(c).full,"Not at capacity");
        check(reads>1000000&&exports.get()>8,"Insufficient stress work");
        System.out.println("{\"stressSeconds\":"+seconds+",\"channels\":4,\"packetsPerChannel\":10000,\"recordsPerChannel\":256,\"snapshotReads\":"+reads+
                ",\"concurrentCsvExports\":"+exports.get()+",\"fullCapacityAppendAttempts\":"+writes.get()+",\"max4096ReadBatchMillis\":"+(maxBatchNanos/1e6)+",\"passed\":true}");
    }
    public static void main(String[] args)throws Exception {functional();replay();if(args.length>0)stress(Integer.parseInt(args[0]));}
}
