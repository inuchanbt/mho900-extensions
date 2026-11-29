package mho984.pd;

import android.graphics.Color;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Button;
import android.widget.Toast;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.view.Gravity;
import java.util.TreeSet;
import java.util.Locale;
import androidx.recyclerview.widget.RecyclerView;
import com.rigol.scope.adapters.OnItemClickListener;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Ordinary Android listeners own the UI lifetime. No callback enters Frida. */
public final class RuntimeMenu implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private static final int PD_VALUE = 984;
    private static RuntimeMenu current;
    private final String token, selfTest;
    private final RuntimeExtension extension = new RuntimeExtension();
    private final RuntimeCapture capture;
    private final RuntimeDecode decoder;
    private final RuntimeExport exporter;
    private final Slot[] settings = {new Slot(0), new Slot(1), new Slot(0), new Slot(1)};
    private PopupWindow optionPopup;
    private ViewGroup waveform;
    private LinearLayout busDisplay;
    private RuntimeAnnotations annotations;
    private final JSONObject[] selectedPackets = new JSONObject[4];
    private final Map<String, View> tableRows = new HashMap<>();
    private final Map<Integer, Button> jumpButtons = new HashMap<>();
    private ScrollView eventScroll;
    private JSONArray jumpHistory = new JSONArray();
    private String displayed = "";
    private final PopupWindow popup;
    private final View root;
    private final List<?> params;
    private final int typeViewId;
    private final Map<Integer, String> labels = new HashMap<>();
    private final Map<TextView, ButtonHook> buttons = new IdentityHashMap<>();
    private final Map<Object, ItemHook> items = new IdentityHashMap<>();
    private final Map<Object, Panel> panels = new IdentityHashMap<>();
    private final List<AddedChoice> choices = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private boolean active;
    private boolean observing;
    private ViewTreeObserver observedTree;
    private boolean attachListener;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final AtomicBoolean refreshPending=new AtomicBoolean();
    private final Runnable refreshTask=this::refreshFromWorker;
    private volatile long refreshEnqueuedAt;
    private long refreshCount,maxRefreshMillis,maxRefreshQueueMillis;

    private RuntimeMenu(String token, boolean decoderOnly, String cacheDir) throws Exception {
        this.token = token;
        capture = new RuntimeCapture(token, () -> new Handler(Looper.getMainLooper()).post(() -> {
            if (active) for (Panel panel : panels.values()) panel.refresh();
        }));
        decoder = new RuntimeDecode(this::requestRefresh);
        selfTest = RuntimeExtension.selfTest();
        Object manager = call(type("com.rigol.scope.utilities.PopupViewManager"), "getInstance");
        popup = (PopupWindow) call(manager, "get", type("com.rigol.scope.views.decode.DecodeNewPopupView"));
        root = popup.getContentView();
        params = (List<?>) field(popup, "params");
        if (params.size() != 4) throw new IllegalStateException("Expected four Decode slots");
        typeViewId = root.getResources().getIdentifier("decode_type_value", "id", "com.rigol.scope");
        int arrayId = root.getResources().getIdentifier("msg_decode_type1", "array", "com.rigol.scope");
        for (Object item : (List<?>) call(type("com.rigol.scope.utilities.ViewUtil"), "getList", arrayId)) {
            labels.put((Integer) call(item, "getValue"), (String) call(item, "getStr"));
        }
        active = true;
        exporter = new RuntimeExport(token,cacheDir,()->{if(active){for(Panel panel:panels.values())panel.refresh();refreshDisplay();}});
        if (!decoderOnly) {
            try {
                Object activity = call(type("com.blankj.utilcode.util.ActivityUtils"), "getTopActivity");
                View plot = (View) field(call(activity, "getBinding"), "waveform");
                waveform = (ViewGroup) call(activity, "findViewById", android.R.id.content);
                busDisplay = new LinearLayout(root.getContext()); busDisplay.setOrientation(LinearLayout.VERTICAL);
                busDisplay.setPadding(8, 3, 8, 3); busDisplay.setBackgroundColor(0xe51d272d);
                FrameLayout.LayoutParams displayLayout = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
                int[] plotXY = new int[2], hostXY = new int[2]; plot.getLocationOnScreen(plotXY); waveform.getLocationOnScreen(hostXY);
                displayLayout.leftMargin = plotXY[0] - hostXY[0] + 65;
                displayLayout.rightMargin = waveform.getWidth() - displayLayout.leftMargin - plot.getWidth() + 85;
                displayLayout.bottomMargin = waveform.getHeight() - (plotXY[1] - hostXY[1] + plot.getHeight()) + 82;
                waveform.addView(busDisplay, displayLayout); busDisplay.setVisibility(View.GONE);
                annotations = new RuntimeAnnotations(waveform, decoder, new RuntimeAnnotations.Source() {
                    public boolean enabled(int slot) { return active && extension.isSelected(slot+1) && settings[slot].on && settings[slot].label; }
                    public int channel(int slot) { return settings[slot].source; }
                    public JSONObject selection(int slot) { return selectedPackets[slot]; }
                });
                scan(root);
                root.addOnAttachStateChangeListener(this);
                attachListener = true;
                if (root.isAttachedToWindow()) watchTree();
            } catch (Exception error) {
                close();
                throw error;
            }
        }
        event("USB_PD_DECODER_LOADED", "selfTest", selfTest, "javaMethodHooks", 0,
                "decoderOnly", decoderOnly);
    }

    public static String install(String token, boolean decoderOnly, String cacheDir) throws Exception {
        return main(() -> {
            if (current != null) throw new IllegalStateException("Already installed");
            RuntimeMenu candidate = new RuntimeMenu(token, decoderOnly, cacheDir);
            current = candidate;
            return candidate.snapshot().toString();
        });
    }

    public static String open(int slot) throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            if (slot < 1 || slot > 4) throw new IllegalArgumentException("Decode1-4 only");
            Object manager = call(type("com.rigol.scope.utilities.PopupViewManager"), "getInstance");
            call(manager, "show", menu.popup.getClass());
            call(menu.popup, "setCurrentItem", slot - 1);
            return json("showing", menu.popup.isShowing(), "slot", slot).toString();
        });
    }

    public static String choices() throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            menu.scan(menu.root);
            ButtonHook button = menu.visibleButton();
            button.view.performClick();
            JSONArray result = new JSONArray();
            List<?> values = (List<?>) field(button.owner, "mappingObjects");
            for (int i = 0; i < values.size(); i++) {
                Object value = values.get(i);
                result.put(json("index", i, "value", call(value, "getValue"), "label", call(value, "getStr")));
            }
            return result.toString();
        });
    }

    public static String clickChoice(String label) throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            PopupWindow spinner = (PopupWindow) field(menu.visibleButton().owner, "popupSpinner");
            if (spinner == null || !spinner.isShowing()) throw new IllegalStateException("Choice popup closed");
            View view = findText(spinner.getContentView(), label);
            if (view == null) throw new IllegalArgumentException("Visible choice not found: " + label);
            while (!view.isClickable() && view.getParent() instanceof View) view = (View) view.getParent();
            if (!view.performClick()) throw new IllegalStateException("Click rejected");
            return json("clicked", true, "label", label).toString();
        });
    }

    public static String status() throws Exception {
        return main(() -> current == null ? json("installed", false).toString() : current.snapshot().toString());
    }
    /** Small UI round trip for load monitoring; never traverses packet history. */
    public static String health()throws Exception {
        long sent=android.os.SystemClock.uptimeMillis();
        return main(()->{
            RuntimeMenu menu=require();JSONArray logs=new JSONArray();
            for(int i=0;i<4;i++){
                PacketHistory.Snapshot h=menu.decoder.history(menu.settings[i].source);
                logs.put(json("slot",i+1,"channel",h.channel,"packets",h.packets,"records",h.records,"full",h.full));
            }
            JSONObject decode = menu.decoder.report();
            return json("pid",android.os.Process.myPid(),"uiQueueMillis",android.os.SystemClock.uptimeMillis()-sent,
                    "refreshCount",menu.refreshCount,"maxRefreshMillis",menu.maxRefreshMillis,"maxRefreshQueueMillis",menu.maxRefreshQueueMillis,
                    "logs",logs,"errors",new JSONArray(menu.errors),"decodeError",decode.optString("error"),
                    "replayAliases",decode.optInt("replayAliases"),"lastReplay",decode.optJSONObject("lastReplay"),"export",menu.exporter.snapshot()).toString();
        });
    }
    private void requestRefresh() {
        if(refreshPending.compareAndSet(false,true)){
            refreshEnqueuedAt=android.os.SystemClock.uptimeMillis();ui.post(refreshTask);
        }
    }
    private void refreshFromWorker() {
        long began=android.os.SystemClock.uptimeMillis();
        try {
            maxRefreshQueueMillis=Math.max(maxRefreshQueueMillis,began-refreshEnqueuedAt);
            if(active){for(Panel panel:panels.values())panel.refresh();refreshDisplay();}
        }finally {
            maxRefreshMillis=Math.max(maxRefreshMillis,android.os.SystemClock.uptimeMillis()-began);refreshCount++;
            refreshPending.set(false);
        }
    }

    public static String cleanup() throws Exception {
        if (current != null) { current.exporter.shutdown(); current.decoder.shutdown(); current.capture.shutdown(); }
        return main(() -> {
            if (current == null) return json("removed", true, "listeners", 0).toString();
            RuntimeMenu menu = current;
            menu.close();
            current = null;
            return json("removed", true, "listeners", menu.buttons.size() + menu.items.size(),
                    "panels", menu.panels.size(), "observer", menu.observing, "errors", new JSONArray(menu.errors),
                    "captureReport", menu.capture.report(), "decodeReport", menu.decoder.report(), "annotationsRemoved", menu.annotations==null,
                    "tableRowsRemoved",menu.tableRows.isEmpty(),"jumpHistory",menu.jumpHistory,"export",menu.exporter.snapshot()).toString();
        });
    }

    public static String capturePhase() { return current == null ? "" : !current.decoder.phase().isEmpty() ? current.decoder.phase() : current.capture.phase(); }
    public static void acceptCapture(String value) { if (current != null) { if (!current.decoder.phase().isEmpty()) current.decoder.accept(value); else current.capture.accept(value); } }
    public static void observeRecords(String value) throws Exception { if(current!=null)current.decoder.observe(value); }
    public static String captureReport() throws Exception { return require().capture.report().toString(); }
    public static String live() throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            if (menu.capture.busy()) throw new IllegalStateException("Capture already running");
            for (Panel panel : menu.panels.values()) if (panel.container.isShown()) {
                menu.capture.startLive(panel.slot); return json("started", true, "mode", "continuous").toString();
            }
            throw new IllegalStateException("Select USB PD first");
        });
    }
    public static String stopLive() throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            for (Panel panel : menu.panels.values()) if (panel.container.isShown() && menu.capture.live()) {
                menu.capture.requestStop(); return json("stopping", true).toString();
            }
            throw new IllegalStateException("Live capture not visible/running");
        });
    }
    public static String capture(int seconds, int channel) throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            menu.capture.configure(seconds, channel);
            for (Panel panel : menu.panels.values()) if (panel.container.isShown()) {
                if (menu.capture.busy()) throw new IllegalStateException("Capture already running");
                menu.capture.start(panel.slot); return json("started", true, "slot", panel.slot).toString();
            }
            throw new IllegalStateException("Select USB PD first");
        });
    }

    /** Exercise the actual controls, including CompoundButton.performClick(). */
    public static String control(String name) throws Exception {
        return main(() -> {
            RuntimeMenu menu = require(); menu.scan(menu.root);
            Object binding = field(menu.visibleButton().owner, "binding"); Panel panel = menu.panels.get(binding);
            if (panel == null) throw new IllegalStateException("Select USB PD first");
            View view;
            if (name.equals("source")) view = panel.source;
            else {
                String fieldName = name.equals("on") ? "decodeOnOffValue" : name.equals("label") ? "decodeLabelValue"
                        : name.equals("table") ? "decodeEvtValue" : name.equals("format") ? "decodeFormatValue" : name.equals("jump") ? "decodeEvtJump"
                        : name.equals("export") ? "decodeEvtExport" : "";
                if (fieldName.isEmpty()) throw new IllegalArgumentException("Unknown control");
                view = (View) field(binding, fieldName);
            }
            if (!view.isEnabled() || !view.performClick()) throw new IllegalStateException("Control not available");
            return menu.snapshot().toString();
        });
    }
    public static String pick(String label) throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            if (menu.optionPopup == null || !menu.optionPopup.isShowing()) throw new IllegalStateException("Options closed");
            View view = findText(menu.optionPopup.getContentView(), label);
            if (view == null) throw new IllegalArgumentException("Missing option: " + label);
            while (!view.isClickable() && view.getParent() instanceof View) view = (View) view.getParent();
            if (!view.performClick()) throw new IllegalStateException("Option click rejected");
            return menu.snapshot().toString();
        });
    }
    public static String hide() throws Exception { return main(() -> { require().popup.dismiss(); return json("hidden", true).toString(); }); }
    public static String saveCsv() throws Exception {return main(()->{RuntimeMenu menu=require();menu.exporter.clickSave();return menu.snapshot().toString();});}
    public static String cancelExport() throws Exception {return main(()->{RuntimeMenu menu=require();menu.exporter.cancelDialog();return menu.snapshot().toString();});}
    public static String tableRow(int slot,int row) throws Exception {
        return main(() -> {
            RuntimeMenu menu=require();View view=menu.tableRows.get(slot+"/"+row);
            if(view==null || menu.popup.isShowing())throw new IllegalStateException("Close Decode menu and enable Event Table first");
            view.requestRectangleOnScreen(new Rect(0,0,view.getWidth(),view.getHeight()),true);
            if(!view.performClick())throw new IllegalStateException("Packet row click rejected");
            return menu.snapshot().toString();
        });
    }
    public static String tableJump(int slot) throws Exception {
        return main(() -> {
            RuntimeMenu menu=require();menu.refreshDisplay();Button button=menu.jumpButtons.get(slot);
            if(button==null)throw new IllegalStateException("Event Table is not visible");
            if(button.isEnabled())button.performClick();
            return menu.snapshot().toString();
        });
    }

    /** A second UI queue turn proves the cleanup Runnable has returned. */
    public static void barrier() throws Exception { main(() -> null); }

    @Override public boolean onPreDraw() {
        if (!active) return true;
        try { scan(root); } catch (Exception error) { record(error); }
        return true;
    }

    // PopupWindow dismissal/reopening replaces its ViewTreeObserver.
    @Override public void onViewAttachedToWindow(View view) { if (active) watchTree(); }
    @Override public void onViewDetachedFromWindow(View view) { unwatchTree(); }
    private void watchTree() {
        ViewTreeObserver next = root.getViewTreeObserver();
        if (observedTree == next && observing) return;
        unwatchTree();
        observedTree = next;
        observedTree.addOnPreDrawListener(this);
        observing = true;
    }
    private void unwatchTree() {
        if (observedTree != null && observedTree.isAlive()) observedTree.removeOnPreDrawListener(this);
        observedTree = null;
        observing = false;
    }

    private void scan(View view) throws Exception {
        if (view.getId() == typeViewId && view instanceof TextView) {
            TextView text = (TextView) view;
            Object info = field(text, "mListenerInfo");
            View.OnClickListener listener = info == null ? null : (View.OnClickListener) field(info, "mOnClickListener");
            ButtonHook button = buttons.get(text);
            if (!(listener instanceof RuntimeMenu.ButtonHook)) {
                Object owner = ownerOf(listener);
                if (owner != null) {
                    button = new ButtonHook(text, owner, listener);
                    buttons.put(text, button);
                    text.setOnClickListener(button);
                }
            }
            if (button != null) {
                Object binding = field(button.owner, "binding");
                Object param = call(binding, "getParam");
                int slot = slot(param);
                Panel panel = panels.get(binding);
                if (panel != null && (panel.slot != slot || !extension.isSelected(slot))) {
                    panel.restore(); panels.remove(binding);
                }
                if (extension.isSelected(slot)) showPanel(binding, param);
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) scan(group.getChildAt(i));
        }
    }

    private final class ButtonHook implements View.OnClickListener {
        final TextView view;
        final Object owner;
        final View.OnClickListener original;
        ButtonHook(TextView view, Object owner, View.OnClickListener original) {
            this.view = view; this.owner = owner; this.original = original;
        }
        @Override public void onClick(View clicked) {
            original.onClick(clicked);
            if (!active) return;
            try {
                @SuppressWarnings("unchecked") List<Object> list = (List<Object>) field(owner, "mappingObjects");
                Object choice = null;
                for (Object entry : list) if ((Integer) call(entry, "getValue") == PD_VALUE) choice = entry;
                if (choice == null) {
                    choice = type("com.rigol.scope.data.MappingObject").newInstance();
                    call(choice, "setValue", PD_VALUE); call(choice, "setStr", extension.label());
                    list.add(choice); choices.add(new AddedChoice(list, choice));
                }
                Object adapter = field(owner, "spinnerAdapter");
                call(adapter, "setItems", list); call(adapter, "notifyDataSetChanged");
                OnItemClickListener original = (OnItemClickListener) call(adapter, "getOnItemClickListener");
                if (!(original instanceof RuntimeMenu.ItemHook)) {
                    ItemHook hook = new ItemHook(owner, adapter, original);
                    items.put(adapter, hook); call(adapter, "setOnItemClickListener", hook);
                }
                // Sparrow copies its listener into each holder at creation time.
                // Recreate all holders so original rows also reach the wrapper.
                Object spinner = field(owner, "popupSpinner");
                Object recycler = field(field(spinner, "binding"), "recyclerView");
                if (extension.isSelected(slot(call(field(owner, "binding"), "getParam"))))
                    call(adapter, "setCurrentItem", list.indexOf(choice));
                call(recycler, "setAdapter", (Object) null);
                call(recycler, "setAdapter", adapter);
                event("USB_PD_MENU_LIST", "count", list.size());
            } catch (Exception error) { record(error); }
        }
    }

    private final class ItemHook implements OnItemClickListener {
        final Object owner, adapter;
        final OnItemClickListener original;
        ItemHook(Object owner, Object adapter, OnItemClickListener original) {
            this.owner = owner; this.adapter = adapter; this.original = original;
        }
        @Override public void onItemClick(View view, RecyclerView.ViewHolder holder, int position) {
            if (!active) return; // A queued old click cannot enter disposed script code.
            try {
                List<?> list = (List<?>) field(owner, "mappingObjects");
                Object choice = list.get(position), binding = field(owner, "binding"), param = call(binding, "getParam");
                int value = (Integer) call(choice, "getValue"), slot = slot(param);
                if (value == PD_VALUE) {
                    if ((Boolean) call(param, "isOnOff")) {
                        Toast.makeText(root.getContext(), "Switch Decode off before selecting USB PD.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    extension.select(slot);
                    try { showPanel(binding, param); }
                    catch (Exception error) { extension.clear(slot); throw error; }
                    event("USB_PD_SELECTED", "slot", slot, "key", UsbPdBus.KEY, "captureConnected", true);
                    ((PopupWindow) field(owner, "popupSpinner")).dismiss();
                    return;
                }
                if (extension.isSelected(slot)) {
                    settings[slot - 1].on = false; updateInputs();
                    if (capture.busy()) capture.requestStop();
                    extension.clear(slot); restoreSlot(slot);
                    event("USB_PD_DESELECTED", "slot", slot);
                    if (value == nativeValue(param)) {
                        ((PopupWindow) field(owner, "popupSpinner")).dismiss();
                        return;
                    }
                }
                original.onItemClick(view, holder, position);
            } catch (Exception error) { record(error); }
        }
    }

    private static final class Slot {
        int source; String format = "Hex"; boolean on, label = true, table;
        Slot(int source) { this.source = source; }
    }
    private void updateInputs() {
        TreeSet<Integer> inputs = new TreeSet<>();
        for(int i=0;i<4;i++)if(!extension.isSelected(i+1)||!settings[i].on
                ||(selectedPackets[i]!=null && selectedPackets[i].optInt("channel",-1)!=settings[i].source))selectedPackets[i]=null;
        for (int i = 0; i < 4; i++) if (extension.isSelected(i + 1) && settings[i].on) inputs.add(settings[i].source);
        int[] channels = new int[inputs.size()]; int index = 0; for (int c : inputs) channels[index++] = c;
        decoder.channels(channels); refreshDisplay();
    }
    private interface Selection { void select(String value) throws Exception; }
    private void choose(View anchor, String[] labels, String selected, Selection action) throws Exception {
        if (optionPopup != null) optionPopup.dismiss();
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            Object value = type("com.rigol.scope.data.MappingObject").newInstance();
            call(value, "setValue", i); call(value, "setStr", labels[i]); values.add(value);
        }
        Object adapter = type("com.rigol.scope.adapters.SpinnerAdapter").getConstructor(android.content.Context.class, List.class, int.class)
                .newInstance(root.getContext(), values, 130);
        call(adapter, "setCurrentItem", java.util.Arrays.asList(labels).indexOf(selected));
        call(adapter, "setOnItemClickListener", (OnItemClickListener) (view, holder, position) -> {
            if (!active) return;
            try { action.select(labels[position]); optionPopup.dismiss(); for (Panel panel : panels.values()) panel.refresh(); refreshDisplay(); }
            catch (Exception error) { record(error); }
        });
        optionPopup = (PopupWindow) type("com.rigol.scope.views.spinner.PopupSpinner").newInstance();
        call(optionPopup, "setAdapter", adapter);
        View activityAnchor = (View) field(visibleButton().owner, "anchorview");
        call(optionPopup, "showAsDropDown", activityAnchor, anchor, 0, 5, Gravity.START);
    }

    private final class Panel {
        final Object binding;
        final int slot, visibility;
        final View bus;
        final LinearLayout container;
        final TextView label, result, source;
        final Slot state;
        final Map<View, Boolean> enabled = new IdentityHashMap<>();
        final Map<View, View.OnClickListener> listeners = new IdentityHashMap<>();
        final Map<CompoundButton, Boolean> checked = new IdentityHashMap<>();
        final Map<CompoundButton, Boolean> appliedSwitches = new IdentityHashMap<>();
        final Map<TextView, String> texts = new IdentityHashMap<>();
        Panel(Object binding, Object param) throws Exception {
            this.binding = binding; slot = slot(param); state = settings[slot - 1];
            bus = (View) field(binding, "decodeBusTypeView"); visibility = bus.getVisibility();
            container = new LinearLayout(bus.getContext()); container.setOrientation(LinearLayout.VERTICAL);
            container.setPadding(22, 8, 22, 6); container.setBackgroundColor(Color.rgb(41, 46, 49));
            LinearLayout header = new LinearLayout(bus.getContext());
            TextView caption = new TextView(bus.getContext()); caption.setText("CC Input"); caption.setTextColor(Color.WHITE); caption.setTextSize(14); caption.setGravity(Gravity.CENTER_VERTICAL);
            header.addView(caption, new LinearLayout.LayoutParams(90, 42));
            source = new TextView(bus.getContext()); source.setTextSize(14); source.setTextColor(Color.WHITE); source.setGravity(Gravity.CENTER);
            TextView template = (TextView) field(binding, "decodeFormatValue");
            if (template.getBackground() != null) source.setBackground(template.getBackground().getConstantState().newDrawable());
            source.setOnClickListener(v -> {
                try {
                    String[] labels = new String[16]; for (int i = 0; i < 16; i++) labels[i] = "D" + i;
                    choose(source, labels, "D" + state.source, value -> { state.source = Integer.parseInt(value.substring(1)); updateInputs(); });
                } catch (Exception error) { record(error); }
            });
            header.addView(source, new LinearLayout.LayoutParams(110, 42));
            label = new TextView(bus.getContext()); label.setTextColor(Color.WHITE); label.setTextSize(14);
            label.setGravity(Gravity.CENTER); header.addView(label,new LinearLayout.LayoutParams(0,42,1));
            container.addView(header);
            result = new TextView(bus.getContext()); result.setTextColor(Color.WHITE); result.setTextSize(13);
            result.setPadding(0, 12, 0, 0); container.addView(result, new LinearLayout.LayoutParams(-1, -2));
            Object old = bus.getLayoutParams();
            ViewGroup.LayoutParams layout = (ViewGroup.LayoutParams) old.getClass().getConstructor(old.getClass()).newInstance(old);
            layout.height = 175;
            for (String name : new String[]{"decodeOnOffValue","decodeLabelValue","decodeEvtValue","decodeCopyTrig",
                    "decodeEvtExport","decodeEvtJump","decodeFormatValue","decodeEvtFormatValue","decodeEvtViewValue"}) {
                View view = (View) field(binding, name); enabled.put(view, view.isEnabled());
                Object info = field(view, "mListenerInfo");
                listeners.put(view, info == null ? null : (View.OnClickListener) field(info, "mOnClickListener"));
                if (view instanceof CompoundButton) checked.put((CompoundButton) view, ((CompoundButton) view).isChecked());
                else if (view instanceof TextView) texts.put((TextView) view, ((TextView) view).getText().toString());
                view.setOnClickListener(v -> {
                    if (!active) return;
                    try {
                        if (name.equals("decodeOnOffValue")) { state.on = ((CompoundButton) v).isChecked(); updateInputs(); }
                        else if (name.equals("decodeLabelValue")) state.label = ((CompoundButton) v).isChecked();
                        else if (name.equals("decodeEvtValue")) state.table = ((CompoundButton) v).isChecked();
                        else if (name.equals("decodeEvtJump")) jumpToPacket(slot);
                        else if (name.equals("decodeEvtExport")) exportPackets(slot);
                        else if (name.equals("decodeFormatValue")) choose(v, new String[]{"Hex", "Dec", "Bin", "ASCII"}, state.format, value -> state.format = value);
                        refresh(); refreshDisplay();
                    } catch (Exception error) { record(error); }
                });
            }
            ((ViewGroup) bus.getParent()).addView(container, layout);
            refresh();
        }
        void refresh() {
            try {
                setText(source, "D" + state.source + "  ▾");
                JSONObject data = decoder.latest(state.source), report = decoder.report();
                setText(label, !state.on ? "Bus Status OFF" : decodeStatus(state.source, "\n"));
                String detail = "Input threshold: Logic / POD" + (state.source / 8 + 1) + "\nUses the current acquisition; RUN / STOP stays under front-panel control.";
                if (data != null) detail += String.format(Locale.US, "\nD%d   %.3f MSa/s   %,d samples   %,d edges\nRecord %s  |  %s", state.source,
                        1e-6 / data.optDouble("intervalSeconds"), data.optInt("samples"), data.optInt("edges"), data.optString("sampleTimeStamp"), report.optBoolean("running") ? "RUN" : "STOP");
                if (report.has("error")) detail += "\n" + report.optString("error");
                PacketHistory.Snapshot h=decoder.history(state.source);detail += "\nLog: "+h.packets+" packets / "+h.records+" records"+(h.full?" (FULL)":"");
                setText(result, detail);
                syncSwitch("decodeOnOffValue", state.on);
                syncSwitch("decodeLabelValue", state.label);
                syncSwitch("decodeEvtValue", state.table);
                setText((TextView) field(binding, "decodeFormatValue"), state.format);
            } catch (Exception error) { record(error); }
        }
        void syncSwitch(String name, boolean value) throws Exception {
            CompoundButton view = (CompoundButton) field(binding, name);
            if (!Boolean.valueOf(value).equals(appliedSwitches.get(view)) || view.isChecked() != value) {
                setSwitch(view, value); appliedSwitches.put(view, value);
            }
        }
        void apply() throws Exception {
            refresh();
            bus.setVisibility(View.INVISIBLE);
            setText((TextView) field(binding, "decodeTypeValue"), "USB PD");
            for (View view : enabled.keySet()) view.setEnabled(view == field(binding, "decodeOnOffValue") || view == field(binding, "decodeLabelValue")
                    || view == field(binding, "decodeEvtValue") || view == field(binding, "decodeFormatValue")
                    || (view == field(binding,"decodeEvtJump") && jumpUnavailable(slot).isEmpty())
                    || (view == field(binding,"decodeEvtExport") && exportAvailable(slot)));
        }
        void restore() throws Exception {
            source.setOnClickListener(null);
            if (optionPopup != null) optionPopup.dismiss();
            if (container.getParent() instanceof ViewGroup) ((ViewGroup) container.getParent()).removeView(container);
            bus.setVisibility(visibility);
            setText((TextView) field(binding, "decodeTypeValue"), nativeLabel(call(binding, "getParam")));
            for (Map.Entry<CompoundButton, Boolean> entry : checked.entrySet()) setSwitch(entry.getKey(), entry.getValue());
            for (Map.Entry<TextView, String> entry : texts.entrySet()) setText(entry.getKey(), entry.getValue());
            for (Map.Entry<View, View.OnClickListener> entry : listeners.entrySet()) entry.getKey().setOnClickListener(entry.getValue());
            for (Map.Entry<View, Boolean> entry : enabled.entrySet()) entry.getKey().setEnabled(entry.getValue());
        }
    }

    private static final class AddedChoice {
        final List<Object> list; final Object item;
        AddedChoice(List<Object> list, Object item) { this.list = list; this.item = item; }
    }
    private boolean exportAvailable(int slot) {
        try {Slot s=settings[slot-1];return active && extension.isSelected(slot) && s.on && s.table && !exporter.busy()
                && decoder.history(s.source).packets>0;}catch(Exception error){record(error);return false;}
    }
    private void exportPackets(int slot)throws Exception {
        if(!exportAvailable(slot))return;
        Slot s=settings[slot-1];PacketHistory.Snapshot history=decoder.history(s.source);
        popup.dismiss();exporter.beginHistory(slot,s.source,s.format,history);
    }
    private String jumpUnavailable(int slot) {
        try {
            JSONObject selected=selectedPackets[slot-1];Slot s=settings[slot-1];
            if(!active || !extension.isSelected(slot) || !s.on || !s.table) return "Enable USB PD and Event Table";
            if(selected==null || selected.optInt("channel",-1)!=s.source)return "Select a packet";
            Object horizontal=annotations==null?null:annotations.horizontal();
            boolean main=horizontal!=null && call(horizontal,"getTimeMode").toString().equals("Horizontal_YT") && !(Boolean)call(horizontal,"isZoom");
            JSONObject observed=decoder.observed(),ids=observed.optJSONObject("records");
            boolean running=observed.optBoolean("running",true) || (horizontal!=null && !call(horizontal,"getRunStop").toString().equals("Control_Stop"));
            return PacketNavigation.unavailable(selected.optString("recordId"),ids==null?null:ids.optString(""+s.source,null),running,
                    decoder.observationAge(),main,selected.getDouble("startSeconds"),selected.getDouble("endSeconds"));
        } catch(Exception error) {return "Waveform state unavailable";}
    }
    private void jumpToPacket(int slot) throws Exception {
        String reason=jumpUnavailable(slot);
        Object horizontal=annotations==null?null:annotations.horizontal();
        // Read the driver's current RUN state again at the click, before changing the view.
        if(reason.isEmpty() && !call(horizontal,"readRunStop").toString().equals("Control_Stop"))reason="Stop acquisition to jump";
        if(!reason.isEmpty()) {
            jumpHistory.put(json("slot",slot,"status","rejected","reason",reason));
            Toast.makeText(root.getContext(),reason,Toast.LENGTH_SHORT).show();return;
        }
        JSONObject selected=selectedPackets[slot-1];
        long target=PacketNavigation.centerFemtoseconds(selected.getDouble("startSeconds"),selected.getDouble("endSeconds"));
        long before=((Number)call(horizontal,"getMainOffset")).longValue(),scale=((Number)call(horizontal,"getMainScale")).longValue();
        call(horizontal,"saveMainOffset",target);
        // saveMainOffset posts to the driver asynchronously. An immediate readMainOffset
        // would overwrite the model with the old driver value and misalign its ruler.
        long accepted=((Number)call(horizontal,"getMainOffset")).longValue();
        JSONObject result=json("slot",slot,"status",accepted==target?"requested":"clamped","selection",selected,
                "offsetBeforeFemtoseconds",Long.toString(before),"targetFemtoseconds",Long.toString(target),
                "acceptedFemtoseconds",Long.toString(accepted),"scaleFemtoseconds",Long.toString(scale));
        jumpHistory.put(result);event("USB_PD_PACKET_JUMP","result",result);
        popup.dismiss();displayed="";refreshDisplay();
    }
    private void selectPacket(int slot,JSONObject record,int index) throws Exception {
        JSONObject frame=record.getJSONArray("frames").getJSONObject(index);
        selectedPackets[slot-1]=new JSONObject(frame.toString()).put("recordId",record.getString("sampleTimeStamp"))
                .put("intervalSeconds",record.getDouble("intervalSeconds")).put("row",index);
        displayed="";refreshDisplay();
    }
    private TextView tableText(String value,int color) {
        TextView text=new TextView(root.getContext());text.setTextColor(color);text.setTextSize(12);
        text.setTypeface(android.graphics.Typeface.MONOSPACE);text.setText(value);return text;
    }
    /** Describe the current input and the retained table together, without hiding input faults. */
    private String decodeStatus(int channel,String separator) {
        JSONObject report=decoder.report(),latest=decoder.latest(channel),retained=decoder.packets(channel);
        JSONArray frames=latest==null?null:latest.optJSONArray("frames");
        int count=frames==null?0:frames.length();
        boolean error=report.has("error"),normal=false;
        String current;
        if(error)current="Decode error";
        else if(latest==null)current="Waiting for input record";
        else {
            double interval=latest.optDouble("intervalSeconds");
            normal=latest.optInt("samples")>0 && interval>0 && Double.isFinite(interval) && 1/interval>=3000000;
            if(!normal)current=latest.optString("status");
            else if(count>0)current=count+" packets / "+latest.optInt("validFrames")+" CRC OK";
            else if(!report.optBoolean("running"))current="Stopped: no PD packets in view";
            else current=latest.optInt("edges")==0?"Waiting for traffic":"No PD packets decoded in this view";
        }
        JSONArray saved=retained==null?null:retained.optJSONArray("frames");
        int savedCount=saved==null?0:saved.length();
        boolean same=latest!=null && retained!=null && latest.optString("sampleTimeStamp").equals(retained.optString("sampleTimeStamp"));
        String accumulated="";
        if(!separator.equals("\n")){PacketHistory.Snapshot h=decoder.history(channel);accumulated=separator+"Log: "+h.packets+" / "+h.records+" records"+(h.full?" FULL":"");}
        if(savedCount>0 && (error || !same || savedCount>count))
            return current+separator+(same?"Record retains ":"Last ")+savedCount+" packets"+(same?"":" retained")
                    +"; "+retained.optInt("validFrames")+" CRC OK"+accumulated;
        if(normal && count==0 && savedCount==0)return current+separator+"No packets captured yet"+accumulated;
        return current+accumulated;
    }
    private void refreshDisplay() {
        if (busDisplay == null) return;
        try {
            StringBuilder key = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                Slot s = settings[i]; key.append(extension.isSelected(i + 1)).append(s.on).append(s.label).append(s.table).append(s.source).append(s.format);
                JSONObject latest = decoder.latest(s.source), packets = decoder.packets(s.source);
                key.append(decodeStatus(s.source, " | "));
                if (packets != null) key.append(packets.optString("sampleTimeStamp")).append(packets.optLong("displayRevision"))
                        .append(latest==null || !latest.optString("sampleTimeStamp").equals(packets.optString("sampleTimeStamp")));
                key.append(selectedPackets[i]).append(jumpUnavailable(i+1));
            }
            if (displayed.equals(key.toString())) return;
            displayed = key.toString();int scrollY=eventScroll==null?0:eventScroll.getScrollY();busDisplay.removeAllViews();
            tableRows.clear();jumpButtons.clear();
            LinearLayout table=new LinearLayout(root.getContext());table.setOrientation(LinearLayout.VERTICAL);
            int[] colors = {Color.rgb(255, 80, 80), Color.CYAN, Color.rgb(190, 120, 255), Color.rgb(255, 190, 80)};
            for (int i = 0; i < 4; i++) {
                Slot s = settings[i]; if (!extension.isSelected(i + 1) || !s.on) continue;
                JSONObject latest = decoder.latest(s.source), record = decoder.packets(s.source);
                if (s.table) {
                    TextView line = new TextView(root.getContext()); line.setTextSize(13); line.setTextColor(colors[i]); line.setMaxLines(1);
                    line.setText("Decode" + (i + 1) + "  USB PD  D" + s.source + "  |  " + decodeStatus(s.source, " | "));
                    busDisplay.addView(line, new LinearLayout.LayoutParams(-1, 24));
                }
                if (s.table) {
                    final int slot=i+1;String reason=jumpUnavailable(slot);
                    LinearLayout header=new LinearLayout(root.getContext());header.setGravity(Gravity.CENTER_VERTICAL);
                    Button jump=new Button(root.getContext());jump.setText("Jump");jump.setTextSize(13);jump.setEnabled(reason.isEmpty());
                    jump.setOnClickListener(v->{if(active)try{jumpToPacket(slot);}catch(Exception error){record(error);}});
                    jumpButtons.put(slot,jump);header.addView(jump,new LinearLayout.LayoutParams(90,40));
                    header.addView(tableText("Decode"+slot+" D"+s.source+"  "+(reason.isEmpty()?"Selected packet -> center":reason),Color.WHITE));
                    busDisplay.addView(header);
                    if (record == null) { table.addView(tableText("No packet record",Color.LTGRAY)); continue; }
                    boolean held=latest!=null && !latest.getString("sampleTimeStamp").equals(record.getString("sampleTimeStamp"));
                    table.addView(tableText("Decode"+slot+" D"+s.source+(held?" (held)":"")+"  Time / SOP / Message / CRC / Data ("+s.format+")",colors[i]));
                    JSONArray frames = record.getJSONArray("frames");
                    for (int j = 0; j < Math.min(60, frames.length()); j++) {
                        JSONObject f = frames.getJSONObject(j);
                        final int index=j;final JSONObject rowRecord=record;
                        TextView row=tableText(String.format(Locale.US,"%+12.3f us  %-5s  %-16s %-5s %s",f.getDouble("startSeconds")*1e6,
                                f.getString("address"),f.getString("message"),f.getString("status"),formatBytes(f.getString("wireHex"),s.format)),Color.WHITE);
                        JSONObject selection=selectedPackets[i];boolean selected=selection!=null && selection.optString("recordId").equals(record.getString("sampleTimeStamp")) && selection.optInt("row",-1)==j;
                        row.setBackgroundColor(selected?0xff4d502e:0x001d272d);row.setPadding(3,5,3,5);row.setMinHeight(32);row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setOnClickListener(v->{if(active)try{selectPacket(slot,rowRecord,index);}catch(Exception error){record(error);}});
                        tableRows.put(slot+"/"+j,row);table.addView(row,new LinearLayout.LayoutParams(-1,32));
                    }
                    if (frames.length() > 60) table.addView(tableText("Showing first 60 packets",Color.LTGRAY));
                }
            }
            if (table.getChildCount() > 0) {
                eventScroll = new ScrollView(root.getContext());
                android.widget.HorizontalScrollView horizontal = new android.widget.HorizontalScrollView(root.getContext());
                horizontal.addView(table);eventScroll.addView(horizontal);busDisplay.addView(eventScroll,new LinearLayout.LayoutParams(-1,150));
                ScrollView scroll=eventScroll;scroll.post(()->{if(active && scroll==eventScroll)scroll.scrollTo(0,scrollY);});
            }
            busDisplay.setVisibility(busDisplay.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        } catch (Exception error) { record(error); }
    }
    private static String formatBytes(String hex, String format) {
        return PacketCsv.formatBytes(hex,format);
    }
    private void showPanel(Object binding, Object param) throws Exception {
        Panel panel = panels.get(binding);
        if (panel == null) { panel = new Panel(binding, param); panels.put(binding, panel); }
        panel.apply();
    }
    private void restoreSlot(int slot) throws Exception {
        Iterator<Panel> iterator = panels.values().iterator();
        while (iterator.hasNext()) { Panel p = iterator.next(); if (p.slot == slot) { p.restore(); iterator.remove(); } }
    }
    private void close() throws Exception {
        active = false;
        ui.removeCallbacks(refreshTask);refreshPending.set(false);
        exporter.close();
        tableRows.clear();jumpButtons.clear();eventScroll=null;
        java.util.Arrays.fill(selectedPackets,null);
        if(annotations!=null){annotations.close();annotations=null;}
        if (optionPopup != null) { optionPopup.dismiss(); optionPopup = null; }
        if (busDisplay != null) { waveform.removeView(busDisplay); busDisplay = null; }
        if (attachListener) { root.removeOnAttachStateChangeListener(this); attachListener = false; }
        unwatchTree();
        for (ItemHook hook : items.values()) {
            PopupWindow spinner = (PopupWindow) field(hook.owner, "popupSpinner");
            if (spinner != null && spinner.isShowing()) spinner.dismiss();
            if (call(hook.adapter, "getOnItemClickListener") == hook)
                call(hook.adapter, "setOnItemClickListener", hook.original);
        }
        for (int i = 1; i <= 4; i++) extension.clear(i);
        for (Panel panel : panels.values()) panel.restore();
        for (ButtonHook button : buttons.values()) {
            Object info = field(button.view, "mListenerInfo");
            if (info != null && field(info, "mOnClickListener") == button) button.view.setOnClickListener(button.original);
            setText(button.view, nativeLabel(call(field(button.owner, "binding"), "getParam")));
        }
        for (AddedChoice choice : choices) choice.list.remove(choice.item);
        panels.clear(); buttons.clear(); items.clear(); choices.clear();
        event("USB_PD_MENU_REMOVED", "listeners", 0, "observer", false);
    }
    private JSONObject snapshot() throws Exception {
        JSONArray slots = new JSONArray(), views = new JSONArray();
        for (int i = 0; i < params.size(); i++) slots.put(json("slot", i + 1, "selected", extension.isSelected(i + 1),
                "stockType", call(params.get(i), "getType").toString(), "stockOn", call(params.get(i), "isOnOff"),
                "usbPdOn", settings[i].on, "source", settings[i].source, "format", settings[i].format,
                "label", settings[i].label, "eventTable", settings[i].table));
        collectViews(root, views);
        for (ItemHook item : items.values()) {
            PopupWindow spinner = (PopupWindow) field(item.owner, "popupSpinner");
            if (spinner != null && spinner.isShowing()) { collectViews(spinner.getContentView(), views); break; }
        }
        if (optionPopup != null && optionPopup.isShowing()) collectViews(optionPopup.getContentView(), views);
        if (exporter.popup()!=null && exporter.popup().isShowing())collectViews(exporter.popup().getContentView(),views);
        if (busDisplay != null && !popup.isShowing()) collectViews(busDisplay, views);
        return json("installed", active, "pid", android.os.Process.myPid(), "selfTest", selfTest,
                "slots", slots, "views", views, "errors", new JSONArray(errors), "javaMethodHooks", 0,
                "listeners", buttons.size() + items.size(), "observer", observing,
                "capturePhase", capture.phase(), "captureBusy", capture.busy(), "captureReport", capture.report(),
                "decodeReport", decoder.report(), "busDisplayVisible", busDisplay != null && busDisplay.getVisibility() == View.VISIBLE,
                "annotations", annotations==null?new JSONObject():annotations.snapshot(),"navigation",navigation(),"export",exporter.snapshot());
    }
    private JSONObject navigation() throws Exception {
        JSONArray result=new JSONArray();
        for(int i=0;i<4;i++)result.put(json("slot",i+1,"selection",selectedPackets[i],"unavailable",jumpUnavailable(i+1),
                "jumpEnabled",jumpButtons.containsKey(i+1)&&jumpButtons.get(i+1).isEnabled()));
        return json("slots",result,"history",jumpHistory);
    }
    private int slot(Object param) throws Exception {
        Object id = call(param, "getServiceId");
        for (int i = 0; i < params.size(); i++) if (id.equals(call(params.get(i), "getServiceId"))) return i + 1;
        throw new IllegalArgumentException("Unknown Decode parameter");
    }
    private int nativeValue(Object param) throws Exception { return (Integer) field(call(param, "getType"), "value1"); }
    private String nativeLabel(Object param) throws Exception { return labels.get(nativeValue(param)); }
    private ButtonHook visibleButton() throws Exception {
        for (ButtonHook button : buttons.values()) if (button.view.isAttachedToWindow()
                && button.view.isShown() && button.view.getGlobalVisibleRect(new Rect())) return button;
        throw new IllegalStateException("No visible Decode page");
    }
    private static Object ownerOf(Object listener) throws Exception {
        if (listener == null) return null;
        for (Field f : listener.getClass().getDeclaredFields()) {
            if (f.getType().getName().equals("com.rigol.scope.views.decode.DecodeRecyclerView")) {
                f.setAccessible(true); return f.get(listener);
            }
        }
        return null;
    }
    private void record(Exception error) {
        Throwable cause = error; while (cause.getCause() != null) cause = cause.getCause();
        String message = cause.toString();
        Log.e("MHO984_USB_PD", message, error);
        if (!errors.contains(message)) { errors.add(message); event("USB_PD_ERROR", "message", message); }
    }
    private void event(String event, Object... values) {
        try {
            JSONObject data = json(values).put("event", event).put("token", token).put("pid", android.os.Process.myPid());
            Log.i("MHO984_USB_PD", data.toString());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static RuntimeMenu require() { if (current == null) throw new IllegalStateException("Not installed"); return current; }
    private static void setText(TextView view, String text) { if (!String.valueOf(view.getText()).equals(text)) view.setText(text); }
    private static void setSwitch(CompoundButton view, boolean checked) throws Exception {
        if (view.isChecked() != checked) view.setChecked(checked);
        // Sparrow's TextTrackDrawable stores selection separately from CompoundButton.
        call(call(view, "getTrackDrawable"), "setSwitchChecked", checked);
        view.jumpDrawablesToCurrentState();
    }
    static Class<?> type(String name) throws ClassNotFoundException { return Class.forName(name, true, RuntimeMenu.class.getClassLoader()); }
    static Object field(Object object, String name) throws Exception {
        for (Class<?> c = object.getClass(); c != null; c = c.getSuperclass()) {
            try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f.get(object); }
            catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }
    static Object call(Object object, String name, Object... args) throws Exception {
        Class<?> klass = object instanceof Class ? (Class<?>) object : object.getClass();
        for (Method method : klass.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterTypes().length != args.length) continue;
            Class<?>[] types = method.getParameterTypes(); boolean matches = true;
            for (int i = 0; i < args.length; i++) {
                Class<?> t = types[i]; if (t == int.class) t = Integer.class; if (t == boolean.class) t = Boolean.class; if (t == long.class) t = Long.class;
                if (args[i] != null && !t.isInstance(args[i])) matches = false;
            }
            if (matches) { method.setAccessible(true); return method.invoke(object instanceof Class ? null : object, args); }
        }
        throw new NoSuchMethodException(klass.getName() + "." + name);
    }
    private static <T> T main(Callable<T> work) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return work.call();
        CountDownLatch done = new CountDownLatch(1);
        Object[] value = new Object[1]; Exception[] error = new Exception[1];
        new Handler(Looper.getMainLooper()).post(() -> {
            try { value[0] = work.call(); } catch (Exception e) { error[0] = e; } finally { done.countDown(); }
        });
        if (!done.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("UI task timed out");
        if (error[0] != null) throw error[0];
        @SuppressWarnings("unchecked") T answer = (T) value[0]; return answer;
    }
    private static JSONObject json(Object... args) throws Exception {
        JSONObject result = new JSONObject(); for (int i = 0; i < args.length; i += 2) result.put((String) args[i], args[i + 1]); return result;
    }
    private static View findText(View view, String text) {
        if (!view.isShown()) return null;
        if (view instanceof TextView && text.equals(((TextView) view).getText().toString())) return view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
            View found = findText(((ViewGroup) view).getChildAt(i), text); if (found != null) return found;
        }
        return null;
    }
    private static void collectViews(View view, JSONArray result) throws Exception {
        Rect bounds = new Rect(); if (!view.isShown() || !view.getGlobalVisibleRect(bounds)) return;
        if (view instanceof TextView && ((TextView) view).getText().length() > 0) result.put(json(
                "text", ((TextView) view).getText().toString(), "id", view.getId(), "enabled", view.isEnabled(),
                "bounds", new JSONArray(new int[]{bounds.left, bounds.top, bounds.width(), bounds.height()})));
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) collectViews(((ViewGroup) view).getChildAt(i), result);
    }
}
