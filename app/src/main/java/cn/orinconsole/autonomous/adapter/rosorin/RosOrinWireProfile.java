package cn.orinconsole.autonomous.adapter.rosorin;

import cn.orinconsole.autonomous.contract.ArmJointSpec;
import cn.orinconsole.autonomous.contract.MissionKind;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Single isolated compatibility profile holding all ROSOrin Pro (Orin NX + ROS 2) wire constants.
 *
 * Every constant below was independently verified from two authorized artifacts:
 * 1. Official companion APK via REA 7 MCP + JADX Headless MCP 0.8.0 (see rea7-mcp-evidence/evidence-ledger.json)
 * 2. Authorized Orin NX ROS 2 vehicle source archive (src_ros2-main.zip)
 */
public final class RosOrinWireProfile {

    // Discovery & AP Hotspot (ev_7f36703d6bc847cc873a5623c25e124fbd59292e83fadd5c99c55170bdc51286,
    // ev_7d3a64216d0ad259accdae18c3f0db613a0491b1ccc7c452cd7e5f65f5bf3cf0)
    public static final int UDP_DISCOVERY_PORT = 9027;
    public static final String UDP_DISCOVERY_PROBE = "LOBOT_NET_DISCOVER";
    public static final String AP_GATEWAY_HOST = "192.168.149.1";
    public static final List<String> AP_SSID_PREFIXES = Collections.unmodifiableList(Arrays.asList("HW-", "WN-"));

    // Transport Ports (ev_39c2ff7f9ad8fa678b0e6d472c2a5cc719699efa0a77d15a73e2f26289baf864, bringup.launch.py:L36-L43)
    public static final int DEFAULT_ROSBRIDGE_PORT = 9090;
    public static final int DEFAULT_VIDEO_PORT = 8080;

    // Chassis Twist Topic (ev_b1c94eb2d5a0c1f90403655aca02e40bda162736fed57595c012d59b75ee6486, lidar_controller.py:L48)
    public static final String TOPIC_CHASSIS_TWIST = "/controller/cmd_vel";

    // 6-DOF Bus Servo Controller Topic (ev_90d87e0b8d2cf5c8ce53718f23228e4bad2fe98b1e8a599c9058e966ef26d06a,
    // controller_manager.py:L49,L82-L87, servo_controller.yaml)
    public static final String TOPIC_BUS_SERVO = "/servo_controller";
    public static final String SERVO_POSITION_UNIT = "deg";
    public static final double SERVO_STEP_DURATION_SEC = 0.2;
    public static final double SERVO_HOME_DURATION_SEC = 1.5;

    // Joint bounds & home pose verified from resetAllServo (ev_75e9ea36ea40b4a485e914d582752c0804e793669e91f7ef535333ccc380721d)
    // and servosMinus/servosPlus (ev_5f622783af30b5eca70520547e191fa69569536c140685e51d28661a7fca1af1)
    public static final List<ArmJointSpec> SIX_AXIS_SPECS = Collections.unmodifiableList(Arrays.asList(
            new ArmJointSpec(0, 1, "J1 底座/云台", -120, 120, 0),
            new ArmJointSpec(1, 2, "J2 大臂俯仰", -90, 90, -55),
            new ArmJointSpec(2, 3, "J3 小臂肘部", -120, 120, 84),
            new ArmJointSpec(3, 4, "J4 腕部俯仰", -100, 110, 84),
            new ArmJointSpec(4, 5, "J5 腕部旋转", -90, 90, 0),
            new ArmJointSpec(5, 10, "J6 夹爪(ID10)", 0, 120, 48)
    ));

    // Camera topics for web_video_server (ev_39c2ff7f9ad8fa678b0e6d472c2a5cc719699efa0a77d15a73e2f26289baf864,
    // line_following.py:L140,L209, object_tracking.py:L147,L214, self_driving.py:L60)
    public static final String TOPIC_PRIMARY_RGB = "/depth_cam/rgb0/image_raw";

    private RosOrinWireProfile() {
    }

    public static String rosNamespaceFor(MissionKind mission) {
        switch (mission) {
            case LIDAR_GUARD:
                return "lidar_app";
            case LINE_FOLLOW:
                return "line_following";
            case OBJECT_TRACK:
                return "object_tracking";
            case SELF_DRIVE:
                return "self_driving";
            default:
                throw new IllegalArgumentException("Unsupported mission: " + mission);
        }
    }

    public static String cameraTopicForMission(MissionKind mission) {
        switch (mission) {
            case LINE_FOLLOW:
                return "/line_following/image_result";
            case OBJECT_TRACK:
                return "/object_tracking/image_result";
            case SELF_DRIVE:
                return "/self_driving/image_result";
            case LIDAR_GUARD:
            default:
                return TOPIC_PRIMARY_RGB;
        }
    }

    /**
     * Verified speed mapping from convertSpeed(int) (ev_793180a0ba40a89aa4a1c0512ba873e3fa16f1fa6888a89693579af3df20187f).
     */
    public static double mapSpeedPercentToMps(int speedPercent) {
        int clamped = Math.max(0, Math.min(100, speedPercent));
        double raw = ((clamped * 0.4444444444444444d) + 0.55d) / 100.0d;
        return Math.round(raw * 100.0d) / 100.0d;
    }
}
