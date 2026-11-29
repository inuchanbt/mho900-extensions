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

/** Ordinary Android listeners own the UI lifetime. No callback enters Frida. */
public final class RuntimeMenu implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private static final int PD_VALUE = 984;
    private static RuntimeMenu current;
    private final String token, selfTest;
    private final RuntimeExtension extension = new RuntimeExtension();
    private final RuntimeCapture capture;
    private final RuntimeDecode decoder;
    private final Slot[] settings = {new Slot(0), new Slot(1), new Slot(0), new Slot(1)};
    private PopupWindow optionPopup;
    private ViewGroup waveform;
    private LinearLayout busDisplay;
    private RuntimeAnnotations annotations;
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

    private RuntimeMenu(String token, boolean decoderOnly) throws Exception {
        this.token = token;
        capture = new RuntimeCapture(token, () -> new Handler(Looper.getMainLooper()).post(() -> {
            if (active) for (Panel panel : panels.values()) panel.refresh();
        }));
        decoder = new RuntimeDecode(() -> new Handler(Looper.getMainLooper()).post(() -> {
            if (active) { for (Panel panel : panels.values()) panel.refresh(); refreshDisplay(); }
        }));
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
                displayLayout.bottomMargin = waveform.getHeight() - (plotXY[1] - hostXY[1] + plot.getHeight()) + 24;
                waveform.addView(busDisplay, displayLayout); busDisplay.setVisibility(View.GONE);
                annotations = new RuntimeAnnotations(waveform, decoder, new RuntimeAnnotations.Source() {
                    public boolean enabled(int slot) { return active && extension.isSelected(slot+1) && settings[slot].on && settings[slot].label; }
                    public int channel(int slot) { return settings[slot].source; }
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

    public static String install(String token, boolean decoderOnly) throws Exception {
        return main(() -> {
            if (current != null) throw new IllegalStateException("Already installed");
            RuntimeMenu candidate = new RuntimeMenu(token, decoderOnly);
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

    public static String cleanup() throws Exception {
        if (current != null) { current.decoder.shutdown(); current.capture.shutdown(); }
        return main(() -> {
            if (current == null) return json("removed", true, "listeners", 0).toString();
            RuntimeMenu menu = current;
            menu.close();
            current = null;
            return json("removed", true, "listeners", menu.buttons.size() + menu.items.size(),
                    "panels", menu.panels.size(), "observer", menu.observing, "errors", new JSONArray(menu.errors),
                    "captureReport", menu.capture.report(), "decodeReport", menu.decoder.report(), "annotationsRemoved", menu.annotations==null).toString();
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
                        : name.equals("table") ? "decodeEvtValue" : name.equals("format") ? "decodeFormatValue" : "";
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
                setText(label, !state.on ? "Bus Status OFF" : report.has("error") ? "Decode error" : data == null ? "Waiting for input record..." : data.optString("status"));
                String detail = "Input threshold: Logic / POD" + (state.source / 8 + 1) + "\nUses the current acquisition; RUN / STOP stays under front-panel control.";
                if (data != null) detail += String.format(Locale.US, "\nD%d   %.3f MSa/s   %,d samples   %,d edges\nRecord %s  |  %s", state.source,
                        1e-6 / data.optDouble("intervalSeconds"), data.optInt("samples"), data.optInt("edges"), data.optString("sampleTimeStamp"), report.optBoolean("running") ? "RUN" : "STOP");
                if (report.has("error")) detail += "\n" + report.optString("error");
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
                    || view == field(binding, "decodeEvtValue") || view == field(binding, "decodeFormatValue"));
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
    private void refreshDisplay() {
        if (busDisplay == null) return;
        try {
            StringBuilder key = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                Slot s = settings[i]; key.append(extension.isSelected(i + 1)).append(s.on).append(s.label).append(s.table).append(s.source).append(s.format);
                JSONObject latest = decoder.latest(s.source), packets = decoder.packets(s.source);
                if (latest != null) key.append(latest.optString("sampleTimeStamp"));
                if (packets != null) key.append(packets.optString("sampleTimeStamp"));
            }
            if (displayed.equals(key.toString())) return;
            displayed = key.toString(); busDisplay.removeAllViews();
            StringBuilder table = new StringBuilder();
            int[] colors = {Color.rgb(255, 80, 80), Color.CYAN, Color.rgb(190, 120, 255), Color.rgb(255, 190, 80)};
            for (int i = 0; i < 4; i++) {
                Slot s = settings[i]; if (!extension.isSelected(i + 1) || !s.on) continue;
                JSONObject latest = decoder.latest(s.source), record = decoder.packets(s.source);
                if (s.table) {
                    TextView line = new TextView(root.getContext()); line.setTextSize(13); line.setTextColor(colors[i]); line.setMaxLines(1);
                    line.setText("Decode" + (i + 1) + "  USB PD  D" + s.source + "  |  " + (latest == null ? "Waiting for record" : latest.optString("status")));
                    busDisplay.addView(line, new LinearLayout.LayoutParams(-1, 24));
                }
                if (s.table) {
                    table.append("Decode").append(i + 1).append("  USB PD  D").append(s.source);
                    if (record == null) { table.append(" — no packet record\n"); continue; }
                    table.append("  |  Packet record ").append(record.getString("sampleTimeStamp"));
                    if (latest != null && !latest.getString("sampleTimeStamp").equals(record.getString("sampleTimeStamp"))) table.append(" (held)");
                    table.append("\nTime (trigger-relative)  SOP    Message          CRC   Data (").append(s.format).append(")\n");
                    JSONArray frames = record.getJSONArray("frames");
                    for (int j = 0; j < Math.min(60, frames.length()); j++) {
                        JSONObject f = frames.getJSONObject(j);
                        table.append(String.format(Locale.US, "%+12.3f us  %-5s  %-16s %-5s %s\n", f.getDouble("startSeconds") * 1e6,
                                f.getString("address"), f.getString("message"), f.getString("status"), formatBytes(f.getString("wireHex"), s.format)));
                    }
                    if (frames.length() > 60) table.append("Showing first 60 packets\n");
                }
            }
            if (table.length() > 0) {
                ScrollView scroll = new ScrollView(root.getContext());
                android.widget.HorizontalScrollView horizontal = new android.widget.HorizontalScrollView(root.getContext());
                TextView text = new TextView(root.getContext()); text.setTextColor(Color.WHITE); text.setTextSize(12);
                text.setTypeface(android.graphics.Typeface.MONOSPACE); text.setText(table.toString());
                horizontal.addView(text); scroll.addView(horizontal); busDisplay.addView(scroll, new LinearLayout.LayoutParams(-1, 150));
            }
            busDisplay.setVisibility(busDisplay.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        } catch (Exception error) { record(error); }
    }
    private static String formatBytes(String hex, String format) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i + 1 < hex.length(); i += 2) {
            int value = Integer.parseInt(hex.substring(i, i + 2), 16);
            if (format.equals("ASCII")) text.append(value >= 32 && value <= 126 ? (char) value : '.');
            else {
                if (text.length() > 0) text.append(' ');
                if (format.equals("Dec")) text.append(value);
                else if (format.equals("Bin")) text.append(String.format(Locale.US, "%8s", Integer.toBinaryString(value)).replace(' ', '0'));
                else text.append(hex.substring(i, i + 2).toUpperCase(Locale.US));
            }
        }
        return text.toString();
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
        if (busDisplay != null && !popup.isShowing()) collectViews(busDisplay, views);
        return json("installed", active, "pid", android.os.Process.myPid(), "selfTest", selfTest,
                "slots", slots, "views", views, "errors", new JSONArray(errors), "javaMethodHooks", 0,
                "listeners", buttons.size() + items.size(), "observer", observing,
                "capturePhase", capture.phase(), "captureBusy", capture.busy(), "captureReport", capture.report(),
                "decodeReport", decoder.report(), "busDisplayVisible", busDisplay != null && busDisplay.getVisibility() == View.VISIBLE,
                "annotations", annotations==null?new JSONObject():annotations.snapshot());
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
    private static Class<?> type(String name) throws ClassNotFoundException { return Class.forName(name, true, RuntimeMenu.class.getClassLoader()); }
    private static Object field(Object object, String name) throws Exception {
        for (Class<?> c = object.getClass(); c != null; c = c.getSuperclass()) {
            try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f.get(object); }
            catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }
    private static Object call(Object object, String name, Object... args) throws Exception {
        Class<?> klass = object instanceof Class ? (Class<?>) object : object.getClass();
        for (Method method : klass.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterTypes().length != args.length) continue;
            Class<?>[] types = method.getParameterTypes(); boolean matches = true;
            for (int i = 0; i < args.length; i++) {
                Class<?> t = types[i]; if (t == int.class) t = Integer.class; if (t == boolean.class) t = Boolean.class;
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
