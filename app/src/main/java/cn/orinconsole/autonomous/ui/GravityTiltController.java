package cn.orinconsole.autonomous.ui;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

/**
 * Clean-room proportional gravity/tilt controller for Mecanum omnidirectional cockpit.
 *
 * Design highlights (fixing legacy 0.3.7 accelerometer >15 m/s^2 bug & 50Hz WebSocket lag):
 * 1. Uses Sensor.TYPE_GRAVITY with low-pass Sensor.TYPE_ACCELEROMETER fallback.
 * 2. Remaps sensor axes by active Display rotation (ROTATION_0 / 90 / 180 / 270) so flipping
 *    the phone in sensorLandscape never inverts forward/backward or left/right motion.
 * 3. Captures user's natural holding posture as zero baseline on activation (or manual re-zero),
 *    working seamlessly whether the phone is held flat (0 deg), angled (30 deg), or vertical (80 deg).
 * 4. Smooth proportional ramp from 6.5 deg deadzone to 24.0 deg full scale, throttled to 15 Hz
 *    (66 ms) with zero-state deduplication so rosbridge WebSocket stays zero-lag.
 */
public final class GravityTiltController implements SensorEventListener {

    public interface TiltDriveListener {
        /**
         * @param forwardRatio    [-1.0 .. +1.0], +1.0 = forward (+linear.x), -1.0 = backward
         * @param leftStrafeRatio [-1.0 .. +1.0], +1.0 = left strafe (+linear.y), -1.0 = right strafe
         * @param netPitchDeg     relative forward/back tilt in degrees (+ = forward)
         * @param netRollDeg      relative right/left tilt in degrees (+ = right)
         */
        void onTiltVector(double forwardRatio, double leftStrafeRatio, double netPitchDeg, double netRollDeg);
    }

    private static final double DEADZONE_DEG = 6.5;
    private static final double FULL_SCALE_DEG = 24.0;
    private static final long PUBLISH_INTERVAL_MS = 66L; // ~15 Hz zero-lag rate limit
    private static final float LOW_PASS_ALPHA = 0.35f;

    private final Context context;
    private final SensorManager sensorManager;
    private final Sensor tiltSensor;
    private final boolean usingRawAccelerometer;
    private final TiltDriveListener listener;

    private boolean active = false;
    private boolean filterPrimed = false;
    private boolean baselineCaptured = false;
    private boolean lastWasZero = false;
    private long lastEmitElapsedMs = 0L;

    private float filtX = 0f;
    private float filtY = 0f;
    private float filtZ = 0f;

    private double baselineForwardDeg = 0.0;
    private double baselineRightDeg = 0.0;
    private double lastForwardDeg = 0.0;
    private double lastRightDeg = 0.0;

    public GravityTiltController(Context activityOrUiContext, TiltDriveListener listener) {
        this.context = activityOrUiContext;
        this.listener = listener;
        Context appCtx = activityOrUiContext.getApplicationContext();
        this.sensorManager = (SensorManager) appCtx.getSystemService(Context.SENSOR_SERVICE);
        Sensor gravity = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY) : null;
        if (gravity != null) {
            this.tiltSensor = gravity;
            this.usingRawAccelerometer = false;
        } else {
            this.tiltSensor = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
            this.usingRawAccelerometer = true;
        }
    }

    public boolean isSupported() {
        return sensorManager != null && tiltSensor != null;
    }

    public boolean isActive() {
        return active;
    }

    public boolean start() {
        if (!isSupported()) {
            return false;
        }
        if (active) {
            recalibrateZero();
            return true;
        }
        filterPrimed = false;
        baselineCaptured = false;
        lastWasZero = false;
        lastEmitElapsedMs = 0L;
        boolean ok = sensorManager.registerListener(this, tiltSensor, SensorManager.SENSOR_DELAY_GAME);
        active = ok;
        return ok;
    }

    public void recalibrateZero() {
        if (filterPrimed) {
            baselineForwardDeg = clamp(lastForwardDeg, -82.0, 35.0);
            baselineRightDeg = clamp(lastRightDeg, -20.0, 20.0);
            baselineCaptured = true;
            lastWasZero = false;
            if (listener != null) {
                listener.onTiltVector(0.0, 0.0, 0.0, 0.0);
            }
            lastWasZero = true;
        } else {
            baselineCaptured = false;
        }
    }

    public void stop() {
        if (!active) {
            return;
        }
        active = false;
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!active || event == null || event.values == null || event.values.length < 3) {
            return;
        }
        float rx = event.values[0];
        float ry = event.values[1];
        float rz = event.values[2];

        if (!filterPrimed || !usingRawAccelerometer) {
            filtX = rx;
            filtY = ry;
            filtZ = rz;
            filterPrimed = true;
        } else {
            filtX += LOW_PASS_ALPHA * (rx - filtX);
            filtY += LOW_PASS_ALPHA * (ry - filtY);
            filtZ += LOW_PASS_ALPHA * (rz - filtZ);
        }

        // Map skyward reaction vector (filtX, filtY, filtZ) into active screen axes:
        // +upRight = screen right edge pointing skyward
        // +upTop   = screen top edge pointing skyward
        // +upFront = screen glass normal pointing skyward
        int rotation = currentScreenRotation();
        float upRight;
        float upTop;
        float upFront = filtZ;
        switch (rotation) {
            case Surface.ROTATION_90:
                upRight = -filtY;
                upTop = filtX;
                break;
            case Surface.ROTATION_180:
                upRight = -filtX;
                upTop = -filtY;
                break;
            case Surface.ROTATION_270:
                upRight = filtY;
                upTop = -filtX;
                break;
            case Surface.ROTATION_0:
            default:
                upRight = filtX;
                upTop = filtY;
                break;
        }

        // Continuous forward/back pitch (+ = top edge tilted forward/down) and right/left roll (+ = right edge down)
        double rawForwardDeg = Math.toDegrees(Math.atan2(-upTop, upFront));
        double rawRightDeg = Math.toDegrees(Math.atan2(-upRight, Math.max(1.5, Math.hypot(upTop, upFront))));
        lastForwardDeg = rawForwardDeg;
        lastRightDeg = rawRightDeg;

        if (!baselineCaptured) {
            baselineForwardDeg = clamp(rawForwardDeg, -82.0, 35.0);
            baselineRightDeg = clamp(rawRightDeg, -18.0, 18.0);
            baselineCaptured = true;
        }

        double netPitchDeg = normalizeAngleDelta(rawForwardDeg - baselineForwardDeg);
        double netRollDeg = rawRightDeg - baselineRightDeg;

        double forwardRatio = mapDeadzoneProportional(netPitchDeg);
        double rightRatio = mapDeadzoneProportional(netRollDeg);
        // ROS REP-103: +linear.y is left strafe, -linear.y is right strafe
        double leftStrafeRatio = -rightRatio;

        boolean isZero = (forwardRatio == 0.0 && leftStrafeRatio == 0.0);
        long nowMs = SystemClock.elapsedRealtime();

        if (isZero) {
            if (!lastWasZero) {
                lastWasZero = true;
                lastEmitElapsedMs = nowMs;
                if (listener != null) {
                    listener.onTiltVector(0.0, 0.0, netPitchDeg, netRollDeg);
                }
            }
            return;
        }

        if (nowMs - lastEmitElapsedMs < PUBLISH_INTERVAL_MS) {
            return;
        }
        lastWasZero = false;
        lastEmitElapsedMs = nowMs;
        if (listener != null) {
            listener.onTiltVector(forwardRatio, leftStrafeRatio, netPitchDeg, netRollDeg);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    private static double mapDeadzoneProportional(double deg) {
        double abs = Math.abs(deg);
        if (abs <= DEADZONE_DEG) {
            return 0.0;
        }
        double norm = (abs - DEADZONE_DEG) / (FULL_SCALE_DEG - DEADZONE_DEG);
        double clamped = Math.max(0.0, Math.min(1.0, norm));
        return Math.copySign(clamped, deg);
    }

    private static double normalizeAngleDelta(double deg) {
        while (deg > 180.0) {
            deg -= 360.0;
        }
        while (deg < -180.0) {
            deg += 360.0;
        }
        return deg;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    @SuppressWarnings("deprecation")
    private int currentScreenRotation() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                Display d = context.getDisplay();
                if (d != null) {
                    return d.getRotation();
                }
            }
        } catch (Exception ignored) {
        }
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null && wm.getDefaultDisplay() != null) {
            return wm.getDefaultDisplay().getRotation();
        }
        return Surface.ROTATION_90;
    }
}
