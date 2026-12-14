package cn.orinconsole.autonomous.contract;

import java.util.List;

/**
 * Clean-room domain boundary separating UI controllers from legacy vehicle wire details.
 */
public interface VehicleControlGateway {

    interface ConnectionListener {
        void onStateChanged(boolean connected, String statusText);
        void onServiceAck(ServiceAck ack);
    }

    interface DiscoveryCallback {
        void onDiscoveryFinished(List<VehicleEndpoint> endpoints, String summary);
    }

    List<ArmJointSpec> armJointSpecs();

    double scaleChassisSpeedMps(int speedPercent);

    void connect(VehicleEndpoint endpoint, ConnectionListener listener);

    void disconnect();

    boolean isConnected();

    VehicleEndpoint activeEndpoint();

    void discoverLanVehicles(DiscoveryCallback callback);

    void driveChassis(ChassisCommand command);

    void stopChassis();

    void moveSingleArmJoint(int hardwareServoId, int angleDeg, double durationSec);

    void resetArmToHome(int[] homeAnglesDeg);

    void enterMission(MissionKind mission, Callback<ServiceAck> callback);

    void exitMission(MissionKind mission, Callback<ServiceAck> callback);

    void setMissionRunning(MissionKind mission, boolean running, int lidarSubMode, Callback<ServiceAck> callback);

    void applyLidarParameters(double thresholdMeters, int scanAngleDeg, double speedMps, Callback<ServiceAck> callback);

    void pickNormalizedColor(MissionKind mission, double normX, double normY, Callback<ServiceAck> callback);

    void queryPickedColor(MissionKind mission, Callback<ServiceAck> callback);

    void selectPresetColor(MissionKind mission, String colorName, Callback<ServiceAck> callback);

    void clearTargetColor(MissionKind mission, Callback<ServiceAck> callback);

    void updateColorThreshold(MissionKind mission, double threshold, Callback<ServiceAck> callback);

    void syncVehicleClock(long epochMillis);

    int heartbeatCount();

    String primaryCameraStreamUrl(VehicleEndpoint endpoint);

    String primaryCameraSnapshotUrl(VehicleEndpoint endpoint);

    String missionStreamUrl(VehicleEndpoint endpoint, MissionKind mission);

    String missionSnapshotUrl(VehicleEndpoint endpoint, MissionKind mission);

    interface Callback<T> {
        void onResult(T value);
    }
}
