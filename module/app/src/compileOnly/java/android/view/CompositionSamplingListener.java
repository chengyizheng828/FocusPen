package android.view;

import android.graphics.Rect;
import java.util.concurrent.Executor;

/** Compile-time declarations for the Android framework class supplied by system_server. */
public abstract class CompositionSamplingListener {
    public CompositionSamplingListener(Executor executor) { throw new AssertionError(); }
    public abstract void onSampleCollected(float medianLuma);
    public static void register(CompositionSamplingListener listener, int displayId,
                                SurfaceControl stopLayer, Rect region) { throw new AssertionError(); }
    public static void unregister(CompositionSamplingListener listener) { throw new AssertionError(); }
    public void destroy() { throw new AssertionError(); }
}
