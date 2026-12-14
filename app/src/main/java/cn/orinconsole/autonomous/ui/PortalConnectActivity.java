package cn.orinconsole.autonomous.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import cn.orinconsole.autonomous.OrinConsoleApp;
import cn.orinconsole.autonomous.R;
import cn.orinconsole.autonomous.adapter.rosorin.RosOrinWireProfile;
import cn.orinconsole.autonomous.contract.MissionKind;
import cn.orinconsole.autonomous.contract.VehicleEndpoint;
import cn.orinconsole.autonomous.transport.WifiRouteBinder;

import java.util.List;

/**
 * Clean-room connection portal supporting automatic Wi-Fi process route binding
 * (bypassing 5G cellular data on no-internet robot hotspots), AP direct gateway,
 * TCP :9090 reachability check, and UDP 9027 LAN vehicle discovery.
 */
public final class PortalConnectActivity extends Activity {

    public static final String EXTRA_HOST = "extra_host";
    public static final String EXTRA_WS_PORT = "extra_ws_port";
    public static final String EXTRA_VIDEO_PORT = "extra_video_port";
    public static final String EXTRA_MISSION = "extra_mission";

    private EditText hostInput;
    private EditText wsPortInput;
    private EditText videoPortInput;
    private TextView wifiRouteView;
    private TextView statusView;
    private LinearLayout discoveredContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_portal_connect);

        hostInput = findViewById(R.id.input_vehicle_host);
        wsPortInput = findViewById(R.id.input_ws_port);
        videoPortInput = findViewById(R.id.input_video_port);
        wifiRouteView = findViewById(R.id.txt_wifi_route_status);
        statusView = findViewById(R.id.txt_discovery_status);
        discoveredContainer = findViewById(R.id.container_discovered_nodes);

        OrinConsoleApp app = (OrinConsoleApp) getApplication();
        VehicleEndpoint saved = app.loadSavedEndpoint();
        applyIntentOverridesIfPresent(saved);

        findViewById(R.id.btn_open_wifi_settings).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
            } catch (Exception ignored) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });

        Button btnAp = findViewById(R.id.btn_preset_ap);
        btnAp.setOnClickListener(v -> {
            hostInput.setText(RosOrinWireProfile.AP_GATEWAY_HOST);
            wsPortInput.setText(String.valueOf(RosOrinWireProfile.DEFAULT_ROSBRIDGE_PORT));
            videoPortInput.setText(String.valueOf(RosOrinWireProfile.DEFAULT_VIDEO_PORT));
            statusView.setText("已填入车机热点网关 " + RosOrinWireProfile.AP_GATEWAY_HOST + " · 可直接点下方进入驾舱");
            statusView.setTextColor(Color.parseColor("#1D78B8"));
        });

        Button btnLoopback = findViewById(R.id.btn_preset_loopback);
        btnLoopback.setOnClickListener(v -> {
            hostInput.setText("127.0.0.1");
            wsPortInput.setText(String.valueOf(RosOrinWireProfile.DEFAULT_ROSBRIDGE_PORT));
            videoPortInput.setText(String.valueOf(RosOrinWireProfile.DEFAULT_VIDEO_PORT));
            statusView.setText("已切换至本地回环 127.0.0.1 (适配 adb reverse 调试)");
            statusView.setTextColor(Color.parseColor("#1D78B8"));
        });

        Button btnScan = findViewById(R.id.btn_scan_lan);
        btnScan.setOnClickListener(v -> triggerUdpDiscovery());

        Button btnCockpit = findViewById(R.id.btn_launch_cockpit);
        btnCockpit.setOnClickListener(v -> openCockpit());

        Button btnMissions = findViewById(R.id.btn_launch_missions);
        btnMissions.setOnClickListener(v -> openMission(MissionKind.LIDAR_GUARD));

        findViewById(R.id.btn_quick_lidar).setOnClickListener(v -> openMission(MissionKind.LIDAR_GUARD));
        findViewById(R.id.btn_quick_line).setOnClickListener(v -> openMission(MissionKind.LINE_FOLLOW));
        findViewById(R.id.btn_quick_track).setOnClickListener(v -> openMission(MissionKind.OBJECT_TRACK));
        findViewById(R.id.btn_quick_drive).setOnClickListener(v -> openMission(MissionKind.SELF_DRIVE));

        ImageButton btnInfo = findViewById(R.id.btn_portal_info);
        btnInfo.setOnClickListener(v -> showArchitectureDialog());
    }

    @Override
    protected void onResume() {
        super.onResume();
        OrinConsoleApp app = (OrinConsoleApp) getApplication();
        app.routeBinder().setStatusListener(this::renderWifiRouteSnapshot);
        app.routeBinder().refreshNow();
    }

    @Override
    protected void onPause() {
        ((OrinConsoleApp) getApplication()).routeBinder().setStatusListener(null);
        super.onPause();
    }

    private void renderWifiRouteSnapshot(WifiRouteBinder.RouteSnapshot snap) {
        if (wifiRouteView == null || snap == null) {
            return;
        }
        wifiRouteView.setText(snap.humanSummary());
        if (snap.wifiConnected && snap.processBoundToWifi) {
            wifiRouteView.setTextColor(Color.parseColor("#06845C"));
        } else if (snap.wifiConnected) {
            wifiRouteView.setTextColor(Color.parseColor("#1D78B8"));
        } else {
            wifiRouteView.setTextColor(Color.parseColor("#B45309"));
        }
    }

    private void applyIntentOverridesIfPresent(VehicleEndpoint fallback) {
        Intent in = getIntent();
        String host = in != null && in.hasExtra(EXTRA_HOST) ? in.getStringExtra(EXTRA_HOST) : fallback.host;
        int ws = in != null ? in.getIntExtra(EXTRA_WS_PORT, fallback.controlPort) : fallback.controlPort;
        int vid = in != null ? in.getIntExtra(EXTRA_VIDEO_PORT, fallback.videoPort) : fallback.videoPort;
        hostInput.setText(host);
        wsPortInput.setText(String.valueOf(ws));
        videoPortInput.setText(String.valueOf(vid));
    }

    private VehicleEndpoint readAndPersistEndpoint() {
        String host = hostInput.getText().toString().trim();
        if (host.isEmpty()) {
            host = RosOrinWireProfile.AP_GATEWAY_HOST;
        }
        int wsPort = parsePort(wsPortInput.getText().toString(), RosOrinWireProfile.DEFAULT_ROSBRIDGE_PORT);
        int videoPort = parsePort(videoPortInput.getText().toString(), RosOrinWireProfile.DEFAULT_VIDEO_PORT);
        VehicleEndpoint ep = new VehicleEndpoint(host, wsPort, videoPort, host);
        ((OrinConsoleApp) getApplication()).saveEndpoint(ep);
        return ep;
    }

    private void triggerUdpDiscovery() {
        VehicleEndpoint current = readAndPersistEndpoint();
        statusView.setText("正在探测 UDP 9027 广播与车机网关 :9090 连通性…");
        statusView.setTextColor(Color.parseColor("#1D78B8"));
        discoveredContainer.removeAllViews();

        ((OrinConsoleApp) getApplication()).gateway().discoverLanVehicles((List<VehicleEndpoint> endpoints, String summary) -> {
            statusView.setText(summary);
            statusView.setTextColor(endpoints.isEmpty() ? Color.parseColor("#B45309") : Color.parseColor("#06845C"));
            discoveredContainer.removeAllViews();
            for (VehicleEndpoint ep : endpoints) {
                Button item = new Button(this);
                item.setAllCaps(false);
                item.setMinWidth(0);
                item.setMinimumWidth(0);
                item.setMinHeight(0);
                item.setMinimumHeight(0);
                item.setText("选用在线节点: " + ep.label);
                item.setTextSize(12f);
                item.setTextColor(Color.parseColor("#1D78B8"));
                item.setBackgroundResource(R.drawable.bg_chip_button);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(38)
                );
                lp.topMargin = dp(6);
                item.setLayoutParams(lp);
                item.setOnClickListener(v -> {
                    hostInput.setText(ep.host);
                    wsPortInput.setText(String.valueOf(current.controlPort));
                    videoPortInput.setText(String.valueOf(current.videoPort));
                    statusView.setText("✓ 已填入在线车机 IP: " + ep.host + " · 点击下方进入工作台");
                    statusView.setTextColor(Color.parseColor("#06845C"));
                });
                discoveredContainer.addView(item);
            }
        });
    }

    private void openCockpit() {
        VehicleEndpoint ep = readAndPersistEndpoint();
        Intent intent = new Intent(this, CockpitControlActivity.class);
        intent.putExtra(EXTRA_HOST, ep.host);
        intent.putExtra(EXTRA_WS_PORT, ep.controlPort);
        intent.putExtra(EXTRA_VIDEO_PORT, ep.videoPort);
        startActivity(intent);
    }

    private void openMission(MissionKind kind) {
        VehicleEndpoint ep = readAndPersistEndpoint();
        Intent intent = new Intent(this, AutonomousMissionActivity.class);
        intent.putExtra(EXTRA_HOST, ep.host);
        intent.putExtra(EXTRA_WS_PORT, ep.controlPort);
        intent.putExtra(EXTRA_VIDEO_PORT, ep.videoPort);
        intent.putExtra(EXTRA_MISSION, kind.name());
        startActivity(intent);
    }

    private void showArchitectureDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Orin 自主智控台 v1.3.0 · 北京工业大学定制版")
                .setMessage("• 包名: cn.orinconsole.autonomous (v1.3.0 工大浅蓝版)\n"
                        + "• 自动路由: WifiRouteBinder 自动绕过 5G 绑定无外网车机 Wi-Fi\n"
                        + "• 重力控车: 6.5°死区~24°满速比例无极控速 (15Hz防延迟 + 姿态零点校准)\n"
                        + "• 实景视觉: 进入页面自动激活节点、支持准星拖动取色与 get_target_color 闭环校验\n"
                        + "• 雷达快跟: 严格对齐 0~90° 扫描角契约并支持跟随速度滑条调节\n"
                        + "• 兼容范围: 同时支持原厂旧车机与 OrinAutonomousVehicle 独立新车机")
                .setPositiveButton("确定", null)
                .show();
    }

    private static int parsePort(String raw, int fallback) {
        try {
            int p = Integer.parseInt(raw.trim());
            return (p > 0 && p <= 65535) ? p : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
