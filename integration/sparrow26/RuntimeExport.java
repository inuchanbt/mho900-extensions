package mho984.pd;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.PopupWindow;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;
import static mho984.pd.RuntimeMenu.call;
import static mho984.pd.RuntimeMenu.field;
import static mho984.pd.RuntimeMenu.type;

/** Snapshot -> owned temporary CSV -> unchanged native SavePopupView/FileUtils.copy. */
final class RuntimeExport {
    private final File directory;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Runnable changed;
    private final List<File> scratch=new ArrayList<>();
    private volatile boolean closed,busy;
    private volatile JSONObject report=new JSONObject();
    private Thread worker;
    private Object param,manager,originalProc;
    private PopupWindow popup;
    private String originalSource,originalPrefix,currentPrefix;
    private int originalType,sequence;
    private boolean ownsParam;
    private final JSONArray exports=new JSONArray();

    RuntimeExport(String token,String cacheDir,Runnable changed)throws Exception {
        if(!token.matches("[0-9a-f]{32}"))throw new IllegalArgumentException("Invalid session token");
        File parent=new File(cacheDir).getCanonicalFile();
        if(!parent.getPath().equals("/data/local/tmp/mho984-pd-probe-"+token+"/oat"))throw new IllegalArgumentException("Invalid session cache");
        directory=new File(parent,"usb-pd-csv");this.changed=changed;
    }
    boolean busy() {return busy;}
    PopupWindow popup() {return popup;}
    private void initSave()throws Exception {
        if(param!=null)return;
        Object model=call(type("com.rigol.scope.utilities.ContextUtil"),"getAppViewModel",type("com.rigol.scope.viewmodels.StorageViewModel"));
        param=call(call(model,"getSaveLiveData"),"getValue");
        manager=call(type("com.rigol.scope.utilities.PopupViewManager"),"getInstance");
        popup=(PopupWindow)call(manager,"get",type("com.rigol.scope.views.save.SavePopupView"));
    }
    void begin(int slot,int channel,String format,JSONObject packetRecord,String recordState)throws Exception {
        if(closed||busy)throw new IllegalStateException("Export is busy");
        initSave();
        if(popup.isShowing())throw new IllegalStateException("Close the Save dialog before exporting again");
        restoreParam();
        if(packetRecord==null||packetRecord.getJSONArray("frames").length()==0)throw new IllegalStateException("No packet record to export");
        final JSONObject frozen=new JSONObject(packetRecord.toString());
        if(!directory.isDirectory()&&!directory.mkdir())throw new IOException("Cannot create CSV staging directory");
        final String prefix=String.format(Locale.US,"USBPD%d_%s_%03d",slot,new SimpleDateFormat("HHmmss",Locale.US).format(new Date()),++sequence);
        final File part=new File(directory,prefix+".part"),csv=new File(directory,prefix+".csv");
        if(part.exists()||csv.exists())throw new IOException("Export name already exists");
        scratch.add(part);scratch.add(csv);busy=true;
        report=new JSONObject().put("state","writing").put("slot",slot).put("channel",channel).put("format",format)
                .put("recordId",frozen.getString("sampleTimeStamp")).put("recordState",recordState)
                .put("rows",frozen.getJSONArray("frames").length()).put("stagingFile",csv.getPath());
        worker=new Thread(()->{
            try {
                List<PacketCsv.Row> rows=new ArrayList<>();JSONArray frames=frozen.getJSONArray("frames");
                for(int i=0;i<frames.length();i++) {
                    if(closed)throw new InterruptedIOException("Export cancelled");
                    JSONObject f=frames.getJSONObject(i);rows.add(new PacketCsv.Row(f.getDouble("startSeconds"),f.getDouble("endSeconds"),
                            f.getString("address"),f.getString("message"),f.getString("status"),f.getInt("header"),f.getString("wireHex")));
                }
                try(Writer out=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(part),StandardCharsets.UTF_8))) {
                    out.write('\ufeff');PacketCsv.write(out,slot,channel,frozen.getString("sampleTimeStamp"),recordState,format,frozen.getDouble("intervalSeconds"),rows);
                }
                if(closed)throw new InterruptedIOException("Export cancelled");
                if(!part.renameTo(csv))throw new IOException("Cannot finalize CSV");
                final String sha=sha256(csv);
                ui.post(()->{
                    if(closed)return;
                    try {
                        if(popup.isShowing())throw new IllegalStateException("Save dialog opened during export");
                        originalSource=(String)call(param,"getDecodeDataPath");originalProc=call(param,"getFileProc");
                        originalType=(Integer)call(param,"getFileType");originalPrefix=(String)call(param,"getPrefix");
                        currentPrefix=prefix;ownsParam=true;
                        // SavePopupView copies the file from these model values. No driver
                        // storage setting writes are needed to prepare our CSV save dialog.
                        call(param,"setDecodeDataPath",csv.getPath());
                        call(param,"setFileProc",type("com.rigol.scope.cil.ServiceEnum$StorageFunc").getField("FUNC_SAVE_DECDAT").get(null));
                        Object kind=type("com.rigol.scope.cil.ServiceEnum$enFileType").getField("FILETYPE_CSV").get(null);
                        call(param,"setFileType",(Integer)field(kind,"value1"));call(param,"setPrefix",prefix);
                        call(manager,"show",popup.getClass());
                        report=new JSONObject(report.toString()).put("state","save-dialog").put("sha256",sha).put("bytes",csv.length()).put("prefix",prefix);
                        exports.put(new JSONObject(report.toString()));
                    }catch(Exception error){fail(error);}
                    finally {busy=false;changed.run();}
                });
            }catch(Exception error){if(!closed)ui.post(()->{if(!closed){fail(error);busy=false;changed.run();}});}
        },"USB-PD-CSV");worker.start();
    }
    private void fail(Exception error) {
        try{
            report=new JSONObject(report.toString()).put("state","error").put("error",error.toString());
            restoreParam();
            if(popup!=null)android.widget.Toast.makeText(popup.getContentView().getContext(),"USB PD export failed: "+error.getMessage(),android.widget.Toast.LENGTH_LONG).show();
        }catch(Exception restoreError){try{report.put("restoreError",restoreError.toString());}catch(Exception ignored){}}
    }
    private boolean sourceIsOurs()throws Exception {
        Object path=param==null?null:call(param,"getDecodeDataPath");
        if(path==null)return false;
        File source=new File(path.toString()).getCanonicalFile();
        return directory.getCanonicalFile().equals(source.getParentFile())&&scratch.contains(source);
    }
    private void restoreParam()throws Exception {
        if(!ownsParam)return;
        if(sourceIsOurs()) {
            if(popup.isShowing())popup.dismiss();
            call(param,"setDecodeDataPath",originalSource);call(param,"setFileProc",originalProc);call(param,"setFileType",originalType);
            if(Objects.equals(call(param,"getPrefix"),currentPrefix))call(param,"setPrefix",originalPrefix);
        }
        ownsParam=false;
    }
    void cancelDialog()throws Exception {
        if(popup!=null && popup.isShowing() && sourceIsOurs())popup.dismiss();
    }
    /** Test the unchanged native Save button and inspect only newly created files. */
    JSONObject clickSave()throws Exception {
        if(popup==null||!popup.isShowing()||!sourceIsOurs())throw new IllegalStateException("USB PD Save dialog is not open");
        File folder=new File((String)call(param,"getPathName"));String prefix=(String)call(param,"getPrefix");
        Set<String> existing=new HashSet<>();File[] before=folder.listFiles();
        if(before==null)throw new IOException("Save destination is unavailable: "+folder);
        for(File f:before)existing.add(f.getName());
        // A test must never overwrite an existing user export.
        if(new File(folder,prefix+".csv").exists())throw new IOException("Save destination already exists");
        View save=(View)field(field(popup,"binding"),"saveBtn");
        if(!save.isEnabled()||!save.performClick())throw new IllegalStateException("Native Save click rejected");
        JSONArray saved=new JSONArray();File[] after=folder.listFiles();
        if(after!=null)for(File file:after)if(file.getName().startsWith(prefix)&&file.getName().endsWith(".csv")&&!existing.contains(file.getName()))
            saved.put(new JSONObject().put("path",file.getPath()).put("bytes",file.length()).put("sha256",sha256(file)));
        if(saved.length()!=1)throw new IOException("Expected one new native CSV file, found "+saved.length());
        report=new JSONObject(report.toString()).put("savedFiles",saved);
        return snapshot();
    }
    JSONObject snapshot()throws Exception {
        JSONObject value=new JSONObject(report.toString()).put("busy",busy).put("exports",exports);
        if(param!=null)value.put("saveShowing",popup.isShowing()).put("savePath",call(param,"getPathName"))
                .put("savePrefix",call(param,"getPrefix")).put("saveFileType",call(param,"getFileType"))
                .put("saveFileProc",String.valueOf(call(param,"getFileProc"))).put("decodeDataPath",call(param,"getDecodeDataPath"));
        return value;
    }
    void shutdown()throws Exception {
        closed=true;if(worker!=null){worker.interrupt();worker.join(5000);}
        if(worker!=null&&worker.isAlive())throw new IllegalStateException("CSV writer still running");
    }
    void close()throws Exception {
        ui.removeCallbacksAndMessages(null);restoreParam();
        for(File file:scratch)if(file.exists()&&!file.delete())throw new IOException("Cannot remove owned CSV staging file");
        if(directory.exists()&&!directory.delete())throw new IOException("Cannot remove owned CSV staging directory");
        busy=false;report=new JSONObject(report.toString()).put("workerStopped",true).put("saveUiRestored",!ownsParam).put("stagingRemoved",!directory.exists());
    }
    private static String sha256(File file)throws Exception {
        MessageDigest hash=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[8192];
        try(InputStream input=new FileInputStream(file)){for(int n;(n=input.read(buffer))!=-1;)hash.update(buffer,0,n);}
        StringBuilder text=new StringBuilder();for(byte b:hash.digest())text.append(String.format(Locale.US,"%02x",b&255));return text.toString();
    }
}
