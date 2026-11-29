import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import mho984.pd.PacketCsv;
public final class PacketCsvTest {
    static void check(boolean value) {if(!value)throw new AssertionError();}
    public static void main(String[] args)throws Exception {
        List<PacketCsv.Row> rows=new ArrayList<>();
        for(int i=0;i<65;i++)rows.add(new PacketCsv.Row(-.001+i*.002,.0001+i*.002,"SOP","Message,\"quoted\"\nline","OK",65,"3d312c220a"));
        StringWriter out=new StringWriter();PacketCsv.write(out,4,15,"9007199254740993","held","ASCII",2e-7,rows);
        String csv=out.toString();check(csv.contains("\"9007199254740993\""));
        check(csv.contains("\"Message,\"\"quoted\"\"\nline\""));check(csv.contains("\"ASCII: =1,\"\".\""));
        check(csv.contains("\"64\","));check(csv.contains("\"-0.001\""));check(csv.endsWith("\r\n"));
        check(PacketCsv.formatBytes("00ff","Hex").equals("00 FF"));
        check(PacketCsv.formatBytes("00ff","Dec").equals("0 255"));
        check(PacketCsv.formatBytes("00ff","Bin").equals("00000000 11111111"));
        check(PacketCsv.formatBytes("001f207e7f","ASCII").equals(".. ~."));
        StringWriter multi=new StringWriter();PacketCsv.header(multi);
        PacketCsv.append(multi,1,1,"101","accumulated","Hex",2e-7,rows.subList(0,2));
        PacketCsv.append(multi,1,1,"102","accumulated","Hex",2e-7,rows.subList(2,4));
        String[] lines=multi.toString().split("\r\n");check(lines.length==5);
        check(lines[1].contains("\"101\",\"accumulated\",\"0\""));
        check(lines[3].contains("\"102\",\"accumulated\",\"0\""));
        try {PacketCsv.formatBytes("123","Hex");throw new AssertionError();}catch(IllegalArgumentException expected){}
        System.out.println("CSV quoting, signed time, 64-bit IDs, all rows and four data formats passed");
    }
}
