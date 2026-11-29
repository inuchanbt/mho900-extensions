package mho984.pd;

import java.io.IOException;
import java.io.Writer;
import java.util.List;
import java.util.Locale;

/** UTF-8 callers may prepend a BOM. Numeric times use trigger-relative seconds. */
public final class PacketCsv {
    public static final class Row {
        public final double start, end;
        public final String address, message, status, wireHex;
        public final int header;
        public Row(double start,double end,String address,String message,String status,int header,String wireHex) {
            if(!Double.isFinite(start)||!Double.isFinite(end)||end<start)throw new IllegalArgumentException("Invalid packet time");
            this.start=start;this.end=end;this.address=address;this.message=message;this.status=status;this.header=header;this.wireHex=wireHex;
        }
    }
    private PacketCsv() { }
    public static void write(Writer out,int slot,int channel,String recordId,String recordState,String format,double interval,List<Row> rows) throws IOException {
        header(out);
        append(out,slot,channel,recordId,recordState,format,interval,rows);
    }
    public static void header(Writer out) throws IOException {
        line(out,"decode_slot","channel","record_id","record_state_at_export","packet_index","start_s","end_s","duration_s",
                "address","message","status","header_hex","wire_hex","format","display_data","sample_interval_s");
    }
    public static void append(Writer out,int slot,int channel,String recordId,String recordState,String format,double interval,List<Row> rows) throws IOException {
        if(slot<1||slot>4||channel<0||channel>15||recordId==null||!recordId.matches("[0-9]+")
                ||!(interval>0)||!Double.isFinite(interval))throw new IllegalArgumentException("Invalid record");
        int index=0;
        for(Row r:rows) {
            appendRow(out,slot,channel,recordId,recordState,format,interval,index++,r);
        }
    }
    static void appendRow(Writer out,int slot,int channel,String recordId,String recordState,String format,double interval,int index,Row r)throws IOException {
            line(out,Integer.toString(slot),"D"+channel,recordId,recordState,Integer.toString(index),Double.toString(r.start),
                    Double.toString(r.end),Double.toString(r.end-r.start),r.address,r.message,r.status,
                    r.header<0?"":String.format(Locale.US,"0x%04X",r.header),"0x"+r.wireHex.toUpperCase(Locale.US),
                    format,format+": "+formatBytes(r.wireHex,format),Double.toString(interval));
    }
    public static String formatBytes(String hex,String format) {
        if(!hex.matches("(?:[0-9a-fA-F]{2})*"))throw new IllegalArgumentException("Invalid packet hex");
        if(!format.equals("Hex")&&!format.equals("Dec")&&!format.equals("Bin")&&!format.equals("ASCII"))throw new IllegalArgumentException("Invalid format");
        StringBuilder text=new StringBuilder();
        for(int i=0;i<hex.length();i+=2) {
            int value=Integer.parseInt(hex.substring(i,i+2),16);
            if(format.equals("ASCII"))text.append(value>=32&&value<=126?(char)value:'.');
            else {
                if(text.length()>0)text.append(' ');
                if(format.equals("Dec"))text.append(value);
                else if(format.equals("Bin"))text.append(String.format(Locale.US,"%8s",Integer.toBinaryString(value)).replace(' ','0'));
                else text.append(hex.substring(i,i+2).toUpperCase(Locale.US));
            }
        }
        return text.toString();
    }
    private static void line(Writer out,String... cells) throws IOException {
        for(int i=0;i<cells.length;i++) {
            if(i>0)out.write(',');
            // Quoted strings preserve commas, quotes and CR/LF; data has a format prefix
            // so ASCII bytes cannot become a spreadsheet formula.
            out.write('"');out.write(cells[i].replace("\"","\"\""));out.write('"');
        }
        out.write("\r\n");
    }
}
