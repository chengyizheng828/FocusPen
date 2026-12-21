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
    private boolean darkCursor;
    private long pressedAt;
    private final ValueAnimator shapeAnimator = new ValueAnimator();
    private final ValueAnimator toneAnimator = new ValueAnimator();
    private final Runnable restoreCursorShape = () -> animateShape(0f);
    private CursorContrastSampler contrastSampler;
    private boolean contrastUnavailable;
    private int arrowStyle; // 0 = iOS dot (circle), 1 = Android stemmed arrow, 2 = Linux stemless arrow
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
        // Bibata-Modern rounded pointer (github.com/ful1e5/Bibata_Cursor), tip/hotspot at (0, 0).
        androidArrowPath.moveTo(0f, 0f);
        androidArrowPath.lineTo(0.045f, 0.745f);
        androidArrowPath.cubicTo(0.046f, 0.781f, 0.051f, 0.813f, 0.060f, 0.839f);
        androidArrowPath.cubicTo(0.069f, 0.865f, 0.083f, 0.891f, 0.109f, 0.906f);
        androidArrowPath.cubicTo(0.138f, 0.922f, 0.168f, 0.919f, 0.195f, 0.908f);
        androidArrowPath.cubicTo(0.221f, 0.897f, 0.247f, 0.876f, 0.273f, 0.850f);
        androidArrowPath.lineTo(0.803f, 0.320f);
        androidArrowPath.cubicTo(0.833f, 0.289f, 0.848f, 0.240f, 0.850f, 0.198f);
        androidArrowPath.cubicTo(0.851f, 0.176f, 0.848f, 0.152f, 0.839f, 0.131f);
        androidArrowPath.cubicTo(0.831f, 0.109f, 0.814f, 0.087f, 0.787f, 0.077f);
        androidArrowPath.cubicTo(0.764f, 0.069f, 0.736f, 0.068f, 0.712f, 0.069f);
        androidArrowPath.cubicTo(0.682f, 0.071f, 0.665f, 0.072f, 0.652f, 0.073f);
        androidArrowPath.cubicTo(0.565f, 0.077f, 0.500f, 0.076f, 0.443f, 0.055f);
        androidArrowPath.cubicTo(0.386f, 0.033f, 0.336f, -0.009f, 0.292f, -0.052f);
        androidArrowPath.cubicTo(0.270f, -0.073f, 0.250f, -0.093f, 0.231f, -0.112f);
        androidArrowPath.cubicTo(0.214f, -0.128f, 0.193f, -0.146f, 0.172f, -0.155f);
        androidArrowPath.cubicTo(0.121f, -0.176f, 0.074f, -0.145f, 0.048f, -0.117f);
        androidArrowPath.cubicTo(0.021f, -0.088f, 0.000f, -0.044f, 0.000f, 0.000f);
        androidArrowPath.close();
        // Bibata-Original crisp pointer, tip/hotspot at (0, 0).
        linuxArrowPath.moveTo(0.154f, 0.894f);
        linuxArrowPath.lineTo(0.160f, 0.990f);
        linuxArrowPath.lineTo(0.228f, 0.922f);
        linuxArrowPath.lineTo(0.787f, 0.363f);
        linuxArrowPath.lineTo(0.864f, 0.286f);
        linuxArrowPath.lineTo(0.755f, 0.289f);
        linuxArrowPath.lineTo(0.421f, 0.297f);
        linuxArrowPath.lineTo(0.178f, 0.065f);
        linuxArrowPath.lineTo(0.098f, -0.012f);
        linuxArrowPath.lineTo(0.105f, 0.099f);
        linuxArrowPath.close();
        shapeAnimator.setDuration(135);
        shapeAnimator.addUpdateListener(animator -> {
            cursorShape = (float) animator.getAnimatedValue();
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
            drawArrow(canvas, radius, drag);
            return;
        }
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

    private void drawArrow(Canvas canvas, float radius, float drag) {
        // Arrow pointers: dark body with a light halo behind it. Uses the exact same animated
        // size, opacity and contrast paints as the circular cursor, so the black/white
        // adaptation, transparency and press/drag animations all carry over.
        Path path = arrowStyle == 2 ? linuxArrowPath : androidArrowPath;
        float size = radius * 2f;
        int save = canvas.save();
        canvas.translate(x, y);
        canvas.scale(size, size);
        cursorFill.setStyle(Paint.Style.STROKE);
        cursorFill.setStrokeJoin(Paint.Join.ROUND);
        cursorFill.setStrokeWidth(cursorBorder * 2.2f / size);
        canvas.drawPath(path, cursorFill);
        cursorOutline.setStyle(Paint.Style.FILL);
        canvas.drawPath(path, cursorOutline);
        if (drag > 0f) {
            // A grip mark signals dragging, positioned inside each arrow's body.
            float gx = arrowStyle == 2 ? 0.42f : 0.30f, gy = arrowStyle == 2 ? 0.48f : 0.42f;
            cursorOutline.setStyle(Paint.Style.FILL);
            cursorOutline.setAlpha(Math.round(CURSOR_ALPHA * drag));
            canvas.drawCircle(gx, gy, 0.10f, cursorOutline);
            cursorFill.setAlpha(Math.round(CURSOR_ALPHA * drag));
            canvas.drawCircle(gx, gy, 0.045f, cursorFill);
        }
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
