package com.cream.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Full-screen, touch-through annotation layer drawn above other apps for the
 * live agent. Coordinates use the same 0–1000 space as the accessibility tree
 * and the action DSL, so a circle from the model lines up with the screenshot
 * at any resolution or orientation.
 */
final class LiveAnnotationOverlay {
    private static final String TAG = "PrismLiveAnnotate";
    private static final Handler main = new Handler(Looper.getMainLooper());

    private static CreamAccessibilityService service;
    private static WindowManager wm;
    private static AnnotationView view;
    private static WindowManager.LayoutParams params;
    private static boolean added;
    private static boolean visible;
    private static int colorIndex;

    private static final int[] PALETTE = {
            0xFFD95F3D, 0xFF2F8F7B, 0xFFC07A14, 0xFF6F62B8, 0xFFB8546C
    };

    private static final class Mark {
        String kind;
        int x;
        int y;
        int x2;
        int y2;
        int r;
        String label;
        int color;
        long createdAt;
        long ttl;

        Mark(LiveDsl.Action action, int color) {
            this.kind = action.kind;
            this.x = action.x;
            this.y = action.y;
            this.x2 = action.x2;
            this.y2 = action.y2;
            this.r = action.r;
            this.label = action.text == null ? "" : action.text.trim();
            this.color = color;
            this.createdAt = SystemClock.uptimeMillis();
            if (LiveDsl.TAPMARK.equals(kind)) ttl = 1150L;
            else if (LiveDsl.LABEL.equals(kind)) ttl = 5400L;
            else ttl = 4700L;
        }
    }

    private LiveAnnotationOverlay() {
    }

    static void attach(CreamAccessibilityService svc) {
        service = svc;
        wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
        Fonts.init(svc);
        main.post(() -> {
            if (service == null || !visible) return;
            ensureWindow();
        });
    }

    static void detach() {
        main.post(() -> {
            removeWindow();
            visible = false;
            service = null;
            wm = null;
        });
    }

    static void setVisible(boolean show) {
        main.post(() -> {
            visible = show;
            if (!show) {
                removeWindow();
            } else if (service != null) {
                ensureWindow();
            }
        });
    }

    static void clear() {
        main.post(() -> {
            if (view != null) view.marks.clear();
            if (view != null) view.invalidate();
            if (!visible) removeWindow();
        });
    }

    static void show(LiveDsl.Action action) {
        if (action == null) return;
        Runnable task = () -> {
            if (service == null) return;
            if (LiveDsl.CLEAR.equals(action.kind)) {
                if (view != null) view.marks.clear();
                if (view != null) view.invalidate();
                return;
            }
            if (!visible) return;
            ensureWindow();
            if (view == null) return;
            int color = PALETTE[Math.floorMod(colorIndex++, PALETTE.length)];
            if (LiveDsl.LABEL.equals(action.kind) || LiveDsl.CIRCLE.equals(action.kind)) {
                color = PALETTE[0];
            }
            LiveDsl.Action copy = action;
            view.marks.add(new Mark(copy, color));
            while (view.marks.size() > 14) view.marks.remove(0);
            view.invalidate();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) task.run();
        else main.post(task);
    }

    private static void ensureWindow() {
        if (added || service == null || wm == null || !visible) return;
        if (view == null) {
            view = new AnnotationView(service);
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        // Cover the entire physical display so 0-1000 coordinates line up with
        // AccessibilityNodeInfo screen bounds (which include the status bar).
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams
                .LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setFitInsetsTypes(0);
        lp.setFitInsetsSides(0);
        try {
            wm.addView(view, lp);
            params = lp;
            added = true;
        } catch (Exception error) {
            Log.w(TAG, "Unable to add annotation overlay", error);
            added = false;
        }
    }

    private static void removeWindow() {
        if (!added) return;
        try {
            if (wm != null && view != null) wm.removeView(view);
        } catch (Exception ignored) {
        }
        added = false;
        params = null;
    }

    private static final class AnnotationView extends View {
        final List<Mark> marks = new ArrayList<>();
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fontMetrics = new Paint.FontMetrics();
        private final float density;

        AnnotationView(Context context) {
            super(context);
            density = context.getResources().getDisplayMetrics().density;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            Typeface bold = Fonts.bold();
            textPaint.setTypeface(bold == null ? Typeface.DEFAULT_BOLD : bold);
            textPaint.setTextSize(13f * context.getResources().getDisplayMetrics().scaledDensity);
            textPaint.setColor(0xFF2B261C);
            setLayerType(LAYER_TYPE_HARDWARE, null);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            long now = SystemClock.uptimeMillis();
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;
            boolean any = false;
            Iterator<Mark> iterator = marks.iterator();
            while (iterator.hasNext()) {
                Mark mark = iterator.next();
                long age = now - mark.createdAt;
                if (age >= mark.ttl) {
                    iterator.remove();
                    continue;
                }
                any = true;
                float fadeIn = Math.min(1f, age / 150f);
                long fadeOutStart = mark.ttl - 420L;
                float fadeOut = age > fadeOutStart ? Math.max(0f, 1f - (age - fadeOutStart) / 420f) : 1f;
                float alpha = Math.min(fadeIn, fadeOut);
                drawMark(canvas, mark, width, height, age, alpha);
            }
            if (any) postInvalidateOnAnimation();
        }

        private void drawMark(Canvas canvas, Mark mark, int width, int height, long age, float alpha) {
            float x = mark.x / 1000f * width;
            float y = mark.y / 1000f * height;
            float x2 = mark.x2 / 1000f * width;
            float y2 = mark.y2 / 1000f * height;
            int base = Color.argb(Math.round(255 * alpha), Color.red(mark.color),
                    Color.green(mark.color), Color.blue(mark.color));
            int white = Color.argb(Math.round(235 * alpha), 255, 252, 246);
            float dp = density;
            switch (mark.kind) {
                case LiveDsl.CIRCLE: {
                    float r = Math.max(18f * dp, mark.r / 1000f * width);
                    float pulse = 1f + 0.025f * (float) Math.sin(age / 180f);
                    radiusCircle(canvas, x, y, r * pulse, base, white, dp);
                    if (!mark.label.isEmpty()) {
                        drawLabel(canvas, mark.label, x, y + r + 8f * dp, base, alpha, width, height);
                    }
                    break;
                }
                case LiveDsl.HIGHLIGHT: {
                    RectF rect = new RectF(Math.min(x, x2), Math.min(y, y2), Math.max(x, x2), Math.max(y, y2));
                    if (rect.width() < 36f * dp) rect.inset(-(36f * dp - rect.width()) / 2f, 0);
                    if (rect.height() < 30f * dp) rect.inset(0, -(30f * dp - rect.height()) / 2f);
                    rect.inset(-4f * dp, -4f * dp);
                    float radius = 12f * dp;
                    fill.setColor(Color.argb(Math.round(42 * alpha), Color.red(mark.color),
                            Color.green(mark.color), Color.blue(mark.color)));
                    canvas.drawRoundRect(rect, radius, radius, fill);
                    stroke.setColor(white);
                    stroke.setStrokeWidth(6f * dp);
                    canvas.drawRoundRect(rect, radius, radius, stroke);
                    stroke.setColor(base);
                    stroke.setStrokeWidth(2.8f * dp);
                    canvas.drawRoundRect(rect, radius, radius, stroke);
                    if (!mark.label.isEmpty()) {
                        drawLabel(canvas, mark.label, rect.centerX(), rect.top - 6f * dp, base, alpha, width, height);
                    }
                    break;
                }
                case LiveDsl.ARROW:
                case LiveDsl.LINE: {
                    double dx = x2 - x;
                    double dy = y2 - y;
                    double len = Math.sqrt(dx * dx + dy * dy);
                    if (len < 2) break;
                    boolean arrow = LiveDsl.ARROW.equals(mark.kind);
                    float ux = (float) (dx / len);
                    float uy = (float) (dy / len);
                    float sx = x + ux * 10f * dp;
                    float sy = y + uy * 10f * dp;
                    float ex = x2 - (arrow ? ux * 14f * dp : 0f);
                    float ey = y2 - (arrow ? uy * 14f * dp : 0f);
                    stroke.setColor(white);
                    stroke.setStrokeWidth(7f * dp);
                    canvas.drawLine(sx, sy, ex, ey, stroke);
                    fill.setColor(white);
                    canvas.drawCircle(sx, sy, 6f * dp, fill);
                    stroke.setColor(base);
                    stroke.setStrokeWidth(3.2f * dp);
                    canvas.drawLine(sx, sy, ex, ey, stroke);
                    fill.setColor(base);
                    canvas.drawCircle(sx, sy, 4f * dp, fill);
                    if (arrow) {
                        float head = 17f * dp;
                        float wing = 10f * dp;
                        float bx = x2 - ux * head;
                        float by = y2 - uy * head;
                        android.graphics.Path path = new android.graphics.Path();
                        path.moveTo(x2, y2);
                        path.lineTo(bx - uy * wing, by + ux * wing);
                        path.lineTo(bx + uy * wing, by - ux * wing);
                        path.close();
                        fill.setColor(white);
                        canvas.drawPath(path, fill);
                        fill.setColor(base);
                        float h2 = 12f * dp;
                        float w2 = 7f * dp;
                        float bx2 = x2 - ux * h2;
                        float by2 = y2 - uy * h2;
                        android.graphics.Path inner = new android.graphics.Path();
                        inner.moveTo(x2, y2);
                        inner.lineTo(bx2 - uy * w2, by2 + ux * w2);
                        inner.lineTo(bx2 + uy * w2, by2 - ux * w2);
                        inner.close();
                        canvas.drawPath(inner, fill);
                    }
                    if (!mark.label.isEmpty()) {
                        drawLabel(canvas, mark.label, (sx + ex) / 2f, (sy + ey) / 2f - 8f * dp,
                                base, alpha, width, height);
                    }
                    break;
                }
                case LiveDsl.LABEL: {
                    drawLabel(canvas, mark.label.isEmpty() ? "重点" : mark.label, x, y, base, alpha, width, height, true);
                    break;
                }
                case LiveDsl.TAPMARK:
                default: {
                    float progress = Math.min(1f, (age % 900L) / 780f);
                    float r = (14f + 32f * progress) * dp;
                    int ringColor = Color.argb(Math.round(255 * alpha * (1f - progress)), Color.red(mark.color),
                            Color.green(mark.color), Color.blue(mark.color));
                    stroke.setColor(white);
                    stroke.setStrokeWidth(5f * dp);
                    canvas.drawCircle(x, y, r, stroke);
                    stroke.setColor(ringColor);
                    stroke.setStrokeWidth(3f * dp);
                    canvas.drawCircle(x, y, r, stroke);
                    fill.setColor(base);
                    canvas.drawCircle(x, y, 6f * dp, fill);
                    fill.setColor(white);
                    canvas.drawCircle(x, y, 2.4f * dp, fill);
                    if (!mark.label.isEmpty()) {
                        drawLabel(canvas, mark.label, x, y + 24f * dp, base, alpha, width, height);
                    }
                    break;
                }
            }
        }

        private void radiusCircle(Canvas canvas, float x, float y, float r, int base, int white, float dp) {
            fill.setColor(Color.argb(30, Color.red(base), Color.green(base), Color.blue(base)));
            canvas.drawCircle(x, y, r, fill);
            stroke.setColor(white);
            stroke.setStrokeWidth(7f * dp);
            canvas.drawCircle(x, y, r, stroke);
            stroke.setColor(base);
            stroke.setStrokeWidth(3.2f * dp);
            canvas.drawCircle(x, y, r, stroke);
            fill.setColor(base);
            canvas.drawCircle(x, y, 4.5f * dp, fill);
        }

        private void drawLabel(Canvas canvas, String text, float anchorX, float anchorY, int color,
                               float alpha, int width, int height) {
            drawLabel(canvas, text, anchorX, anchorY, color, alpha, width, height, false);
        }

        private void drawLabel(Canvas canvas, String text, float anchorX, float anchorY, int color,
                               float alpha, int width, int height, boolean centeredOnAnchor) {
            float dp = density;
            String display = text == null ? "" : text.trim();
            if (display.isEmpty()) return;
            float maxText = Math.min(width * 0.72f, 290f * dp);
            CharSequence ellipsized = TextUtils.ellipsize(display, textPaint, maxText, TextUtils.TruncateAt.END);
            String shown = ellipsized.toString();
            textPaint.getFontMetrics(fontMetrics);
            float textH = fontMetrics.descent - fontMetrics.ascent;
            float padH = 9f * dp;
            float padV = 5.5f * dp;
            float boxW = textPaint.measureText(shown) + padH * 2;
            float boxH = textH + padV * 2;
            float left = anchorX - boxW / 2f;
            float top = centeredOnAnchor ? anchorY - boxH / 2f : anchorY - boxH;
            if (!centeredOnAnchor && top < dp * 4f) top = anchorY + 10f * dp;
            if (centeredOnAnchor) {
                // Draw a small anchor dot when the label is placed directly on a point.
                fill.setColor(Color.argb(Math.round(255 * alpha), Color.red(color), Color.green(color), Color.blue(color)));
                canvas.drawCircle(anchorX, anchorY, 5f * dp, fill);
                top = anchorY + 14f * dp;
            }
            left = Math.max(dp * 6f, Math.min(width - boxW - dp * 6f, left));
            top = Math.max(dp * 6f, Math.min(height - boxH - dp * 8f, top));
            RectF box = new RectF(left, top, left + boxW, top + boxH);
            int boxColor = Color.argb(Math.round(246 * alpha), 255, 251, 244);
            fill.setColor(boxColor);
            canvas.drawRoundRect(box, 11f * dp, 11f * dp, fill);
            stroke.setColor(Color.argb(Math.round(255 * alpha), Color.red(color), Color.green(color), Color.blue(color)));
            stroke.setStrokeWidth(1.8f * dp);
            canvas.drawRoundRect(box, 11f * dp, 11f * dp, stroke);
            textPaint.setColor(Color.argb(Math.round(255 * alpha), 43, 38, 28));
            float baseline = box.centerY() - (fontMetrics.ascent + fontMetrics.descent) / 2f;
            canvas.drawText(shown, box.left + padH, baseline, textPaint);
        }
    }
}
