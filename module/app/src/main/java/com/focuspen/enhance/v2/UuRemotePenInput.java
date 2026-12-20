package com.focuspen.enhance.v2;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Matrix;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Fixes captured pen mouse deltas as Android delivers them to UU. */
final class UuRemotePenInput {
    static final String PACKAGE = "com.netease.uuremote";
    private static final Set<Long> observedSources = new HashSet<>();
    private static boolean installed;
    private static boolean reported;
    private static boolean observingConfig;
    private static volatile boolean enabled;
    private static volatile boolean hidePen;
    private static long lastDiagAt;
    private static final Matrix[] rotations = { new Matrix(), rotation(90), rotation(180), rotation(270) };

    static synchronized void install(ClassLoader loader, String process) {
        if (installed) return;
        try {
            var activityThread = XposedHelpers.findClass("android.app.ActivityThread", loader);
            var applyTransform = XposedHelpers.findMethodExact(MotionEvent.class, "applyTransform", Matrix.class);
            cacheRawAccessors();
            try {
            XposedHelpers.findAndHookMethod("android.view.ViewRootImpl$WindowInputEventReceiver", loader,
                    "onInputEvent", InputEvent.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                    if (!(param.args[0] instanceof MotionEvent event)) return;
                    Context app = (Context)XposedHelpers.callStaticMethod(activityThread, "currentApplication");
                    if (app != null && !observingConfig) loadSetting(app);
                    int action = event.getActionMasked();
                    if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_HOVER_MOVE) return;
                    InputDevice device = event.getDevice();
                    int source = rawSource(event);
                    int tool = rawToolType(event);
                    boolean pen = isPen(device);
                    long key = ((long)event.getDeviceId() << 32) | (source & 0xffffffffL);
                    if (observedSources.add(key)) {
                        Log.i("FocusPenRemote", "UU Android input id=" + event.getDeviceId()
                                + " source=0x" + Integer.toHexString(source)
                                + " tool=" + tool + " pen=" + pen);
                    }
                    diagnose("view", event, action, source, tool, pen);
                    if (!enabled) return;
                    boolean stylusHover = action == MotionEvent.ACTION_HOVER_MOVE
                            && (source & InputDevice.SOURCE_STYLUS) != 0
                            && tool == MotionEvent.TOOL_TYPE_STYLUS;
                    if (!stylusHover) return;
                    DisplayManager manager = app == null ? null : app.getSystemService(DisplayManager.class);
                    Display display = manager == null ? null : manager.getDisplay(Display.DEFAULT_DISPLAY);
                    int rotation = display == null ? Surface.ROTATION_0 : display.getRotation();
                    if (rotation <= Surface.ROTATION_0 || rotation >= rotations.length) return;
                    Object root = XposedHelpers.getObjectField(param.thisObject, "this$0");
                    View view = (View)XposedHelpers.callMethod(root, "getView");
                    if (view == null || !view.hasPointerCapture()) return;
                    int width = view.getWidth(), height = view.getHeight();
                    if (width <= 0 || height <= 0) return;
                    event.transform(hoverRotation(rotation, width, height));
                    if (!reported) {
                        reported = true;
                        XposedBridge.log("FocusPen corrected UU Android pen input, rotation=" + rotation
                                + " source=0x" + Integer.toHexString(source));
                    }
                }
            });
            } catch (Throwable viewHookFailure) {
                Log.w("FocusPenRemote", "UU view input hook unavailable in " + process, viewHookFailure);
                XposedBridge.log("FocusPen UU view hook unavailable in " + process + ": " + viewHookFailure);
            }
            try {
            XposedHelpers.findAndHookMethod("M5.c", loader, "c", MotionEvent.class, new XC_MethodHook() {
                private static final String COPY = "focuspen.uu.relativeCopy";
                private boolean loggedCorrection;
                @Override protected void beforeHookedMethod(MethodHookParam param) throws ReflectiveOperationException {
                    MotionEvent event = (MotionEvent)param.args[0];
                    if (!event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) return;
                    int action = event.getActionMasked();
                    if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_HOVER_MOVE) return;
                    boolean pen = isPen(event.getDevice());
                    diagnose("relative", event, action, rawSource(event), rawToolType(event), pen);
                    if (!pen) return;
                    Context app = (Context)XposedHelpers.callStaticMethod(activityThread, "currentApplication");
                    if (app == null) return;
                    if (!observingConfig) loadSetting(app);
                    if (!enabled) return;
                    DisplayManager manager = app.getSystemService(DisplayManager.class);
                    Display display = manager == null ? null : manager.getDisplay(Display.DEFAULT_DISPLAY);
                    int rotation = display == null ? Surface.ROTATION_0 : display.getRotation();
                    if (rotation <= Surface.ROTATION_0 || rotation >= rotations.length) return;
                    MotionEvent copy = MotionEvent.obtain(event);
                    try {
                        // Temporarily use a source that allows coordinate transforms.
                        copy.setSource(InputDevice.SOURCE_TRACKBALL);
                        applyTransform.invoke(copy, rotations[rotation]);
                        copy.setSource(event.getSource());
                    } catch (ReflectiveOperationException | RuntimeException failure) {
                        copy.recycle();
                        throw failure;
                    }
                    param.setObjectExtra(COPY, copy);
                    param.args[0] = copy;
                    if (!loggedCorrection) {
                        loggedCorrection = true;
                        Log.i("FocusPenRemote", "Corrected pen movement in UU relative mouse handler");
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.getObjectExtra(COPY) instanceof MotionEvent copy) copy.recycle();
                }
            });
            } catch (Throwable relativeHookFailure) {
                Log.w("FocusPenRemote", "UU relative hook unavailable in " + process, relativeHookFailure);
                XposedBridge.log("FocusPen UU relative hook unavailable in " + process + ": " + relativeHookFailure);
            }
            installed = true;
            hookPenIdentity();
            XposedBridge.log("FocusPen UU Android input hook ready process=" + process);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Log.w("FocusPenRemote", "UU Android input hook unavailable in " + process, failure);
            XposedBridge.log("FocusPen UU install failed in " + process + ": " + failure);
        }
    }

    /** Throttled diagnostic: reveals which path carries UU's control events, whether the
     *  events still look like the pen, and what the display rotation is at that moment. */
    private static void diagnose(String path, MotionEvent event, int action, int source, int tool, boolean pen) {
        long now = System.currentTimeMillis();
        synchronized (UuRemotePenInput.class) {
            if (now - lastDiagAt < 2000) return;
            lastDiagAt = now;
        }
        int rotation = -1;
        try {
            Context app = (Context) XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", event.getClass().getClassLoader()),
                    "currentApplication");
            DisplayManager manager = app == null ? null : app.getSystemService(DisplayManager.class);
            Display display = manager == null ? null : manager.getDisplay(Display.DEFAULT_DISPLAY);
            rotation = display == null ? -1 : display.getRotation();
        } catch (Throwable ignored) { }
        Log.i("FocusPenRemote", "UU diag[" + path + "] action=" + action
                + " source=0x" + Integer.toHexString(source) + " tool=" + tool
                + " pen=" + pen + " axisFix=" + enabled + " hidePen=" + hidePen
                + " rotation=" + rotation);
    }

    private static boolean isPen(InputDevice device) {
        if (device == null) return false;
        try {
            String realName = (String) XposedBridge.invokeOriginalMethod(devNameMethod, device, new Object[0]);
            if ("Xiaomi Focus Pen Mouse".equals(realName)) return true;
            int realVendor = (Integer) XposedBridge.invokeOriginalMethod(devVendorMethod, device, new Object[0]);
            int realProduct = (Integer) XposedBridge.invokeOriginalMethod(devProductMethod, device, new Object[0]);
            return realVendor == 0x22 && realProduct == 0x4d80;
        } catch (Throwable failure) {
            return "Xiaomi Focus Pen Mouse".equals(device.getName());
        }
    }

    /* hidePen spoofs MotionEvent.getSource/getToolType process-wide; axis fixes must
     *  judge the pen from the ORIGINAL values or the correction never triggers. */
    private static java.lang.reflect.Method rawSourceMethod, rawToolMethod;
    private static java.lang.reflect.Method devNameMethod, devVendorMethod, devProductMethod;

    private static void cacheRawAccessors() throws ReflectiveOperationException {
        rawSourceMethod = MotionEvent.class.getMethod("getSource");
        rawToolMethod = MotionEvent.class.getMethod("getToolType", int.class);
        devNameMethod = InputDevice.class.getMethod("getName");
        devVendorMethod = InputDevice.class.getMethod("getVendorId");
        devProductMethod = InputDevice.class.getMethod("getProductId");
    }

    private static int rawSource(MotionEvent event) {
        try { return (Integer) XposedBridge.invokeOriginalMethod(rawSourceMethod, event, new Object[0]); }
        catch (Throwable ignored) { return event.getSource(); }
    }

    private static int rawToolType(MotionEvent event) {
        try { return (Integer) XposedBridge.invokeOriginalMethod(rawToolMethod, event, new Object[]{0}); }
        catch (Throwable ignored) { return event.getToolType(0); }
    }

    /** Spoof the pen's identity inside UU so its pen-specific branch never matches.
     *  Original values are read through invokeOriginalMethod to avoid hook recursion. */
    private static void hookPenIdentity() {
        try {
            var name = InputDevice.class.getMethod("getName");
            var vendor = InputDevice.class.getMethod("getVendorId");
            var product = InputDevice.class.getMethod("getProductId");
            var sources = InputDevice.class.getMethod("getSources");
            XposedBridge.hookMethod(name, identityHook("getName"));
            XposedBridge.hookMethod(vendor, identityHook("getVendorId"));
            XposedBridge.hookMethod(product, identityHook("getProductId"));
            XposedBridge.hookMethod(sources, identityHook("getSources"));
            // UU keeps recognising the pen even with the device spoofed, so it must be
            // looking at event-level or Bluetooth identity as well; cover those too and
            // log the first caller of each hook to reveal its actual criterion.
            var toolType = MotionEvent.class.getMethod("getToolType", int.class);
            var eventSource = MotionEvent.class.getMethod("getSource");
            var btName = android.bluetooth.BluetoothDevice.class.getMethod("getName");
            XposedBridge.hookMethod(toolType, identityHook("getToolType"));
            XposedBridge.hookMethod(eventSource, identityHook("eventSource"));
            XposedBridge.hookMethod(btName, identityHook("btName"));
        } catch (RuntimeException | ReflectiveOperationException failure) {
            Log.w("FocusPenRemote", "UU pen identity hook unavailable", failure);
        }
    }

    private static final java.util.Set<String> identityLogOnce = new java.util.HashSet<>();

    private static void logIdentityCaller(String method) {
        if (!identityLogOnce.add(method)) return;
        StringBuilder trace = new StringBuilder("UU queried " + method + ":");
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            String cls = frame.getClassName();
            if (cls.startsWith("android.") || cls.startsWith("java.") || cls.startsWith("dalvik.")
                    || cls.startsWith("com.android.") || cls.contains("xposed")) continue;
            trace.append("\n  at ").append(cls).append('.').append(frame.getMethodName());
        }
        Log.i("FocusPenRemote", trace.toString());
    }

    private static final Map<InputDevice, Boolean> penIdentityCache =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

    private static XC_MethodHook identityHook(String method) {
        return new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (!hidePen) return;
                switch (method) {
                    case "getName" -> {
                        if (param.thisObject instanceof InputDevice device && isPenIdentity(device, null, null, null)) {
                            logIdentityCaller("InputDevice.getName");
                            param.setResult("Xiaomi Mouse");
                        }
                    }
                    case "getVendorId" -> {
                        if (param.thisObject instanceof InputDevice device && isPenIdentity(device, null, null, null))
                            param.setResult(0x2717);
                    }
                    case "getProductId" -> {
                        if (param.thisObject instanceof InputDevice device && isPenIdentity(device, null, null, null))
                            param.setResult(0x0801);
                    }
                    case "getSources" -> {
                        if (param.thisObject instanceof InputDevice device && isPenIdentity(device, null, null, null)) {
                            Object original = XposedBridge.invokeOriginalMethod(param.method, device, new Object[0]);
                            param.setResult((Integer) original & ~InputDevice.SOURCE_STYLUS);
                        }
                    }
                    case "getToolType" -> {
                        Object original = XposedBridge.invokeOriginalMethod(param.method, param.thisObject, param.args);
                        if ((Integer) original == MotionEvent.TOOL_TYPE_STYLUS
                                && param.thisObject instanceof MotionEvent event && isPenEvent(event)) {
                            logIdentityCaller("MotionEvent.getToolType");
                            param.setResult(MotionEvent.TOOL_TYPE_MOUSE);
                        }
                    }
                    case "eventSource" -> {
                        Object original = XposedBridge.invokeOriginalMethod(param.method, param.thisObject, param.args);
                        if (((Integer) original & InputDevice.SOURCE_STYLUS) != 0
                                && param.thisObject instanceof MotionEvent event && isPenEvent(event)) {
                            logIdentityCaller("MotionEvent.getSource");
                            param.setResult((Integer) original & ~InputDevice.SOURCE_STYLUS);
                        }
                    }
                    case "btName" -> {
                        Object original = XposedBridge.invokeOriginalMethod(param.method, param.thisObject, param.args);
                        if ("Xiaomi Focus Pen Mouse".equals(original)) {
                            logIdentityCaller("BluetoothDevice.getName");
                            param.setResult("Xiaomi Mouse");
                        }
                    }
                    default -> { }
                }
            }
        };
    }

    private static boolean isPenEvent(MotionEvent event) throws Throwable {
        InputDevice device = event.getDevice();
        return device != null && isPenIdentity(device, null, null, null);
    }

    private static boolean isPenIdentity(InputDevice device, Object name, Object vendor, Object product) throws Throwable {
        Boolean cached = penIdentityCache.get(device);
        if (cached != null) return cached;
        boolean pen;
        String realName = name != null ? (String) name
                : (String) XposedBridge.invokeOriginalMethod(InputDevice.class.getMethod("getName"), device, new Object[0]);
        if ("Xiaomi Focus Pen Mouse".equals(realName)) pen = true;
        else {
            int realVendor = vendor != null ? (Integer) vendor
                    : (Integer) XposedBridge.invokeOriginalMethod(InputDevice.class.getMethod("getVendorId"), device, new Object[0]);
            int realProduct = product != null ? (Integer) product
                    : (Integer) XposedBridge.invokeOriginalMethod(InputDevice.class.getMethod("getProductId"), device, new Object[0]);
            pen = realVendor == 0x22 && realProduct == 0x4d80;
        }
        if (penIdentityCache.size() < 32) penIdentityCache.put(device, pen);
        return pen;
    }

    private static void loadSetting(Context app) {
        observingConfig = true;
        Runnable refresh = () -> CompletableFuture.runAsync(() -> {
            try {
                var result = app.getContentResolver().call(ConfigProvider.URI, ConfigProvider.METHOD_UU_OPTIONS,
                        null, null);
                enabled = result != null && result.getBoolean(ConfigSpec.UU_PEN_AXIS_FIX, false);
                hidePen = result != null && result.getBoolean(ConfigSpec.UU_HIDE_PEN, false);
            } catch (RuntimeException failure) {
                enabled = false;
                hidePen = false;
                Log.w("FocusPenRemote", "Cannot read the UU pen options", failure);
            }
        });
        try {
            app.getContentResolver().registerContentObserver(ConfigProvider.URI, false,
                    new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override public void onChange(boolean selfChange) { refresh.run(); }
                    });
        } catch (RuntimeException failure) {
            Log.w("FocusPenRemote", "Cannot observe the UU pen axis switch", failure);
        }
        refresh.run();
    }

    private static Matrix rotation(int degrees) {
        Matrix matrix = new Matrix();
        matrix.setRotate(degrees);
        return matrix;
    }

    private static Matrix hoverRotation(int rotation, float width, float height) {
        Matrix transform = new Matrix();
        switch (rotation) {
            case Surface.ROTATION_90 -> transform.setValues(new float[]{
                    0, -width / height, width, height / width, 0, 0, 0, 0, 1});
            case Surface.ROTATION_180 -> transform.setValues(new float[]{
                    -1, 0, width, 0, -1, height, 0, 0, 1});
            case Surface.ROTATION_270 -> transform.setValues(new float[]{
                    0, width / height, 0, -height / width, 0, height, 0, 0, 1});
            default -> { }
        }
        return transform;
    }

    private UuRemotePenInput() { }
}
