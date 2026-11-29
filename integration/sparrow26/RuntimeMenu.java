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
        if (current != null) current.capture.shutdown();
        return main(() -> {
            if (current == null) return json("removed", true, "listeners", 0).toString();
            RuntimeMenu menu = current;
            menu.close();
            current = null;
            return json("removed", true, "listeners", menu.buttons.size() + menu.items.size(),
                    "panels", menu.panels.size(), "observer", menu.observing, "errors", new JSONArray(menu.errors),
                    "captureReport", menu.capture.report()).toString();
        });
    }

    public static String capturePhase() { return current == null ? "" : current.capture.phase(); }
    public static void acceptCapture(String value) { if (current != null) current.capture.accept(value); }
    public static String captureReport() throws Exception { return require().capture.report().toString(); }
    public static String live() throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            if (menu.capture.busy()) throw new IllegalStateException("Capture already running");
            for (Panel panel : menu.panels.values()) if (panel.container.isShown()) {
                panel.live.performClick(); return json("started", true, "mode", "continuous").toString();
            }
            throw new IllegalStateException("Select USB PD first");
        });
    }
    public static String stopLive() throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            for (Panel panel : menu.panels.values()) if (panel.container.isShown() && menu.capture.live()) {
                panel.live.performClick(); return json("stopping", true).toString();
            }
            throw new IllegalStateException("Live capture not visible/running");
        });
    }
    public static String capture(int seconds, int channel) throws Exception {
        return main(() -> {
            RuntimeMenu menu = require();
            menu.capture.configure(seconds, channel);
            for (Panel panel : menu.panels.values()) if (panel.container.isShown()) {
                if (!panel.take.isEnabled()) throw new IllegalStateException("Capture already running");
                panel.take.performClick(); return json("started", true, "slot", panel.slot).toString();
            }
            throw new IllegalStateException("Select USB PD first");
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

    private final class Panel {
        final Object binding;
        final int slot, visibility;
        final View bus;
        final LinearLayout container;
        final TextView label, result;
        final Button take, live;
        final Map<View, Boolean> enabled = new IdentityHashMap<>();
        Panel(Object binding, Object param) throws Exception {
            this.binding = binding; slot = slot(param);
            bus = (View) field(binding, "decodeBusTypeView"); visibility = bus.getVisibility();
            container = new LinearLayout(bus.getContext()); container.setOrientation(LinearLayout.VERTICAL);
            container.setPadding(10, 2, 10, 2); container.setBackgroundColor(Color.rgb(29, 39, 45));
            LinearLayout header = new LinearLayout(bus.getContext());
            take = new Button(bus.getContext()); take.setText("Capture CC"); take.setTextSize(14);
            take.setOnClickListener(v -> { capture.start(slot); refresh(); });
            header.addView(take,new LinearLayout.LayoutParams(155,48));
            live = new Button(bus.getContext()); live.setTextSize(14);
            live.setOnClickListener(v -> { if(capture.live())capture.requestStop();else capture.startLive(slot); refresh(); });
            header.addView(live,new LinearLayout.LayoutParams(140,48));
            label = new TextView(bus.getContext()); label.setTextColor(Color.WHITE); label.setTextSize(14);
            label.setGravity(17); header.addView(label,new LinearLayout.LayoutParams(0,48,1));
            container.addView(header);
            ScrollView scroll = new ScrollView(bus.getContext());
            result = new TextView(bus.getContext()); result.setTextColor(Color.WHITE); result.setTextSize(13);
            result.setTypeface(android.graphics.Typeface.MONOSPACE);
            scroll.addView(result); container.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
            refresh();
            Object old = bus.getLayoutParams();
            ViewGroup.LayoutParams layout = (ViewGroup.LayoutParams) old.getClass().getConstructor(old.getClass()).newInstance(old);
            layout.height = 220;
            for (String name : new String[]{"decodeOnOffValue","decodeLabelValue","decodeEvtValue","decodeCopyTrig",
                    "decodeEvtExport","decodeEvtJump","decodeFormatValue","decodeEvtFormatValue","decodeEvtViewValue"}) {
                View view = (View) field(binding, name); enabled.put(view, view.isEnabled());
            }
            ((ViewGroup) bus.getParent()).addView(container, layout);
        }
        void refresh() {
            setText(label,capture.message()); setText(result,capture.rows()); take.setEnabled(!capture.busy());
            setText(live,capture.stopping()?"Stopping...":capture.live()?"Stop Live":"Start Live");
            live.setEnabled(!capture.stopping() && (!capture.busy() || capture.live()));
        }
        void apply() throws Exception {
            refresh();
            bus.setVisibility(View.INVISIBLE);
            setText((TextView) field(binding, "decodeTypeValue"), "USB PD");
            for (View view : enabled.keySet()) view.setEnabled(false);
        }
        void restore() throws Exception {
            take.setOnClickListener(null);
            live.setOnClickListener(null);
            if (container.getParent() instanceof ViewGroup) ((ViewGroup) container.getParent()).removeView(container);
            bus.setVisibility(visibility);
            setText((TextView) field(binding, "decodeTypeValue"), nativeLabel(call(binding, "getParam")));
            for (Map.Entry<View, Boolean> entry : enabled.entrySet()) entry.getKey().setEnabled(entry.getValue());
        }
    }

    private static final class AddedChoice {
        final List<Object> list; final Object item;
        AddedChoice(List<Object> list, Object item) { this.list = list; this.item = item; }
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
                "stockType", call(params.get(i), "getType").toString(), "stockOn", call(params.get(i), "isOnOff")));
        collectViews(root, views);
        for (ItemHook item : items.values()) {
            PopupWindow spinner = (PopupWindow) field(item.owner, "popupSpinner");
            if (spinner != null && spinner.isShowing()) { collectViews(spinner.getContentView(), views); break; }
        }
        return json("installed", active, "pid", android.os.Process.myPid(), "selfTest", selfTest,
                "slots", slots, "views", views, "errors", new JSONArray(errors), "javaMethodHooks", 0,
                "listeners", buttons.size() + items.size(), "observer", observing,
                "capturePhase", capture.phase(), "captureBusy", capture.busy(), "captureReport", capture.report());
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
        String message = error.toString();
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
