package cn.orinconsole.autonomous.adapter.rosorin;

import android.os.Handler;
import android.os.Looper;

import cn.orinconsole.autonomous.contract.ArmJointSpec;
import cn.orinconsole.autonomous.contract.ChassisCommand;
import cn.orinconsole.autonomous.contract.MissionKind;
import cn.orinconsole.autonomous.contract.ServiceAck;
import cn.orinconsole.autonomous.contract.VehicleControlGateway;
import cn.orinconsole.autonomous.contract.VehicleEndpoint;
import cn.orinconsole.autonomous.transport.Rfc6455WebSocketSession;
import cn.orinconsole.autonomous.transport.UdpLanProbe;
import cn.orinconsole.autonomous.transport.WifiRouteBinder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Clean-room implementation of VehicleControlGateway speaking rosbridge_v2 JSON
 * over Rfc6455WebSocketSession, using ONLY constants defined in RosOrinWireProfile.
 */
public final class RosOrinGatewayAdapter implements VehicleControlGateway {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "orin-heartbeat-sched");
        t.setDaemon(true);
        return t;
    });

    private final AtomicLong sessionSeq = new AtomicLong(0);
    private final AtomicInteger rpcSeq = new AtomicInteger(0);
    private final AtomicInteger heartbeatCounter = new AtomicInteger(0);
    private final Map<String, Callback<ServiceAck>> pendingCalls = new ConcurrentHashMap<>();

    private final WifiRouteBinder routeBinder;
    private volatile VehicleEndpoint currentEndpoint = new VehicleEndpoint(
            RosOrinWireProfile.AP_GATEWAY_HOST,
            RosOrinWireProfile.DEFAULT_ROSBRIDGE_PORT,
            RosOrinWireProfile.DEFAULT_VIDEO_PORT,
            "ROSOrin Pro AP"
    );
    private volatile Rfc6455WebSocketSession wsSession;
    private volatile ConnectionListener activeListener;
    private volatile ScheduledFuture<?> heartbeatTask;
    private volatile ScheduledFuture<?> reconnectTask;
    private volatile MissionKind heartbeatMission;

    public RosOrinGatewayAdapter(WifiRouteBinder routeBinder) {
        this.routeBinder = routeBinder;
    }

    @Override
    public List<ArmJointSpec> armJointSpecs() {
        return RosOrinWireProfile.SIX_AXIS_SPECS;
    }

    @Override
    public double scaleChassisSpeedMps(int speedPercent) {
        return RosOrinWireProfile.mapSpeedPercentToMps(speedPercent);
    }

    @Override
    public synchronized void connect(VehicleEndpoint endpoint, ConnectionListener listener) {
        this.currentEndpoint = endpoint;
        this.activeListener = listener;
        cancelReconnectTimer();
        stopHeartbeatLoop();
        pendingCalls.clear();

        if (this.routeBinder != null) {
            this.routeBinder.syncBindingForTargetHost(endpoint.host);
        }

        Rfc6455WebSocketSession prev = this.wsSession;
        if (prev != null) {
            prev.closeAsync();
        }

        final long myToken = sessionSeq.incrementAndGet();
        openSessionWithToken(endpoint, myToken);
    }

    private synchronized void openSessionWithToken(VehicleEndpoint endpoint, final long myToken) {
        if (sessionSeq.get() != myToken) {
            return;
        }
        if (this.routeBinder != null) {
            this.routeBinder.syncBindingForTargetHost(endpoint.host);
        }
        final Rfc6455WebSocketSession nextSession = new Rfc6455WebSocketSession(
                endpoint.host,
                endpoint.controlPort,
                "/",
                new Rfc6455WebSocketSession.EventHandler() {
                    @Override
                    public void onOpen() {
                        if (sessionSeq.get() != myToken) {
                            return;
                        }
                        cancelReconnectTimer();
                        driveChassis(ChassisCommand.STOP);
                        notifyConnection(true, "已连接 " + endpoint.wsUrl());
                    }

                    @Override
                    public void onTextMessage(String text) {
                        if (sessionSeq.get() != myToken) {
                            return;
                        }
                        handleInboundRosbridgeFrame(text);
                    }

                    @Override
                    public void onClosed(String reason) {
                        if (sessionSeq.get() != myToken) {
                            return;
                        }
                        stopHeartbeatLoop();
                        notifyConnection(false, "重连等待中: " + endpoint.host + ":" + endpoint.controlPort + " (" + reason + ")");
                        scheduleAutoReconnect(endpoint, myToken);
                    }
                }
        );
        this.wsSession = nextSession;
        nextSession.startAsync();
    }

    private synchronized void scheduleAutoReconnect(final VehicleEndpoint endpoint, final long myToken) {
        cancelReconnectTimer();
        this.reconnectTask = scheduler.schedule(() -> {
            synchronized (RosOrinGatewayAdapter.this) {
                if (sessionSeq.get() == myToken) {
                    openSessionWithToken(endpoint, myToken);
                }
            }
        }, 2200L, TimeUnit.MILLISECONDS);
    }

    private synchronized void cancelReconnectTimer() {
        ScheduledFuture<?> t = this.reconnectTask;
        this.reconnectTask = null;
        if (t != null) {
            t.cancel(false);
        }
    }

    @Override
    public synchronized void disconnect() {
        sessionSeq.incrementAndGet();
        cancelReconnectTimer();
        stopHeartbeatLoop();
        Rfc6455WebSocketSession cur = this.wsSession;
        this.wsSession = null;
        if (cur != null) {
            if (cur.isOpen()) {
                publishTwistInternal(cur, ChassisCommand.STOP);
            }
            cur.closeAsync();
        }
    }

    @Override
    public boolean isConnected() {
        Rfc6455WebSocketSession cur = this.wsSession;
        return cur != null && cur.isOpen();
    }

    @Override
    public VehicleEndpoint activeEndpoint() {
        return currentEndpoint;
    }

    public void updateActiveEndpointOnly(VehicleEndpoint endpoint) {
        this.currentEndpoint = endpoint;
    }

    @Override
    public void discoverLanVehicles(DiscoveryCallback callback) {
        final String currentHost = currentEndpoint != null ? currentEndpoint.host : RosOrinWireProfile.AP_GATEWAY_HOST;
        final int wsPort = currentEndpoint != null ? currentEndpoint.controlPort : RosOrinWireProfile.DEFAULT_ROSBRIDGE_PORT;
        final int videoPort = currentEndpoint != null ? currentEndpoint.videoPort : RosOrinWireProfile.DEFAULT_VIDEO_PORT;

        Thread scanWorker = new Thread(() -> {
            if (this.routeBinder != null) {
                this.routeBinder.syncBindingForTargetHost(currentHost);
            }
            Map<String, VehicleEndpoint> foundByIp = new LinkedHashMap<>();
            List<UdpLanProbe.Reply> replies = UdpLanProbe.probeTargets(
                    RosOrinWireProfile.UDP_DISCOVERY_PORT,
                    RosOrinWireProfile.UDP_DISCOVERY_PROBE,
                    Collections.singletonList(currentHost),
                    950
            );
            for (UdpLanProbe.Reply r : replies) {
                foundByIp.put(r.senderIp, new VehicleEndpoint(r.senderIp, wsPort, videoPort, r.payloadText + " @ " + r.senderIp));
            }
            // Also probe TCP :9090 directly on current host and AP 192.168.149.1 for legacy AP images that mute UDP 9027
            String[] tcpCandidates = new String[]{currentHost, RosOrinWireProfile.AP_GATEWAY_HOST};
            for (String cand : tcpCandidates) {
                if (cand != null && !cand.isEmpty() && !foundByIp.containsKey(cand)) {
                    if (UdpLanProbe.isTcpEndpointReachable(cand, wsPort, 600)) {
                        foundByIp.put(cand, new VehicleEndpoint(cand, wsPort, videoPort, "Rosbridge 在线网关 @ " + cand + ":" + wsPort));
                    }
                }
            }
            List<VehicleEndpoint> endpoints = new ArrayList<>(foundByIp.values());
            WifiRouteBinder.RouteSnapshot netSnap = this.routeBinder != null ? this.routeBinder.inspectCurrentState() : null;
            String summary;
            if (!endpoints.isEmpty()) {
                summary = "✓ 发现 " + endpoints.size() + " 台在线车机：" + endpoints.get(0).label;
            } else if (netSnap != null && !netSnap.wifiConnected) {
                summary = "⚠️ 未检测到车机：手机当前尚未连上车机 Wi-Fi（请先点「连车机 Wi-Fi」连接 HW-/WN-/OrinAuto-）";
            } else {
                summary = "未收到车机应答：请确认小车开机已满 50 秒（蜂鸣器已“滴”响），或直接点下方进入驾舱自动重连";
            }
            mainHandler.post(() -> callback.onDiscoveryFinished(endpoints, summary));
        }, "orin-udp-scan");
        scanWorker.setDaemon(true);
        scanWorker.start();
    }

    @Override
    public void driveChassis(ChassisCommand command) {
        Rfc6455WebSocketSession cur = this.wsSession;
        if (cur != null && cur.isOpen()) {
            publishTwistInternal(cur, command);
        }
    }

    @Override
    public void stopChassis() {
        driveChassis(ChassisCommand.STOP);
    }

    private void publishTwistInternal(Rfc6455WebSocketSession session, ChassisCommand cmd) {
        try {
            JSONObject linear = new JSONObject()
                    .put("x", cmd.linearX)
                    .put("y", cmd.linearY)
                    .put("z", 0.0);
            JSONObject angular = new JSONObject()
                    .put("x", 0.0)
                    .put("y", 0.0)
                    .put("z", cmd.angularZ);
            JSONObject msg = new JSONObject()
                    .put("linear", linear)
                    .put("angular", angular);
            JSONObject packet = new JSONObject()
                    .put("op", "publish")
                    .put("topic", RosOrinWireProfile.TOPIC_CHASSIS_TWIST)
                    .put("msg", msg);
            session.sendText(packet.toString());
        } catch (Exception ignored) {
        }
    }

    @Override
    public void moveSingleArmJoint(int hardwareServoId, int angleDeg, double durationSec) {
        Rfc6455WebSocketSession cur = this.wsSession;
        if (cur == null || !cur.isOpen()) {
            return;
        }
        try {
            JSONArray positions = new JSONArray()
                    .put(new JSONObject().put("id", hardwareServoId).put("position", angleDeg));
            JSONObject msg = new JSONObject()
                    .put("position_unit", RosOrinWireProfile.SERVO_POSITION_UNIT)
                    .put("duration", durationSec)
                    .put("position", positions);
            JSONObject packet = new JSONObject()
                    .put("op", "publish")
                    .put("topic", RosOrinWireProfile.TOPIC_BUS_SERVO)
                    .put("msg", msg);
            cur.sendText(packet.toString());
        } catch (Exception ignored) {
        }
    }

    @Override
    public void resetArmToHome(int[] homeAnglesDeg) {
        Rfc6455WebSocketSession cur = this.wsSession;
        if (cur == null || !cur.isOpen()) {
            return;
        }
        try {
            List<ArmJointSpec> specs = RosOrinWireProfile.SIX_AXIS_SPECS;
            JSONArray positions = new JSONArray();
            for (int i = 0; i < specs.size(); i++) {
                int deg = (homeAnglesDeg != null && i < homeAnglesDeg.length)
                        ? specs.get(i).clamp(homeAnglesDeg[i])
                        : specs.get(i).homeDeg;
                positions.put(new JSONObject()
                        .put("id", specs.get(i).hardwareServoId)
                        .put("position", deg));
            }
            JSONObject msg = new JSONObject()
                    .put("position_unit", RosOrinWireProfile.SERVO_POSITION_UNIT)
                    .put("duration", RosOrinWireProfile.SERVO_HOME_DURATION_SEC)
                    .put("position", positions);
            JSONObject packet = new JSONObject()
                    .put("op", "publish")
                    .put("topic", RosOrinWireProfile.TOPIC_BUS_SERVO)
                    .put("msg", msg);
            cur.sendText(packet.toString());
        } catch (Exception ignored) {
        }
    }

    @Override
    public void enterMission(MissionKind mission, Callback<ServiceAck> callback) {
        String ns = RosOrinWireProfile.rosNamespaceFor(mission);
        callService("/" + ns + "/enter", new JSONObject(), ack -> {
            if (ack.accepted) {
                startHeartbeatLoop(mission);
            }
            if (callback != null) {
                callback.onResult(ack);
            }
        });
    }

    @Override
    public void exitMission(MissionKind mission, Callback<ServiceAck> callback) {
        stopHeartbeatLoop();
        String ns = RosOrinWireProfile.rosNamespaceFor(mission);
        callService("/" + ns + "/exit", new JSONObject(), callback);
    }

    @Override
    public void setMissionRunning(MissionKind mission, boolean running, int lidarSubMode, Callback<ServiceAck> callback) {
        String ns = RosOrinWireProfile.rosNamespaceFor(mission);
        try {
            JSONObject args = new JSONObject();
            if (mission == MissionKind.LIDAR_GUARD) {
                // lidar_app/set_running uses interfaces/SetInt64 (0=stop, 1=avoid, 2=follow, 3=guard)
                args.put("data", running ? Math.max(1, lidarSubMode) : 0);
            } else {
                // line_following, object_tracking, self_driving use std_srvs/SetBool
                args.put("data", running);
            }
            callService("/" + ns + "/set_running", args, callback);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void applyLidarParameters(double thresholdMeters, int scanAngleDeg, double speedMps, Callback<ServiceAck> callback) {
        try {
            // Verified against lidar_controller.py:L130-L141:
            // 0.3 <= threshold <= 1.5, 0 <= scan_angle <= 90, speed > 0
            double safeThreshold = Math.max(0.30, Math.min(1.50, Math.round(thresholdMeters * 100.0) / 100.0));
            int safeScanAngle = Math.max(0, Math.min(90, scanAngleDeg));
            double safeSpeed = Math.max(0.05, Math.min(0.65, Math.round(speedMps * 100.0) / 100.0));
            JSONArray list = new JSONArray()
                    .put(safeThreshold)
                    .put(safeScanAngle)
                    .put(safeSpeed);
            JSONObject args = new JSONObject().put("data", list);
            callService("/lidar_app/set_param", args, callback);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void pickNormalizedColor(MissionKind mission, double normX, double normY, Callback<ServiceAck> callback) {
        if (!mission.supportsColorPicking) {
            return;
        }
        String ns = RosOrinWireProfile.rosNamespaceFor(mission);
        try {
            double rx = Math.max(0.0, Math.min(1.0, Math.round(normX * 10000.0) / 10000.0));
            double ry = Math.max(0.0, Math.min(1.0, Math.round(normY * 10000.0) / 10000.0));
            JSONObject pt = new JSONObject().put("x", rx).put("y", ry).put("z", 0.0);
            JSONObject args = new JSONObject().put("data", pt);
            callService("/" + ns + "/set_target_color", args, callback);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void queryPickedColor(MissionKind mission, Callback<ServiceAck> callback) {
        if (!mission.supportsColorPicking) {
            return;
        }
        String ns = RosOrinWireProfile.rosNamespaceFor(mission);
        callService("/" + ns + "/get_target_color", new JSONObject(), callback);
    }

    @Override
    public void selectPresetColor(MissionKind mission, String colorName, Callback<ServiceAck> callback) {
        if (!mission.supportsColorPicking) {
            return;
        }
        String ns = RosOrinWireProfile.rosNamespaceFor(mission);
        try {
            JSONObject args = new JSONObject().put("data", colorName);
            callService("/" + ns + "/set_color", args, callback);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void clearTargetColor(MissionKind mission, Callback<ServiceAck> callback) {
        if (!mission.supportsColorPicking) {
            return;
        }
        String ns = RosOrinWireProfile.rosNamespaceFor(mission);
        try {
            JSONObject pt = new JSONObject().put("x", -1).put("y", -1).put("z", 0);
            JSONObject args = new JSONObject().put("data", pt);
            callService("/" + ns + "/set_target_color", args, callback);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void updateColorThreshold(MissionKind mission, double threshold, Callback<ServiceAck> callback) {
        if (!mission.supportsColorPicking) {
            return;
        }
        String ns = RosOrinWireProfile.rosNamespaceFor(mission);
        try {
            double rounded = Math.round(threshold * 100.0) / 100.0;
            JSONObject args = new JSONObject().put("data", rounded);
            callService("/" + ns + "/set_threshold", args, callback);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void syncVehicleClock(long epochMillis) {
        try {
            JSONObject args = new JSONObject().put("data", epochMillis);
            callService("/system/sync_clock", args, null);
        } catch (Exception ignored) {
        }
    }

    @Override
    public int heartbeatCount() {
        return heartbeatCounter.get();
    }

    @Override
    public String primaryCameraStreamUrl(VehicleEndpoint endpoint) {
        return endpoint.httpBaseUrl() + "/stream?topic=" + RosOrinWireProfile.TOPIC_PRIMARY_RGB;
    }

    @Override
    public String primaryCameraSnapshotUrl(VehicleEndpoint endpoint) {
        return endpoint.httpBaseUrl() + "/snapshot?topic=" + RosOrinWireProfile.TOPIC_PRIMARY_RGB;
    }

    @Override
    public String missionStreamUrl(VehicleEndpoint endpoint, MissionKind mission) {
        return endpoint.httpBaseUrl() + "/stream?topic=" + RosOrinWireProfile.cameraTopicForMission(mission);
    }

    @Override
    public String missionSnapshotUrl(VehicleEndpoint endpoint, MissionKind mission) {
        return endpoint.httpBaseUrl() + "/snapshot?topic=" + RosOrinWireProfile.cameraTopicForMission(mission);
    }

    private synchronized void startHeartbeatLoop(MissionKind mission) {
        stopHeartbeatLoop();
        heartbeatCounter.set(0);
        this.heartbeatMission = mission;
        final String servicePath = "/" + RosOrinWireProfile.rosNamespaceFor(mission) + "/heartbeat";
        this.heartbeatTask = scheduler.scheduleAtFixedRate(() -> {
            if (!isConnected() || heartbeatMission != mission) {
                return;
            }
            try {
                // Verified std_srvs/SetBool heartbeat contract (common.py:L72, ev_a9edd81d7a6122d565f5af2436fa1534be958eaf4234f56cbd6f05aab5b0d67d)
                JSONObject args = new JSONObject().put("data", true);
                callService(servicePath, args, ack -> {
                    if (ack.accepted) {
                        heartbeatCounter.incrementAndGet();
                    }
                });
            } catch (Exception ignored) {
            }
        }, 200L, 1000L, TimeUnit.MILLISECONDS);
    }

    private synchronized void stopHeartbeatLoop() {
        this.heartbeatMission = null;
        ScheduledFuture<?> task = this.heartbeatTask;
        this.heartbeatTask = null;
        if (task != null) {
            task.cancel(false);
        }
    }

    private void callService(String serviceName, JSONObject args, Callback<ServiceAck> callback) {
        String id = "rpc-" + rpcSeq.incrementAndGet();
        Rfc6455WebSocketSession cur = this.wsSession;
        if (cur == null || !cur.isOpen()) {
            ServiceAck offlineAck = new ServiceAck(id, serviceName, false, "WebSocket 未连接");
            dispatchAck(offlineAck, callback);
            return;
        }
        if (callback != null) {
            pendingCalls.put(id, callback);
        }
        try {
            JSONObject req = new JSONObject()
                    .put("op", "call_service")
                    .put("id", id)
                    .put("service", serviceName)
                    .put("args", args != null ? args : new JSONObject());
            if (!cur.sendText(req.toString())) {
                pendingCalls.remove(id);
                dispatchAck(new ServiceAck(id, serviceName, false, "发送队列已满或连接已关闭"), callback);
            }
        } catch (Exception e) {
            pendingCalls.remove(id);
            dispatchAck(new ServiceAck(id, serviceName, false, e.getMessage()), callback);
        }
    }

    private void handleInboundRosbridgeFrame(String rawJson) {
        try {
            JSONObject obj = new JSONObject(rawJson);
            if (!"service_response".equals(obj.optString("op"))) {
                return;
            }
            String id = obj.optString("id", "");
            String service = obj.optString("service", "");
            // Strict check of BOTH outer rosbridge result AND inner ROS 2 values.success
            boolean outerResult = obj.optBoolean("result", true);
            JSONObject values = obj.optJSONObject("values");
            boolean innerSuccess = true;
            String message = "";
            if (values != null) {
                if (values.has("success")) {
                    innerSuccess = values.optBoolean("success", true);
                }
                message = values.optString("message", "");
            } else if (obj.has("values") && !outerResult) {
                message = String.valueOf(obj.opt("values"));
            }
            // Factory lidar_controller.py:L143-L148 omits `response.success = True` when parameters succeed,
            // returning outerResult=true, values.success=false, values.message="". Validation errors always set message.
            if ("/lidar_app/set_param".equals(service) && outerResult && !innerSuccess && message.trim().isEmpty()) {
                innerSuccess = true;
                message = "雷达参数已更新";
            }
            boolean accepted = outerResult && innerSuccess;
            if (!accepted && message.isEmpty()) {
                message = !outerResult ? "rosbridge outer result=false" : "service values.success=false";
            }
            ServiceAck ack = new ServiceAck(id, service, accepted, message);
            Callback<ServiceAck> cb = pendingCalls.remove(id);
            dispatchAck(ack, cb);
        } catch (Exception ignored) {
        }
    }

    private void dispatchAck(ServiceAck ack, Callback<ServiceAck> callback) {
        mainHandler.post(() -> {
            if (callback != null) {
                callback.onResult(ack);
            }
            ConnectionListener listener = this.activeListener;
            if (listener != null) {
                listener.onServiceAck(ack);
            }
        });
    }

    private void notifyConnection(boolean connected, String statusText) {
        mainHandler.post(() -> {
            ConnectionListener listener = this.activeListener;
            if (listener != null) {
                listener.onStateChanged(connected, statusText);
            }
        });
    }
}
