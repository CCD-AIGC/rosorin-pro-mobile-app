package cn.orinconsole.autonomous.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import cn.orinconsole.autonomous.OrinConsoleApp;
import cn.orinconsole.autonomous.R;
import cn.orinconsole.autonomous.adapter.rosorin.RosOrinGatewayAdapter;
import cn.orinconsole.autonomous.adapter.rosorin.RosOrinWireProfile;
import cn.orinconsole.autonomous.contract.ArmJointSpec;
import cn.orinconsole.autonomous.contract.ChassisCommand;
import cn.orinconsole.autonomous.contract.MissionKind;
import cn.orinconsole.autonomous.contract.ServiceAck;
import cn.orinconsole.autonomous.contract.VehicleControlGateway;
import cn.orinconsole.autonomous.contract.VehicleEndpoint;
import cn.orinconsole.autonomous.transport.SnapshotArchiver;
import cn.orinconsole.autonomous.widget.MjpegCanvasView;
import cn.orinconsole.autonomous.widget.OmniVectorPadView;

import java.util.List;
import java.util.Locale;

/**
 * Clean-room landscape robot cockpit driving omnidirectional Twist (manual vector pad +
 * proportional zero-lag Gravity Tilt mode), Joint 1 camera pan, 6-DOF bus servo arm
 * (deg, IDs 1..5, 10 + send-lock switch), live MJPEG video, and HTTP snapshot capture.
 */
public final class CockpitControlActivity extends Activity {

    private static final int JOINT_STEP_DEG = 5;

    private OrinConsoleApp app;
    private RosOrinGatewayAdapter gateway;
    private VehicleEndpoint endpoint;
    private GravityTiltController gravityController;

    private MjpegCanvasView videoCanvas;
    private OmniVectorPadView vectorPad;
    private TextView linkBadge;
    private TextView speedLabel;
    private TextView telemetryText;
    private LinearLayout topHud;
    private Button restoreHudBtn;
    private Button gravityToggleBtn;
    private Button gravityRezeroBtn;
    private LinearLayout armDrawer;
    private LinearLayout armJointsContainer;
    private Button armSendToggleBtn;

    private int speedPercent = 80;
    private double linearX = 0.0;
    private double linearY = 0.0;
    private double angularZ = 0.0;
    private double lastTiltPitchDeg = 0.0;
    private double lastTiltRollDeg = 0.0;
    private boolean gravityModeEnabled = false;
    private boolean armSendEnabled = true;
    private boolean initialArmHomedThisSession = false;
    private boolean immersiveFullscreen = false;

    private int[] jointAnglesDeg;
    private TextView[] jointValueViews;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_cockpit_control);

        this.app = (OrinConsoleApp) getApplication();
        this.gateway = app.gateway();
        this.endpoint = resolveEndpointFromIntent(app.loadSavedEndpoint());
        this.speedPercent = app.loadChassisSpeedPercent();
        app.saveEndpoint(this.endpoint);

        this.videoCanvas = findViewById(R.id.cockpit_video_canvas);
        this.vectorPad = findViewById(R.id.omni_vector_pad);
        this.linkBadge = findViewById(R.id.txt_cockpit_link_badge);
        this.speedLabel = findViewById(R.id.txt_speed_label);
        this.telemetryText = findViewById(R.id.txt_cockpit_telemetry);
        this.topHud = findViewById(R.id.cockpit_top_hud);
        this.restoreHudBtn = findViewById(R.id.btn_restore_hud);
        this.gravityToggleBtn = findViewById(R.id.btn_toggle_gravity);
        this.gravityRezeroBtn = findViewById(R.id.btn_gravity_rezero);
        this.armDrawer = findViewById(R.id.drawer_six_axis_arm);
        this.armJointsContainer = findViewById(R.id.container_arm_joints);
        this.armSendToggleBtn = findViewById(R.id.btn_arm_send_toggle);

        this.gravityController = new GravityTiltController(this, (forwardRatio, leftStrafeRatio, netPitchDeg, netRollDeg) ->
                runOnUiThread(() -> {
                    if (!gravityModeEnabled) {
                        return;
                    }
                    lastTiltPitchDeg = netPitchDeg;
                    lastTiltRollDeg = netRollDeg;
                    double maxSpeed = gateway.scaleChassisSpeedMps(speedPercent);
                    linearX = Math.round(forwardRatio * maxSpeed * 100.0) / 100.0;
                    linearY = Math.round(leftStrafeRatio * maxSpeed * 100.0) / 100.0;
                    pushCurrentTwist();
                })
        );

        initJointStateAndDrawer();
        bindTopBarControls();
        bindMotionAndPanControls();
        refreshTelemetryLabel();
    }

    @Override
    protected void onResume() {
        super.onResume();
        videoCanvas.bindStream(gateway.primaryCameraStreamUrl(endpoint));
        gateway.connect(endpoint, new VehicleControlGateway.ConnectionListener() {
            @Override
            public void onStateChanged(boolean connected, String statusText) {
                linkBadge.setText(statusText);
                linkBadge.setTextColor(connected ? Color.parseColor("#06845C") : Color.parseColor("#B45309"));
                if (connected && !initialArmHomedThisSession) {
                    initialArmHomedThisSession = true;
                    // Sync phone wall-clock epoch silently to offline Orin NX without moving physical arm on entry
                    gateway.syncVehicleClock(System.currentTimeMillis());
                }
            }

            @Override
            public void onServiceAck(ServiceAck ack) {
                // Cockpit primarily uses ROS topics; service responses are surfaced if any
            }
        });
    }

    @Override
    protected void onPause() {
        if (gravityModeEnabled) {
            setGravityMode(false, false);
        }
        emitChassisStop();
        videoCanvas.releaseStream();
        gateway.disconnect();
        super.onPause();
    }

    private VehicleEndpoint resolveEndpointFromIntent(VehicleEndpoint saved) {
        Intent in = getIntent();
        if (in == null || !in.hasExtra(PortalConnectActivity.EXTRA_HOST)) {
            return saved;
        }
        String host = in.getStringExtra(PortalConnectActivity.EXTRA_HOST);
        int ws = in.getIntExtra(PortalConnectActivity.EXTRA_WS_PORT, saved.controlPort);
        int vid = in.getIntExtra(PortalConnectActivity.EXTRA_VIDEO_PORT, saved.videoPort);
        return new VehicleEndpoint(host != null ? host : saved.host, ws, vid, host);
    }

    private void initJointStateAndDrawer() {
        List<ArmJointSpec> specs = gateway.armJointSpecs();
        jointAnglesDeg = new int[specs.size()];
        jointValueViews = new TextView[specs.size()];
        armJointsContainer.removeAllViews();

        for (int i = 0; i < specs.size(); i++) {
            final int slot = i;
            final ArmJointSpec spec = specs.get(i);
            jointAnglesDeg[i] = spec.homeDeg;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(31)
            );
            rlp.topMargin = dp(3);
            row.setLayoutParams(rlp);

            TextView nameTv = new TextView(this);
            nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f));
            nameTv.setText(spec.label);
            nameTv.setTextColor(Color.parseColor("#13375B"));
            nameTv.setTextSize(11f);
            nameTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);

            Button minusBtn = new Button(this);
            minusBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(30)));
            minusBtn.setBackgroundResource(R.drawable.bg_chip_button);
            minusBtn.setMinWidth(0);
            minusBtn.setMinimumWidth(0);
            minusBtn.setMinHeight(0);
            minusBtn.setMinimumHeight(0);
            minusBtn.setText("-");
            minusBtn.setTextColor(Color.parseColor("#13375B"));
            minusBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            minusBtn.setPadding(0, 0, 0, 0);
            minusBtn.setOnClickListener(v -> stepArmJoint(slot, -JOINT_STEP_DEG));

            TextView valTv = new TextView(this);
            valTv.setLayoutParams(new LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.WRAP_CONTENT));
            valTv.setGravity(Gravity.CENTER);
            valTv.setText(spec.homeDeg + "°");
            valTv.setTextColor(Color.parseColor("#1D78B8"));
            valTv.setTextSize(11.5f);
            valTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            jointValueViews[i] = valTv;

            Button plusBtn = new Button(this);
            plusBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(30)));
            plusBtn.setBackgroundResource(R.drawable.bg_chip_button);
            plusBtn.setMinWidth(0);
            plusBtn.setMinimumWidth(0);
            plusBtn.setMinHeight(0);
            plusBtn.setMinimumHeight(0);
            plusBtn.setText("+");
            plusBtn.setTextColor(Color.parseColor("#13375B"));
            plusBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            plusBtn.setPadding(0, 0, 0, 0);
            plusBtn.setOnClickListener(v -> stepArmJoint(slot, JOINT_STEP_DEG));

            row.addView(nameTv);
            row.addView(minusBtn);
            row.addView(valTv);
            row.addView(plusBtn);
            armJointsContainer.addView(row);
        }

        armSendToggleBtn.setOnClickListener(v -> {
            armSendEnabled = !armSendEnabled;
            armSendToggleBtn.setText(armSendEnabled ? "下发:开" : "下发:关");
            armSendToggleBtn.setTextColor(armSendEnabled ? Color.parseColor("#06845C") : Color.parseColor("#B45309"));
            Toast.makeText(
                    this,
                    armSendEnabled ? "已允许机械臂指令下发" : "已关闭下发开关：调节关节时机械臂将保持静止",
                    Toast.LENGTH_SHORT
            ).show();
        });

        Button resetBtn = findViewById(R.id.btn_arm_home_reset);
        resetBtn.setOnClickListener(v -> {
            if (!armSendEnabled) {
                Toast.makeText(this, "当前「下发:关」已锁止，机械臂保持静止", Toast.LENGTH_SHORT).show();
                return;
            }
            List<ArmJointSpec> s = gateway.armJointSpecs();
            for (int i = 0; i < s.size(); i++) {
                jointAnglesDeg[i] = s.get(i).homeDeg;
                jointValueViews[i].setText(jointAnglesDeg[i] + "°");
            }
            gateway.resetArmToHome(jointAnglesDeg);
            refreshTelemetryLabel();
            Toast.makeText(this, "已发送六轴归中复位 (0,-40,110,70,0,48)", Toast.LENGTH_SHORT).show();
        });
    }

    private void stepArmJoint(int slot, int deltaDeg) {
        if (!armSendEnabled) {
            Toast.makeText(this, "下发开关已关闭，机械臂保持静止", Toast.LENGTH_SHORT).show();
            return;
        }
        ArmJointSpec spec = gateway.armJointSpecs().get(slot);
        int next = spec.clamp(jointAnglesDeg[slot] + deltaDeg);
        jointAnglesDeg[slot] = next;
        if (jointValueViews[slot] != null) {
            jointValueViews[slot].setText(next + "°");
        }
        gateway.moveSingleArmJoint(spec.hardwareServoId, next, RosOrinWireProfile.SERVO_STEP_DURATION_SEC);
        refreshTelemetryLabel();
    }

    private void bindTopBarControls() {
        findViewById(R.id.btn_cockpit_back).setOnClickListener(v -> finish());

        SeekBar speedSeek = findViewById(R.id.seek_chassis_speed);
        speedSeek.setProgress(speedPercent);
        speedLabel.setText(String.format(Locale.US, "速度 %d%%", speedPercent));
        speedSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                speedPercent = progress;
                speedLabel.setText(String.format(Locale.US, "速度 %d%%", progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                app.saveChassisSpeedPercent(speedPercent);
            }
        });

        gravityToggleBtn.setOnClickListener(v -> setGravityMode(!gravityModeEnabled, true));
        gravityRezeroBtn.setOnClickListener(v -> {
            gravityController.recalibrateZero();
            emitChassisStop();
            Toast.makeText(this, "已按当前握持角度重新校准重力零点", Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btn_cockpit_to_mission).setOnClickListener(v -> {
            if (gravityModeEnabled) {
                setGravityMode(false, false);
            }
            Intent intent = new Intent(this, AutonomousMissionActivity.class);
            intent.putExtra(PortalConnectActivity.EXTRA_HOST, endpoint.host);
            intent.putExtra(PortalConnectActivity.EXTRA_WS_PORT, endpoint.controlPort);
            intent.putExtra(PortalConnectActivity.EXTRA_VIDEO_PORT, endpoint.videoPort);
            intent.putExtra(PortalConnectActivity.EXTRA_MISSION, MissionKind.LIDAR_GUARD.name());
            startActivity(intent);
        });

        findViewById(R.id.btn_toggle_arm_drawer).setOnClickListener(v -> {
            boolean visible = armDrawer.getVisibility() == View.VISIBLE;
            armDrawer.setVisibility(visible ? View.GONE : View.VISIBLE);
        });

        findViewById(R.id.btn_capture_snapshot).setOnClickListener(v -> {
            String snapUrl = gateway.primaryCameraSnapshotUrl(endpoint);
            SnapshotArchiver.captureAsync(this, snapUrl, videoCanvas.latestBitmap(), (ok, msg) ->
                    runOnUiThread(() -> {
                        linkBadge.setText(msg);
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                    })
            );
        });

        findViewById(R.id.btn_cockpit_fullscreen).setOnClickListener(v -> toggleImmersiveMode());

        findViewById(R.id.btn_cockpit_help).setOnClickListener(v ->
                new AlertDialog.Builder(this)
                        .setTitle("驾舱控制契约说明")
                        .setMessage("• 左下全向摇杆: /controller/cmd_vel (vx, vy)，松手自动归零急停\n"
                                + "• 顶栏「重力:开/关」: 开启时以当前握持角度为零点，前倾/后仰/左倾/右倾比例无极控速 (6.5°死区~24°满速, 15Hz防延迟)，关闭立即急停并恢复摇杆\n"
                                + "• 右下左旋/右旋键: 按住发角速度 wz，松手发送 0 急停\n"
                                + "• 底部云台左/右: 步进控制相机底座舵机 J1 (ID=1, ±5°)\n"
                                + "• 右侧机械臂面板: 含「下发:开/关」锁止开关与六轴归中")
                        .setPositiveButton("知道了", null)
                        .show()
        );

        findViewById(R.id.btn_cockpit_hide_hud).setOnClickListener(v -> {
            topHud.setVisibility(View.GONE);
            restoreHudBtn.setVisibility(View.VISIBLE);
        });

        restoreHudBtn.setOnClickListener(v -> {
            topHud.setVisibility(View.VISIBLE);
            restoreHudBtn.setVisibility(View.GONE);
        });
    }

    private void setGravityMode(boolean enable, boolean showToast) {
        if (enable) {
            if (!gravityController.isSupported()) {
                Toast.makeText(this, "当前设备不支持重力/加速度传感器", Toast.LENGTH_SHORT).show();
                return;
            }
            emitChassisStop();
            if (!gravityController.start()) {
                Toast.makeText(this, "重力传感器启动失败", Toast.LENGTH_SHORT).show();
                return;
            }
            gravityModeEnabled = true;
            lastTiltPitchDeg = 0.0;
            lastTiltRollDeg = 0.0;
            gravityToggleBtn.setText("重力:开");
            gravityToggleBtn.setTextColor(Color.parseColor("#06845C"));
            gravityRezeroBtn.setVisibility(View.VISIBLE);
            vectorPad.setEnabled(false);
            vectorPad.setAlpha(0.38f);
            refreshTelemetryLabel();
            if (showToast) {
                Toast.makeText(this, "重力控制已开启：以当前姿态为零点，轻倾手机即可控车；再点即停并恢复手动", Toast.LENGTH_SHORT).show();
            }
        } else {
            gravityModeEnabled = false;
            gravityController.stop();
            lastTiltPitchDeg = 0.0;
            lastTiltRollDeg = 0.0;
            gravityToggleBtn.setText("重力:关");
            gravityToggleBtn.setTextColor(Color.parseColor("#13375B"));
            gravityRezeroBtn.setVisibility(View.GONE);
            vectorPad.setEnabled(true);
            vectorPad.setAlpha(1.0f);
            emitChassisStop();
            if (showToast) {
                Toast.makeText(this, "已退出重力模式，恢复手动摇杆控制", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void bindMotionAndPanControls() {
        vectorPad.setVectorListener((forwardRatio, leftStrafeRatio, active) -> {
            if (gravityModeEnabled) {
                return;
            }
            if (!active) {
                linearX = 0.0;
                linearY = 0.0;
            } else {
                double maxSpeed = gateway.scaleChassisSpeedMps(speedPercent);
                linearX = forwardRatio * maxSpeed;
                linearY = leftStrafeRatio * maxSpeed;
            }
            pushCurrentTwist();
        });

        ImageButton spinLeftBtn = findViewById(R.id.btn_spin_ccw);
        ImageButton spinRightBtn = findViewById(R.id.btn_spin_cw);
        bindSpinHoldButton(spinLeftBtn, +1.0);
        bindSpinHoldButton(spinRightBtn, -1.0);

        // Verified on ROSOrin Pro: camera sits on the arm, so camera pan steps base yaw servo J1 (ID 1)
        findViewById(R.id.btn_cam_pan_left).setOnClickListener(v -> stepArmJoint(0, -JOINT_STEP_DEG));
        findViewById(R.id.btn_cam_pan_right).setOnClickListener(v -> stepArmJoint(0, +JOINT_STEP_DEG));
    }

    private void bindSpinHoldButton(ImageButton button, double sign) {
        button.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                double baseSpeed = gateway.scaleChassisSpeedMps(speedPercent);
                angularZ = sign * Math.max(0.35, baseSpeed * 3.2);
                pushCurrentTwist();
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                angularZ = 0.0;
                pushCurrentTwist();
                v.performClick();
                return true;
            }
            return false;
        });
    }

    private void pushCurrentTwist() {
        ChassisCommand cmd = new ChassisCommand(linearX, linearY, angularZ);
        gateway.driveChassis(cmd);
        refreshTelemetryLabel();
    }

    private void emitChassisStop() {
        linearX = 0.0;
        linearY = 0.0;
        angularZ = 0.0;
        vectorPad.resetToZero();
        gateway.stopChassis();
        refreshTelemetryLabel();
    }

    private void refreshTelemetryLabel() {
        ChassisCommand cmd = new ChassisCommand(linearX, linearY, angularZ);
        if (gravityModeEnabled) {
            telemetryText.setText(String.format(
                    Locale.US,
                    "%s\n重力 俯仰%+.0f° 横滚%+.0f°",
                    cmd.summary(),
                    lastTiltPitchDeg,
                    lastTiltRollDeg
            ));
        } else {
            int j1 = (jointAnglesDeg != null && jointAnglesDeg.length > 0) ? jointAnglesDeg[0] : 0;
            telemetryText.setText(String.format(Locale.US, "%s\nJ1 云台偏航: %d°", cmd.summary(), j1));
        }
    }

    private void toggleImmersiveMode() {
        immersiveFullscreen = !immersiveFullscreen;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                if (immersiveFullscreen) {
                    controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                } else {
                    controller.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                }
            }
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
