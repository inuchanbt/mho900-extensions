package mho984.pd;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.util.Locale;

/** Owned, non-interactive drawing layer; no native listeners or saved settings are changed. */
final class RuntimeAnnotations extends View implements ViewTreeObserver.OnPreDrawListener {
    interface Source { boolean enabled(int slot); int channel(int slot); JSONObject selection(int slot); }
    private final ViewGroup host;
    private final RuntimeDecode decoder;
    private final Source source;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private View main;
    private ViewTreeObserver tree;
    private boolean closed;
    private String key = "";
    private JSONObject state = new JSONObject();
    private JSONArray annotations = new JSONArray(), titles = new JSONArray();
    private Rect plot = new Rect();
    private static final int[] COLORS = {0xffff6666,0xff44dddd,0xffc689ff,0xffffc454};

    RuntimeAnnotations(ViewGroup host, RuntimeDecode decoder, Source source) {
        super(host.getContext()); this.host=host;this.decoder=decoder;this.source=source;
        setClickable(false);setFocusable(false);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        host.addView(this,new FrameLayout.LayoutParams(-1,-1));
        tree=host.getViewTreeObserver();tree.addOnPreDrawListener(this);
    }
    JSONObject snapshot() { return state; }
    Object horizontal() throws Exception {
        if(main==null || !main.isAttachedToWindow())main=findMain(host);
        return main==null || !main.isShown()?null:field(main,"horizontalParam");
    }
    void close() {
        closed=true;
        if(tree!=null && tree.isAlive())tree.removeOnPreDrawListener(this);
        host.removeView(this);annotations=new JSONArray();titles=new JSONArray();
    }
    @Override public boolean onPreDraw() {
        if(closed)return true;
        try { update(); }
        catch(Exception error) {
            if(key.equals(error.toString()))return true;
            key=error.toString();
            annotations=new JSONArray();titles=new JSONArray();
            try { state=new JSONObject().put("error",error.toString()).put("annotations",annotations); } catch(Exception ignored) { }
            invalidate();
        }
        return true;
    }
    private void update() throws Exception {
        if(main==null || !main.isAttachedToWindow())main=findMain(host);
        if(main==null || !main.isShown()) { clear("Main waveform not visible");return; }
        Object horizontal=field(main,"horizontalParam");
        if(horizontal==null) {clear("Horizontal state not available");return;}
        String mode=String.valueOf(call(horizontal,"getTimeMode"));
        if(!mode.equals("Horizontal_YT") || (Boolean)call(horizontal,"isZoom")) {clear("Annotations require main YT: "+mode);return;}
        long scale=((Number)call(horizontal,"getMainScale")).longValue(),offset=((Number)call(horizontal,"getMainOffset")).longValue();
        int[] xy=new int[2],base=new int[2];main.getLocationOnScreen(xy);host.getLocationOnScreen(base);
        Rect nextPlot=new Rect(xy[0]-base[0],xy[1]-base[1],xy[0]-base[0]+main.getWidth(),xy[1]-base[1]+main.getHeight());
        if(nextPlot.width()<20 || nextPlot.height()<100) {clear("Main waveform too small");return;}
        JSONObject observed=decoder.observed();boolean running=observed.optBoolean("running");long age=decoder.observationAge();
        JSONObject ids=observed.optJSONObject("records");
        StringBuilder signature=new StringBuilder(nextPlot.toString()).append('/').append(scale).append('/').append(offset).append('/').append(running).append('/').append(!running || age<=500);
        for(int i=0;i<4;i++) {
            int channel=source.channel(i);JSONObject data=decoder.latest(channel);
            signature.append('/').append(source.enabled(i)).append('/').append(channel).append('/').append(ids==null?"":ids.optString(""+channel));
            signature.append('/').append(source.selection(i));
            if(data!=null)signature.append('/').append(data.optString("sampleTimeStamp")).append('/').append(data.optString("timeStamp")).append('/').append(data.optLong("displayRevision"));
        }
        if(key.equals(signature.toString()))return;key=signature.toString();plot=nextPlot;
        WaveformTimeline axis=new WaveformTimeline(scale*1e-15,offset*1e-15,plot.width());
        JSONArray next=new JSONArray(),headings=new JSONArray(),slots=new JSONArray();
        paint.setTextSize(12);
        for(int slot=0;slot<4;slot++) {
            if(!source.enabled(slot))continue;
            int channel=source.channel(slot);JSONObject record=decoder.latest(channel);
            String observedId=ids==null?null:ids.optString(""+channel,null);
            boolean current=record!=null && WaveformTimeline.current(record.optString("sampleTimeStamp"),observedId,running,age);
            slots.put(new JSONObject().put("slot",slot+1).put("channel",channel).put("current",current).put("observedRecordId",observedId));
            if(!current)continue;
            JSONArray frames=record.getJSONArray("frames");
            float y=plot.top+90+slot*Math.max(64,(plot.height()-110)/4f);
            float[] right={plot.left-10,plot.left-10,plot.left-10};int visible=0,labels=0;
            for(int i=0;i<frames.length();i++) {
                JSONObject frame=frames.getJSONObject(i);double start=frame.getDouble("startSeconds"),end=frame.getDouble("endSeconds");
                JSONObject selection=source.selection(slot);
                boolean selected=selection!=null && selection.optString("recordId").equals(record.getString("sampleTimeStamp"))
                        && selection.optInt("channel",-1)==channel && selection.optString("wireHex").equals(frame.optString("wireHex"))
                        && Math.abs(selection.optDouble("startSeconds")-start)<=Math.max(record.optDouble("intervalSeconds"),selection.optDouble("intervalSeconds"))*2;
                double[] span=axis.clip(start,end);if(span==null)continue;
                float x1=plot.left+(float)span[0],x2=plot.left+(float)span[1];
                String text=frame.getString("message")+String.format(Locale.US," @%+.3f us",start*1e6);
                float width=Math.min(plot.width()-4,paint.measureText(text)+10),lx=Math.max(plot.left+2,Math.min(x1,plot.right-width-2));
                int row=-1;for(int j=0;j<3;j++)if(lx>=right[j]+3){row=j;right[j]=lx+width;break;}
                JSONObject item=new JSONObject().put("slot",slot+1).put("channel",channel).put("recordId",record.getString("sampleTimeStamp"))
                        .put("startSeconds",start).put("endSeconds",end).put("xStart",x1).put("xEnd",x2).put("y",y)
                        .put("message",frame.getString("message")).put("status",frame.getString("status")).put("selected",selected)
                        .put("label",text).put("labelVisible",row>=0).put("labelLeft",lx).put("labelWidth",width).put("labelRow",row);
                next.put(item);visible++;if(row>=0)labels++;
            }
            if(visible>0)headings.put(new JSONObject().put("slot",slot+1).put("x",plot.left+5).put("y",y+27)
                    .put("text","USB PD"+(slot+1)+" D"+channel+"  "+visible+" packets"+(labels<visible?" (zoom for labels)":"")));
        }
        annotations=next;titles=headings;
        state=new JSONObject().put("mainViewClass",main.getClass().getName()).put("mode",mode).put("running",running)
                .put("scaleFemtoseconds",Long.toString(scale)).put("offsetFemtoseconds",Long.toString(offset))
                .put("leftSeconds",axis.leftSeconds).put("rightSeconds",axis.rightSeconds)
                .put("plot",new JSONArray(new int[]{plot.left,plot.top,plot.width(),plot.height()}))
                .put("slots",slots).put("annotations",next).put("titles",headings).put("observationAgeMillis",age);
        invalidate();
    }
    private void clear(String reason) throws Exception {
        if(key.equals(reason))return;key=reason;annotations=new JSONArray();titles=new JSONArray();
        state=new JSONObject().put("reason",reason).put("annotations",annotations);invalidate();
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);if(closed)return;
        canvas.save();canvas.clipRect(plot);
        try {
            paint.setTextSize(12);paint.setStrokeWidth(1.5f);
            for(int i=0;i<annotations.length();i++) {
                JSONObject a=annotations.getJSONObject(i);int color=COLORS[a.getInt("slot")-1];
                if(a.optBoolean("selected"))color=0xffffff66;
                if(!a.getString("status").equals("OK"))color=0xffffc454;
                float x1=(float)a.getDouble("xStart"),x2=(float)a.getDouble("xEnd"),y=(float)a.getDouble("y");
                paint.setColor(color);canvas.drawLine(x1,y,x2,y,paint);canvas.drawLine(x1,y-5,x1,y+5,paint);canvas.drawLine(x2,y-5,x2,y+5,paint);
                if(a.getBoolean("labelVisible")) {
                    float lx=(float)a.getDouble("labelLeft"),w=(float)a.getDouble("labelWidth"),ly=y-22-a.getInt("labelRow")*20;
                    canvas.drawLine(x1,y-5,lx+5,ly+3,paint);
                    paint.setColor(0xed172026);canvas.drawRect(lx,ly-13,lx+w,ly+4,paint);
                    paint.setColor(color);canvas.drawText(a.getString("label"),lx+5,ly,paint);
                }
            }
            for(int i=0;i<titles.length();i++) {
                JSONObject h=titles.getJSONObject(i);paint.setColor(COLORS[h.getInt("slot")-1]);
                canvas.drawText(h.getString("text"),(float)h.getDouble("x"),(float)h.getDouble("y"),paint);
            }
        } catch(Exception ignored) { }
        canvas.restore();
    }
    private static View findMain(View view) {
        if(view.getClass().getName().equals("com.rigol.scope.views.baseview.MainWaveformView") && view.isShown())return view;
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){View found=findMain(((ViewGroup)view).getChildAt(i));if(found!=null)return found;}
        return null;
    }
    private static Object field(Object target,String name)throws Exception {
        for(Class<?> c=target.getClass();c!=null;c=c.getSuperclass())try{Field f=c.getDeclaredField(name);f.setAccessible(true);return f.get(target);}catch(NoSuchFieldException ignored){}
        throw new NoSuchFieldException(name);
    }
    private static Object call(Object target,String name)throws Exception {return target.getClass().getMethod(name).invoke(target);}
}
