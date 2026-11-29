package mho984.pd;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.Writer;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Bounded append-only history. Readers get a published immutable handle in O(1).
 * Traversal, grouping and CSV formatting belong to an export worker, never a UI refresh.
 */
public final class PacketHistory {
    public static final int MAX_RECORDS=256, MAX_PACKETS=10000;
    private final Channel[] channels=new Channel[16];
    private final int recordLimit,packetLimit;

    public PacketHistory() {this(MAX_RECORDS,MAX_PACKETS);}
    public PacketHistory(int recordLimit,int packetLimit) {
        if(recordLimit<1||packetLimit<1)throw new IllegalArgumentException("Invalid history capacity");
        this.recordLimit=recordLimit;this.packetLimit=packetLimit;
        for(int i=0;i<channels.length;i++)channels[i]=new Channel(i);
    }
    private Channel channel(int channel) {
        if(channel<0||channel>=channels.length)throw new IllegalArgumentException("D0-D15 required");
        return channels[channel];
    }
    /** No locking, scanning, JSON, row copying or per-read allocation. */
    public Snapshot snapshot(int channel) {return channel(channel).published;}

    /** Decode-worker operation. Its writer lock is never acquired by a reader. */
    public void append(int channel,String recordId,double interval,List<PacketCsv.Row> rows) {
        if(recordId==null||!recordId.matches("[0-9]+")||!(interval>0)||!Double.isFinite(interval))
            throw new IllegalArgumentException("Invalid history record");
        Channel lane=channel(channel);
        synchronized(lane) {
            Snapshot old=lane.published;Node head=old.head;int count=old.packets;
            Record record=lane.records.get(recordId);
            for(PacketCsv.Row row:rows) {
                if(record==null) {
                    if(lane.records.size()>=recordLimit||count>=packetLimit)break;
                    record=new Record();lane.records.put(recordId,record);
                }
                String key=row.address+"/"+row.status+"/"+row.wireHex;
                NavigableMap<Double,Entry> times=record.times.get(key);
                if(times!=null) {
                    Entry before=value(times.floorEntry(row.start)),after=value(times.ceilingEntry(row.start));
                    if(duplicate(before,row,interval)||duplicate(after,row,interval))continue;
                }
                if(count>=packetLimit)break;
                if(times==null){times=new TreeMap<>();record.times.put(key,times);}
                Entry entry=new Entry(recordId,interval,row,record.count++);
                times.put(row.start,entry);head=new Node(entry,head);count++;
            }
            boolean full=count>=packetLimit||lane.records.size()>=recordLimit;
            if(count!=old.packets||full!=old.full)
                lane.published=new Snapshot(channel,head,count,lane.records.size(),full);
        }
    }
    private static Entry value(Map.Entry<Double,Entry> value) {return value==null?null:value.getValue();}
    private static boolean duplicate(Entry old,PacketCsv.Row row,double interval) {
        return old!=null&&Math.abs(old.row.start-row.start)<=Math.max(old.interval,interval)*2;
    }
    private static final class Record {
        int count;
        final Map<String,NavigableMap<Double,Entry>> times=new HashMap<>();
    }
    private static final class Channel {
        final Map<String,Record> records=new HashMap<>();
        volatile Snapshot published;
        Channel(int channel){published=new Snapshot(channel,null,0,0,false);}
    }
    private static final class Entry {
        final String recordId;final double interval;final PacketCsv.Row row;final int index;
        Entry(String id,double interval,PacketCsv.Row row,int index){recordId=id;this.interval=interval;this.row=row;this.index=index;}
    }
    private static final class Node {
        final Entry entry;final Node previous;
        Node(Entry entry,Node previous){this.entry=entry;this.previous=previous;}
    }
    public static final class Snapshot {
        public final int channel,packets,records;
        public final boolean full;
        private final Node head;
        private Snapshot(int channel,Node head,int packets,int records,boolean full){
            this.channel=channel;this.head=head;this.packets=packets;this.records=records;this.full=full;
        }
        /** Worker only: immutable old nodes remain valid as new packets arrive. */
        public void writeCsv(Writer writer,int slot,String format,BooleanSupplier cancelled)throws IOException {
            if(slot<1||slot>4)throw new IllegalArgumentException("Decode1-4 required");
            PacketCsv.formatBytes("",format);
            List<Entry> entries=new ArrayList<>(packets);
            for(Node n=head;n!=null;n=n.previous){check(cancelled);entries.add(n.entry);}
            Collections.reverse(entries);
            Map<String,List<Entry>> records=new LinkedHashMap<>();
            for(Entry e:entries){check(cancelled);records.computeIfAbsent(e.recordId,k->new ArrayList<>()).add(e);}
            PacketCsv.header(writer);
            for(List<Entry> record:records.values())for(Entry e:record){
                check(cancelled);
                PacketCsv.appendRow(writer,slot,channel,e.recordId,"accumulated",format,e.interval,e.index,e.row);
            }
        }
        private static void check(BooleanSupplier cancelled)throws InterruptedIOException {
            if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Export cancelled");
        }
    }
}
