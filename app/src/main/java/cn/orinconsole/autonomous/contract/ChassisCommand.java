package cn.orinconsole.autonomous.contract;

import java.util.Locale;

/**
 * Planar 3-DOF robot velocity command (vx, vy in m/s; angularZ in rad/s).
 */
public final class ChassisCommand {
    public static final ChassisCommand STOP = new ChassisCommand(0.0, 0.0, 0.0);

    public final double linearX;
    public final double linearY;
    public final double angularZ;

    public ChassisCommand(double linearX, double linearY, double angularZ) {
        this.linearX = round2(linearX);
        this.linearY = round2(linearY);
        this.angularZ = round2(angularZ);
    }

    public boolean isZero() {
        return Math.abs(linearX) < 1e-4 && Math.abs(linearY) < 1e-4 && Math.abs(angularZ) < 1e-4;
    }

    public String summary() {
        return String.format(Locale.US, "Twist(%.2f, %.2f, %.2f)", linearX, linearY, angularZ);
    }

    private static double round2(double v) {
        if (Math.abs(v) < 1e-5) {
            return 0.0;
        }
        return Math.round(v * 100.0) / 100.0;
    }
}
