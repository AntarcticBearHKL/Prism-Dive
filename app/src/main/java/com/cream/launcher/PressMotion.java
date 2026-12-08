package com.cream.launcher;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/** A small press-and-release motion shared by every tappable surface. */
public final class PressMotion {

    private PressMotion() {
    }

    public static void attach(View view) {
        attach(view, 0.982f, 0.9f);
    }

    /** A stronger press for full-size actions such as pills. */
    public static void attach(View view, float pressScale, float pressAlpha) {
        if (view == null) return;
        final float scale = pressScale;
        final float alpha = pressAlpha;
        final int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        view.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private boolean pressed;

            @Override
            public boolean onTouch(View target, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        pressed = true;
                        target.animate().cancel();
                        target.animate()
                                .scaleX(scale)
                                .scaleY(scale)
                                .alpha(alpha)
                                .setDuration(70L)
                                .setInterpolator(new DecelerateInterpolator())
                                .start();
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (pressed
                                && (Math.abs(event.getX() - downX) > slop
                                || Math.abs(event.getY() - downY) > slop)) {
                            pressed = false;
                            release(target);
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (pressed) {
                            pressed = false;
                            release(target);
                        }
                        break;
                }
                return false;
            }
        });
    }

    private static void release(View view) {
        view.animate().cancel();
        view.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(190L)
                .setInterpolator(new OvershootInterpolator(1.15f))
                .start();
    }
}
