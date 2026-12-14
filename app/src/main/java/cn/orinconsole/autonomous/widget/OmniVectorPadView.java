package cn.orinconsole.autonomous.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import cn.orinconsole.autonomous.R;

/**
 * Custom omnidirectional vector joystick backed by our reused original VectorDrawables:
 * - R.drawable.bg_joystick_housing
 * - R.drawable.bg_joystick_dial
 *
 * Emits normalized ROS REP-103 planar ratios:
 * - forwardRatio in [-1, +1] (+1 = forward / screen up)
 * - leftStrafeRatio in [-1, +1] (+1 = strafe left / screen left)
 * Automatically snaps back and emits (0, 0) on finger release or cancel.
 */
public final class OmniVectorPadView extends View {

    public interface VectorListener {
        void onVectorChanged(double forwardRatio, double leftStrafeRatio, boolean active);
    }

    private final Drawable housingDrawable;
    private final Drawable dialDrawable;

    private float offsetX = 0f;
    private float offsetY = 0f;
    private VectorListener listener;

    public OmniVectorPadView(Context context) {
        this(context, null);
    }

    public OmniVectorPadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.housingDrawable = context.getDrawable(R.drawable.bg_joystick_housing);
        this.dialDrawable = context.getDrawable(R.drawable.bg_joystick_dial);
    }

    public void setVectorListener(VectorListener listener) {
        this.listener = listener;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        int size = Math.min(w, h);
        int left = (w - size) / 2;
        int top = (h - size) / 2;

        if (housingDrawable != null) {
            housingDrawable.setBounds(left, top, left + size, top + size);
            housingDrawable.draw(canvas);
        }

        if (dialDrawable != null) {
            int dialSize = Math.round(size * 0.56f);
            int cx = Math.round(w * 0.5f + offsetX);
            int cy = Math.round(h * 0.5f + offsetY);
            int dl = cx - dialSize / 2;
            int dt = cy - dialSize / 2;
            dialDrawable.setBounds(dl, dt, dl + dialSize, dt + dialSize);
            dialDrawable.draw(canvas);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) {
            return false;
        }
        int action = event.getActionMasked();
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float maxRadius = Math.max(1f, Math.min(cx, cy) * 0.44f);

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            float dx = event.getX() - cx;
            float dy = event.getY() - cy;
            float dist = (float) Math.hypot(dx, dy);
            if (dist > maxRadius) {
                float scale = maxRadius / dist;
                dx *= scale;
                dy *= scale;
            }
            this.offsetX = dx;
            this.offsetY = dy;
            invalidate();

            double normForward = clampUnit(-dy / maxRadius);
            double normLeftStrafe = clampUnit(-dx / maxRadius);
            if (Math.hypot(normForward, normLeftStrafe) < 0.08) {
                normForward = 0.0;
                normLeftStrafe = 0.0;
            }
            if (listener != null) {
                listener.onVectorChanged(normForward, normLeftStrafe, true);
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            resetToZero();
            performClick();
            return true;
        }
        return super.onTouchEvent(event);
    }

    public void resetToZero() {
        this.offsetX = 0f;
        this.offsetY = 0f;
        invalidate();
        if (listener != null) {
            listener.onVectorChanged(0.0, 0.0, false);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private static double clampUnit(double v) {
        return Math.max(-1.0, Math.min(1.0, v));
    }
}
