package com.focuspen.enhance.v2;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.CompositionSamplingListener;
import android.view.Display;
import android.view.SurfaceControl;
import de.robv.android.xposed.XposedHelpers;

/** Samples only median luminance below the cursor overlay on the default display. */
final class CursorContrastSampler {
    private static final int UPDATE_MS = 72;
    private final PortedLaserView view;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Rect requested = new Rect();
    private final Rect registered = new Rect();
    private final int[] location = new int[2];
    private final Runnable update = this::registerRegion;
    private SamplingListener listener;
    private SurfaceControl registeredLayer;
    private boolean disabled;

    CursorContrastSampler(PortedLaserView view) {
        this.view = view;
    }

    void position(float x, float y) {
        if (disabled || !view.isAttachedToWindow()) return;
        view.getLocationOnScreen(location);
        int px = location[0] + Math.round(x);
        int py = location[1] + Math.round(y);
        int margin = Math.max(2, Math.round(4 * view.getResources().getDisplayMetrics().density));
        requested.set(Math.max(location[0], px - margin), Math.max(location[1], py - margin),
                Math.min(location[0] + view.getWidth(), px + margin + 1),
                Math.min(location[1] + view.getHeight(), py + margin + 1));
        schedule();
    }

    private void schedule() {
        if (!main.hasCallbacks(update)) main.postDelayed(update, UPDATE_MS);
    }

    private void registerRegion() {
        if (!view.isAttachedToWindow() || requested.isEmpty()) return;
        try {
            Object root = XposedHelpers.callMethod(view, "getViewRootImpl");
            SurfaceControl layer = root == null ? null
                    : (SurfaceControl) XposedHelpers.callMethod(root, "getSurfaceControl");
            if (layer == null || !layer.isValid()) {
                schedule();
                return;
            }
            if (registered.equals(requested) && registeredLayer == layer) return;
            if (listener == null) listener = new SamplingListener();
            else CompositionSamplingListener.unregister(listener);
            CompositionSamplingListener.register(listener, Display.DEFAULT_DISPLAY, layer, requested);
            registered.set(requested);
            registeredLayer = layer;
        } catch (RuntimeException | LinkageError failure) {
            disabled = true;
            stop();
            Log.w("FocusPenPresentation", "Cursor luma sampling unavailable", failure);
        }
    }

    void stop() {
        main.removeCallbacks(update);
        registered.setEmpty();
        registeredLayer = null;
        SamplingListener previous = listener;
        listener = null;
        if (previous != null) try { previous.destroy(); }
        catch (RuntimeException | LinkageError failure) {
            Log.w("FocusPenPresentation", "Cannot release cursor luma listener", failure);
        }
    }

    private final class SamplingListener extends CompositionSamplingListener {
        SamplingListener() { super(main::post); }

        @Override public void onSampleCollected(float medianLuma) {
            if (listener == this) view.setCursorLuma(medianLuma);
        }
    }
}
