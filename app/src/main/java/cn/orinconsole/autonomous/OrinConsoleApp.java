package cn.orinconsole.autonomous;

import android.app.Application;
import android.content.SharedPreferences;

import cn.orinconsole.autonomous.adapter.rosorin.RosOrinGatewayAdapter;
import cn.orinconsole.autonomous.adapter.rosorin.RosOrinWireProfile;
import cn.orinconsole.autonomous.contract.VehicleEndpoint;
import cn.orinconsole.autonomous.transport.WifiRouteBinder;

/**
 * Application container providing clean-room gateway, zero-popup Wi-Fi route binder,
 * and saved endpoint preferences.
 */
public final class OrinConsoleApp extends Application {

    private static final String PREFS_NAME = "orin_console_prefs";
    private static final String KEY_HOST = "vehicle_host";
    private static final String KEY_WS_PORT = "vehicle_ws_port";
    private static final String KEY_VIDEO_PORT = "vehicle_video_port";
    private static final String KEY_CHASSIS_SPEED_PCT = "chassis_speed_pct";
    private static final String KEY_COLOR_THRESHOLD = "vision_color_threshold";
    private static final String KEY_LIDAR_THRESHOLD_M = "lidar_threshold_m";
    private static final String KEY_LIDAR_SCAN_ANGLE_DEG = "lidar_scan_angle_deg";
    private static final String KEY_LIDAR_SPEED_MPS = "lidar_speed_mps";

    private WifiRouteBinder routeBinder;
    private RosOrinGatewayAdapter gateway;

    @Override
    public void onCreate() {
        super.onCreate();
        this.routeBinder = new WifiRouteBinder(this);
        this.routeBinder.start();
        this.gateway = new RosOrinGatewayAdapter(this.routeBinder);
        this.gateway.updateActiveEndpointOnly(loadSavedEndpoint());
    }

    public WifiRouteBinder routeBinder() {
        return routeBinder;
    }

    public RosOrinGatewayAdapter gateway() {
        return gateway;
    }

    public VehicleEndpoint loadSavedEndpoint() {
        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String host = sp.getString(KEY_HOST, RosOrinWireProfile.AP_GATEWAY_HOST);
        int wsPort = sp.getInt(KEY_WS_PORT, RosOrinWireProfile.DEFAULT_ROSBRIDGE_PORT);
        int videoPort = sp.getInt(KEY_VIDEO_PORT, RosOrinWireProfile.DEFAULT_VIDEO_PORT);
        return new VehicleEndpoint(host, wsPort, videoPort, host);
    }

    public void saveEndpoint(VehicleEndpoint endpoint) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_HOST, endpoint.host)
                .putInt(KEY_WS_PORT, endpoint.controlPort)
                .putInt(KEY_VIDEO_PORT, endpoint.videoPort)
                .apply();
        gateway.updateActiveEndpointOnly(endpoint);
    }

    public int loadChassisSpeedPercent() {
        int v = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getInt(KEY_CHASSIS_SPEED_PCT, 80);
        return Math.max(0, Math.min(100, v));
    }

    public void saveChassisSpeedPercent(int speedPct) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putInt(KEY_CHASSIS_SPEED_PCT, Math.max(0, Math.min(100, speedPct)))
                .apply();
    }

    public double loadColorThreshold() {
        float v = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getFloat(KEY_COLOR_THRESHOLD, 0.45f);
        return Math.max(0.05, Math.min(0.95, Math.round(v * 100.0) / 100.0));
    }

    public void saveColorThreshold(double threshold) {
        float clamped = (float) Math.max(0.05, Math.min(0.95, threshold));
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putFloat(KEY_COLOR_THRESHOLD, clamped)
                .apply();
    }

    public double loadLidarThresholdMeters() {
        float v = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getFloat(KEY_LIDAR_THRESHOLD_M, 0.85f);
        return Math.max(0.30, Math.min(1.50, Math.round(v * 100.0) / 100.0));
    }

    public int loadLidarScanAngleDeg() {
        int deg = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getInt(KEY_LIDAR_SCAN_ANGLE_DEG, 90);
        return Math.max(20, Math.min(90, deg));
    }

    public double loadLidarSpeedMps() {
        float v = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getFloat(KEY_LIDAR_SPEED_MPS, 0.38f);
        return Math.max(0.15, Math.min(0.60, Math.round(v * 100.0) / 100.0));
    }

    public void saveLidarParams(double thresholdMeters, int scanAngleDeg, double speedMps) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putFloat(KEY_LIDAR_THRESHOLD_M, (float) Math.max(0.30, Math.min(1.50, thresholdMeters)))
                .putInt(KEY_LIDAR_SCAN_ANGLE_DEG, Math.max(20, Math.min(90, scanAngleDeg)))
                .putFloat(KEY_LIDAR_SPEED_MPS, (float) Math.max(0.15, Math.min(0.60, speedMps)))
                .apply();
    }
}
