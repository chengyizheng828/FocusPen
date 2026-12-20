package com.focuspen.enhance.v2;

import android.animation.ValueAnimator;
import android.util.Log;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.CompoundButton;
import de.robv.android.xposed.XposedHelpers;

/** Animates the native Miuix SlidingButton only after its confirmed preference state changes. */
final class SettingsSwitchMotion {
    private static final String STATE = "focuspen.v2.switchMotion";
    private static final String SLIDING_BUTTON = "miuix.slidingwidget.widget.SlidingButton";
    private static boolean reflectionFailed;

    private static final class State implements View.OnAttachStateChangeListener {
        final CompoundButton button;
        final Object controller;
        String key;
        boolean checked;
        ValueAnimator animator;

        State(CompoundButton button, Object controller) {
            this.button = button;
            this.controller = controller;
        }

        void cancel() {
            ValueAnimator previous = animator;
            animator = null;
            if (previous != null) previous.cancel();
        }

        void snap() {
            boolean value = button.isChecked();
            write(value ? XposedHelpers.getIntField(controller, "k") : 0, value ? 1f : 0f);
        }

        void write(int offset, float fraction) {
            // Verified host K5.d: slider offset, checked track alpha and drag alpha.
            XposedHelpers.setIntField(controller, "l", offset);
            XposedHelpers.setFloatField(controller, "H", fraction);
            XposedHelpers.setIntField(controller, "c", Math.round(255 * fraction));
            button.invalidate();
        }

        @Override public void onViewAttachedToWindow(View view) { }
        @Override public void onViewDetachedFromWindow(View view) {
            try {
                if (animator != null) { cancel(); snap(); }
            } catch (Throwable failure) { report(failure); }
            key = null;
        }
    }

    private record Transition(State state, boolean target, int oldOffset, float oldTrack) { }

    static Object beforeBind(Object pref, View row, String key) {
        if (reflectionFailed) return null;
        View widget = row.findViewById(android.R.id.checkbox);
        if (!(widget instanceof CompoundButton button) || !SLIDING_BUTTON.equals(button.getClass().getName())) return null;
        try {
            State state = (State) XposedHelpers.getAdditionalInstanceField(button, STATE);
            if (state == null) {
                state = new State(button, XposedHelpers.getObjectField(button, "e"));
                XposedHelpers.setAdditionalInstanceField(button, STATE, state);
                button.addOnAttachStateChangeListener(state);
            }
            boolean checked = Boolean.TRUE.equals(XposedHelpers.callMethod(pref, "isChecked"));
            boolean samePreference = key.equals(state.key) && button.isAttachedToWindow();
            Transition transition = null;
            if (samePreference && state.checked != checked) {
                transition = new Transition(state, checked, XposedHelpers.getIntField(state.controller, "l"),
                        XposedHelpers.getFloatField(state.controller, "H"));
                state.cancel();
            } else if (!samePreference && state.animator != null) {
                state.cancel();
                state.snap();
            }
            state.key = key;
            state.checked = checked;
            return transition;
        } catch (Throwable failure) {
            report(failure);
            return null;
        }
    }

    static void afterBind(Object pending) {
        if (!(pending instanceof Transition transition) || reflectionFailed) return;
        State state = transition.state();
        try {
            if (!state.button.isAttachedToWindow() || state.button.isChecked() != transition.target()) return;
            int travel = XposedHelpers.getIntField(state.controller, "k");
            if (travel <= 0) return;
            int targetOffset = transition.target() ? travel : 0;
            float targetTrack = transition.target() ? 1f : 0f;
            // Native setChecked() has already committed the new state. Stop any native
            // springs on the same properties before interpolating from the previous visual.
            for (String field : new String[]{"F", "D", "E"}) {
                Object spring = XposedHelpers.getObjectField(state.controller, field);
                if (spring != null && Boolean.TRUE.equals(XposedHelpers.callMethod(spring, "isRunning")))
                    XposedHelpers.callMethod(spring, "cancel");
            }
            state.write(transition.oldOffset(), transition.oldTrack());
            ValueAnimator motion = ValueAnimator.ofFloat(0f, 1f);
            motion.setDuration(220);
            motion.setInterpolator(new PathInterpolator(0.2f, 0f, 0.2f, 1f));
            state.animator = motion;
            motion.addUpdateListener(animation -> {
                if (state.animator != animation) return;
                float progress = (float) animation.getAnimatedValue();
                state.write(Math.round(transition.oldOffset() + (targetOffset - transition.oldOffset()) * progress),
                        transition.oldTrack() + (targetTrack - transition.oldTrack()) * progress);
                if (progress >= 1f) state.animator = null;
            });
            motion.start();
        } catch (Throwable failure) {
            state.cancel();
            try { state.snap(); } catch (Throwable ignored) { }
            report(failure);
        }
    }

    static void onTouch(Object widget) {
        State state = (State) XposedHelpers.getAdditionalInstanceField(widget, STATE);
        if (state == null || state.animator == null) return;
        try {
            state.cancel();
            state.snap();
        } catch (Throwable failure) { report(failure); }
    }

    private static void report(Throwable failure) {
        if (reflectionFailed) return;
        reflectionFailed = true;
        Log.w("FocusPenSettings", "Native switch motion unavailable; use host rendering", failure);
    }

    private SettingsSwitchMotion() { }
}
