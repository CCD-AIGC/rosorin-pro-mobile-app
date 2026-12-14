package cn.orinconsole.autonomous.contract;

/**
 * Specification of one articulated manipulator joint in degrees.
 */
public final class ArmJointSpec {
    public final int slotIndex;
    public final int hardwareServoId;
    public final String label;
    public final int minDeg;
    public final int maxDeg;
    public final int homeDeg;

    public ArmJointSpec(int slotIndex, int hardwareServoId, String label, int minDeg, int maxDeg, int homeDeg) {
        this.slotIndex = slotIndex;
        this.hardwareServoId = hardwareServoId;
        this.label = label;
        this.minDeg = minDeg;
        this.maxDeg = maxDeg;
        this.homeDeg = homeDeg;
    }

    public int clamp(int candidateDeg) {
        return Math.max(minDeg, Math.min(maxDeg, candidateDeg));
    }
}
