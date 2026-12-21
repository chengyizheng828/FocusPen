package com.focuspen.enhance.v2;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** The ROM LaserView renderer, with its resources supplied by the module. */
public final class PortedLaserView extends View {
    public static final int MODE_LASER = 0;
    public static final int MODE_PEN = 1;
    public static final int MODE_MOUSE = 2;
    private static final int CURSOR_ALPHA = 128;
    private static final int CURSOR_DARK_GRAY = 38;
    private static final int CURSOR_LIGHT_GRAY = 225;

    public record Style(
            float innerRadius,
            float blurRadius,
            float outerBlurRadius,
            float outerFillRadius,
            float outerStrokeWidth,
            float penCenterX,
            float penCenterY,
            float penHeight,
            float pathStrokeWidth,
            float penWidth,
            int laserColor,
            int pathColor) { }

    private static final class Stroke {
        final Path path = new Path();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);

        Stroke(int color, float width, float x, float y) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(width);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            path.moveTo(x, y);
        }
    }

    private final Style style;
    private final Drawable penImage;
    private final Path penTail = new Path();
    private final Paint penTailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerPaint = new Paint();
    private final Paint outerBlurPaint = new Paint();
    private final Paint outerFillPaint = new Paint();
    private final List<Stroke> strokes = new ArrayList<>();
    private Stroke activeStroke;
    private boolean keepPath;
    private boolean awaitingFirstPoint;
    private boolean visible = true;
    private boolean presentationVisible;
    private int mode = MODE_LASER;
    private int pathColor;
    private float x;
    private float y;
    private float cursorRadius;
    private final float cursorBorder;
    private final float density;
    private float cursorShape, cursorTone;
    private float arrowScale = 1f, arrowScaleStart = 1f, arrowScaleTarget = 1f;
    private boolean darkCursor;
    private long pressedAt;
    private final ValueAnimator shapeAnimator = new ValueAnimator();
    private final ValueAnimator toneAnimator = new ValueAnimator();
    private final Runnable restoreCursorShape = () -> animateShape(0f);
    private CursorContrastSampler contrastSampler;
    private boolean contrastUnavailable;
    private int arrowStyle; // 0 = iOS dot, 1 = rounded arrow, 2 = classic arrow
    private final Path androidArrowPath = new Path();
    private final Path linuxArrowPath = new Path();
    private final Paint cursorFill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint cursorOutline = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);

    public PortedLaserView(Context context, Style style, Drawable penImage) {
        super(context);
        this.style = Objects.requireNonNull(style);
        this.penImage = Objects.requireNonNull(penImage).mutate();
        this.pathColor = style.pathColor();
        // The cap above the separator, in the pen drawable's 29-unit viewport.
        penTail.moveTo(17.862f, 6.198f);
        penTail.lineTo(20.329f, 3.731f);
        penTail.cubicTo(21.021f, 3.04f, 21.267f, 2.802f, 21.502f, 2.667f);
        penTail.cubicTo(22.199f, 2.265f, 23.056f, 2.265f, 23.752f, 2.667f);
        penTail.cubicTo(23.987f, 2.802f, 24.234f, 3.04f, 24.926f, 3.731f);
        penTail.cubicTo(25.617f, 4.423f, 25.854f, 4.669f, 25.99f, 4.904f);
        penTail.cubicTo(26.392f, 5.601f, 26.392f, 6.458f, 25.99f, 7.154f);
        penTail.cubicTo(25.854f, 7.389f, 25.617f, 7.636f, 24.926f, 8.328f);
        penTail.lineTo(22.4595f, 10.7945f);
        penTail.close();
        density = context.getResources().getDisplayMetrics().density;
        cursorRadius = ConfigSpec.CURSOR_SIZE_DEFAULT * density / 2f;
        cursorBorder = density;
        // Bibata-Modern rounded pointer; translate its upper-left nose to the click coordinate.
        androidArrowPath.moveTo(-0.071f, -0.088f);
        androidArrowPath.lineTo(-0.026f, -0.833f);
        androidArrowPath.cubicTo(-0.024f, -0.869f, -0.020f, -0.901f, -0.011f, -0.928f);
        androidArrowPath.cubicTo(-0.002f, -0.953f, 0.013f, -0.980f, 0.039f, -0.995f);
        androidArrowPath.cubicTo(0.067f, -1.010f, 0.097f, -1.007f, 0.124f, -0.996f);
        androidArrowPath.cubicTo(0.150f, -0.985f, 0.176f, -0.965f, 0.202f, -0.939f);
        androidArrowPath.lineTo(0.732f, -0.409f);
        androidArrowPath.cubicTo(0.762f, -0.378f, 0.777f, -0.328f, 0.779f, -0.286f);
        androidArrowPath.cubicTo(0.780f, -0.264f, 0.777f, -0.241f, 0.769f, -0.219f);
        androidArrowPath.cubicTo(0.760f, -0.198f, 0.743f, -0.176f, 0.716f, -0.165f);
        androidArrowPath.cubicTo(0.693f, -0.157f, 0.665f, -0.157f, 0.641f, -0.158f);
        androidArrowPath.cubicTo(0.611f, -0.159f, 0.581f, -0.161f, 0.556f, -0.163f);
        androidArrowPath.cubicTo(0.494f, -0.166f, 0.429f, -0.164f, 0.372f, -0.143f);
        androidArrowPath.cubicTo(0.316f, -0.121f, 0.265f, -0.079f, 0.221f, -0.036f);
        androidArrowPath.cubicTo(0.210f, -0.026f, 0.199f, -0.015f, 0.189f, -0.005f);
        androidArrowPath.cubicTo(0.169f, 0.015f, 0.143f, 0.039f, 0.101f, 0.067f);
        androidArrowPath.cubicTo(0.051f, 0.087f, 0.003f, 0.056f, -0.023f, 0.029f);
        androidArrowPath.cubicTo(-0.050f, 0.000f, -0.073f, -0.045f, -0.071f, -0.088f);
        androidArrowPath.close();
        androidArrowPath.offset(-0.039f, 0.995f);
        // Bibata-Original crisp pointer; translate its sharp upper-left tip to the click coordinate.
        linuxArrowPath.moveTo(0.056f, -0.906f);
        linuxArrowPath.lineTo(0.062f, -1.002f);
        linuxArrowPath.lineTo(0.130f, -0.934f);
        linuxArrowPath.lineTo(0.689f, -0.374f);
        linuxArrowPath.lineTo(0.766f, -0.298f);
        linuxArrowPath.lineTo(0.657f, -0.300f);
        linuxArrowPath.lineTo(0.323f, -0.309f);
        linuxArrowPath.lineTo(0.080f, -0.077f);
        linuxArrowPath.lineTo(0.000f, 0.000f);
        linuxArrowPath.lineTo(0.007f, -0.111f);
        linuxArrowPath.close();
        linuxArrowPath.offset(-0.062f, 1.002f);
        shapeAnimator.setDuration(135);
        shapeAnimator.addUpdateListener(animator -> {
            cursorShape = (float) animator.getAnimatedValue();
            arrowScale = arrowScaleStart + (arrowScaleTarget - arrowScaleStart) * animator.getAnimatedFraction();
            invalidate();
        });
        toneAnimator.setDuration(160);
        toneAnimator.addUpdateListener(animator -> {
            cursorTone = (float) animator.getAnimatedValue();
            invalidate();
        });

        innerPaint.setStyle(Paint.Style.FILL);
        outerBlurPaint.setStyle(Paint.Style.STROKE);
        outerBlurPaint.setStrokeWidth(style.outerStrokeWidth());
        outerBlurPaint.setMaskFilter(new BlurMaskFilter(style.blurRadius(), BlurMaskFilter.Blur.NORMAL));
        outerFillPaint.setStyle(Paint.Style.STROKE);
        outerFillPaint.setStrokeWidth(style.outerStrokeWidth());
        setLaserColor(style.laserColor());
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!visible) return;
        for (Stroke stroke : strokes) canvas.drawPath(stroke.path, stroke.paint);
        if (!presentationVisible) return;
        if (mode == MODE_LASER) {
            canvas.drawCircle(x, y, style.outerBlurRadius(), outerBlurPaint);
            canvas.drawCircle(x, y, style.outerFillRadius(), outerFillPaint);
            canvas.drawCircle(x, y, style.innerRadius(), innerPaint);
        } else if (mode == MODE_PEN) {
            penImage.draw(canvas);
            int save = canvas.save();
            android.graphics.Rect bounds = penImage.getBounds();
            canvas.translate(bounds.left, bounds.top);
            canvas.scale(bounds.width() / 29f, bounds.height() / 29f);
            penTailPaint.setStyle(Paint.Style.FILL);
            penTailPaint.setColor(pathColor);
            canvas.drawPath(penTail, penTailPaint);
            penTailPaint.setStyle(Paint.Style.STROKE);
            penTailPaint.setStrokeWidth(1.5f);
            penTailPaint.setStrokeJoin(Paint.Join.ROUND);
            penTailPaint.setColor(Color.BLACK);
            canvas.drawPath(penTail, penTailPaint);
            canvas.restoreToCount(save);
        } else if (mode == MODE_MOUSE) {
            drawCursor(canvas);
        }
    }

    private void drawCursor(Canvas canvas) {
        int grayRange = CURSOR_LIGHT_GRAY - CURSOR_DARK_GRAY;
        int fill = CURSOR_LIGHT_GRAY - Math.round(grayRange * cursorTone);
        int outline = CURSOR_DARK_GRAY + Math.round(grayRange * cursorTone);
        cursorFill.setColor(Color.argb(CURSOR_ALPHA, fill, fill, fill));
        cursorOutline.setColor(Color.argb(CURSOR_ALPHA, outline, outline, outline));
        float drag = Math.max(0f, cursorShape - 1f);
        float radius = cursorRadius * (1f - 0.24f * Math.min(cursorShape, 1f) + 0.42f * drag);
        if (arrowStyle != 0) {
            drawArrow(canvas, cursorRadius * arrowScale);
            return;
        }
        cursorFill.setStyle(Paint.Style.FILL);
        canvas.drawCircle(x, y, radius, cursorFill);
        cursorOutline.setStyle(Paint.Style.STROKE);
        cursorOutline.setStrokeJoin(Paint.Join.MITER);
        cursorOutline.setStrokeWidth(cursorBorder);
        canvas.drawCircle(x, y, radius + cursorBorder * 0.5f, cursorOutline);
        if (drag > 0f) {
            cursorOutline.setStyle(Paint.Style.FILL);
            cursorOutline.setAlpha(Math.round(CURSOR_ALPHA * drag));
            canvas.drawCircle(x, y, radius * 0.62f, cursorOutline);
            cursorFill.setAlpha(Math.round(CURSOR_ALPHA * drag));
            canvas.drawCircle(x, y, radius * 0.29f, cursorFill);
        }
    }

    private void drawArrow(Canvas canvas, float radius) {
        // Both paths have their tip at (0, 0), so all press/drag scaling is about
        // the actual click position. The arrow itself provides the animated feedback.
        Path path = arrowStyle == 2 ? linuxArrowPath : androidArrowPath;
        float size = radius * 2f;
        int save = canvas.save();
        canvas.translate(x, y);
        canvas.rotate(-3.5f);
        canvas.scale(size, size);
        cursorOutline.setStyle(Paint.Style.STROKE);
        cursorOutline.setStrokeJoin(Paint.Join.ROUND);
        cursorOutline.setStrokeWidth(cursorBorder * 2.2f / size);
        canvas.drawPath(path, cursorOutline);
        cursorFill.setStyle(Paint.Style.FILL);
        canvas.drawPath(path, cursorFill);
        canvas.restoreToCount(save);
    }

    void setCursorStyle(String style) {
        int next = ConfigSpec.CURSOR_STYLE_ANDROID.equals(style) || ConfigSpec.CURSOR_STYLE_ARROW.equals(style)
                ? 1 : ConfigSpec.CURSOR_STYLE_LINUX.equals(style) ? 2 : 0;
        if (arrowStyle == next) return;
        arrowStyle = next;
        invalidate();
    }

    void setCursorSize(int sizeDp) {
        cursorRadius = sizeDp * density / 2f;
        invalidate();
    }

    void setCursorButtons(boolean pressed, boolean dragging) {
        if (mode != MODE_MOUSE) return;
        removeCallbacks(restoreCursorShape);
        if (pressed) {
            if (!dragging) pressedAt = SystemClock.uptimeMillis();
            animateShape(dragging ? 2f : 1f);
        } else {
            // A down/up pair in one input batch still gets a visible click animation.
            postDelayed(restoreCursorShape, Math.max(0, pressedAt + 110 - SystemClock.uptimeMillis()));
        }
    }

    private void animateShape(float target) {
        shapeAnimator.cancel();
        // Animate the arrow size directly between states. Drag release must not pass
        // through the smaller pressed shape on its way back to the resting size.
        arrowScaleStart = arrowScale;
        arrowScaleTarget = target == 2f ? 1.18f : target == 1f ? 0.76f : 1f;
        shapeAnimator.setFloatValues(cursorShape, target);
        shapeAnimator.start();
    }

    void setCursorLuma(float luminance) {
        if (!Float.isFinite(luminance)) return;
        boolean dark = darkCursor ? luminance > 0.46f : luminance >= 0.54f;
        if (dark == darkCursor) return;
        darkCursor = dark;
        toneAnimator.cancel();
        toneAnimator.setFloatValues(cursorTone, dark ? 1f : 0f);
        toneAnimator.start();
    }

    private void updateContrastSampling() {
        if (!visible || !presentationVisible || mode != MODE_MOUSE || !isAttachedToWindow()) {
            if (contrastSampler != null) contrastSampler.stop();
            return;
        }
        if (contrastUnavailable) return;
        try {
            if (contrastSampler == null) contrastSampler = new CursorContrastSampler(this);
            contrastSampler.position(x, y);
        } catch (LinkageError failure) {
            contrastUnavailable = true;
            android.util.Log.w("FocusPenPresentation", "Cursor contrast unavailable", failure);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateContrastSampling();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        updateContrastSampling();
    }

    @Override protected void onDetachedFromWindow() {
        if (contrastSampler != null) contrastSampler.stop();
        removeCallbacks(restoreCursorShape);
        shapeAnimator.cancel();
        toneAnimator.cancel();
        cursorShape = cursorTone = 0f;
        arrowScale = arrowScaleStart = arrowScaleTarget = 1f;
        darkCursor = false;
        super.onDetachedFromWindow();
    }

    public void setVisible(boolean value) {
        visible = value;
        updateContrastSampling();
        invalidate();
    }

    public void setPresentationVisible(boolean value) {
        if (presentationVisible == value) return;
        presentationVisible = value;
        updateContrastSampling();
        invalidate();
    }

    public void setMode(int value) {
        if (mode == value) return;
        mode = value;
        if (value != MODE_MOUSE) {
            removeCallbacks(restoreCursorShape);
            shapeAnimator.cancel();
            cursorShape = 0f;
            arrowScale = arrowScaleStart = arrowScaleTarget = 1f;
        }
        updateContrastSampling();
        invalidate();
    }

    public int getMode() {
        return mode;
    }

    public void move(float deltaX, float deltaY) {
        setPosition(x + deltaX, y + deltaY);
    }

    public void setPosition(PointF position) {
        setPosition(position.x, position.y);
    }

    public void setPosition(float nextX, float nextY) {
        if (keepPath && awaitingFirstPoint) {
            awaitingFirstPoint = false;
        } else if (keepPath && (nextX != x || nextY != y)) {
            if (activeStroke == null) {
                activeStroke = new Stroke(pathColor, style.pathStrokeWidth(), x, y);
                strokes.add(activeStroke);
            }
            activeStroke.path.quadTo(x, y, (x + nextX) / 2f, (y + nextY) / 2f);
        }
        x = nextX;
        y = nextY;
        updateContrastSampling();
        int left = (int) (x - style.penWidth() * style.penCenterX());
        int top = (int) (y - style.penHeight() * style.penCenterY());
        penImage.setBounds(left, top, (int) (left + style.penWidth()),
                (int) (top + style.penHeight()));
        invalidate();
    }

    public void getPosition(float[] outPosition) {
        outPosition[0] = x;
        outPosition[1] = y;
    }

    public void setLaserColor(int color) {
        int rgb = color & 0x00ffffff;
        innerPaint.setColor(Color.argb(0xcc, Color.red(rgb), Color.green(rgb), Color.blue(rgb)));
        outerBlurPaint.setColor(0xff000000 | rgb);
        outerFillPaint.setColor(0xff000000 | rgb);
        invalidate();
    }

    public void setPathColor(int color) {
        if (pathColor == color) return;
        finishActiveStroke();
        pathColor = color;
        invalidate();
    }

    public boolean isKeepPath() {
        return keepPath;
    }

    boolean hasInk() { return !strokes.isEmpty(); }

    public void setKeepPath(boolean value) {
        if (keepPath == value) return;
        if (!value) finishActiveStroke();
        keepPath = value;
        awaitingFirstPoint = value;
        invalidate();
    }

    private void finishActiveStroke() {
        if (activeStroke != null) {
            activeStroke.path.lineTo(x, y);
            activeStroke = null;
        }
    }

    public void clearPath() {
        strokes.clear();
        activeStroke = null;
        awaitingFirstPoint = false;
        invalidate();
    }

    public boolean needExist() {
        return visible && (!strokes.isEmpty() || presentationVisible);
    }
}
