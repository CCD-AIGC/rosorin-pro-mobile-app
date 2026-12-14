package cn.orinconsole.autonomous.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import cn.orinconsole.autonomous.OrinConsoleApp;
import cn.orinconsole.autonomous.R;
import cn.orinconsole.autonomous.adapter.rosorin.RosOrinGatewayAdapter;
import cn.orinconsole.autonomous.contract.MissionKind;
import cn.orinconsole.autonomous.contract.ServiceAck;
import cn.orinconsole.autonomous.contract.VehicleControlGateway;
import cn.orinconsole.autonomous.contract.VehicleEndpoint;
import cn.orinconsole.autonomous.transport.SnapshotArchiver;
import cn.orinconsole.autonomous.widget.MjpegCanvasView;

import java.util.Locale;

/**
 * Unified ROS 2 autonomous mission workspace covering:
 * 1. lidar_app (avoidance / follow / guard + auto-synced set_param with scan_angle<=90 & speed slider)
 * 2. line_following (auto-enter + draggable crosshair / direct tap color pick + get_target_color RGB lock + live threshold)
 * 3. object_tracking (auto-enter + draggable crosshair / direct tap color pick + get_target_color RGB lock + live threshold)
 * 4. self_driving (auto-enter / set_running / 1Hz SetBool heartbeat / exit)
 */
public final class AutonomousMissionActivity extends Activity {

    private final Handler uiTicker = new Handler(Looper.getMainLooper());

    private OrinConsoleApp app;
    private RosOrinGatewayAdapter gateway;
    private VehicleEndpoint endpoint;
    private MissionKind currentMission = MissionKind.LIDAR_GUARD;
    private MissionKind enteredMission = null;

    private MjpegCanvasView videoCanvas;
    private TextView rpcStatusText;
    private TextView heartbeatText;
    private Button enterBtn;
    private Button runToggleBtn;
    private LinearLayout lidarPanel;
    private LinearLayout visionPanel;
    private TextView lidarParamSummary;
    private TextView lidarSpeedSummary;
    private TextView visionThresholdText;
    private Button crosshairPickBtn;
    private View pickedColorSwatch;
    private TextView pickedColorLabel;

    private Button tabLidar;
    private Button tabLine;
    private Button tabTrack;
    private Button tabDrive;

    private Button btnLidarAvoid;
    private Button btnLidarFollow;
    private Button btnLidarGuard;

    private boolean nodeEntered = false;
    private boolean enterInFlight = false;
    private boolean nodeRunning = false;
    private int lidarSubMode = 1;
    private double lidarThresholdMeters = 0.85;
    private int lidarScanAngleDeg = 90; // Must stay in [0..90] per lidar_controller.py:L134
    private double lidarSpeedMps = 0.38;
    private double colorThreshold = 0.45;
    private long lastLiveThresholdPushMs = 0L;
    private int colorPollGeneration = 0;

    private final Runnable heartbeatUiPoller = new Runnable() {
        @Override
        public void run() {
            if (nodeEntered) {
                heartbeatText.setText(String.format(
                        Locale.US,
                        "心跳保活运行中 (%s/heartbeat · SetBool=true) · 累计 %d 次",
                        currentMission.name(),
                        gateway.heartbeatCount()
                ));
                heartbeatText.setTextColor(Color.parseColor("#06845C"));
            } else {
                heartbeatText.setText("心跳保活: 连接就绪后自动激活 (1Hz SetBool true)");
                heartbeatText.setTextColor(Color.parseColor("#4B6F91"));
            }
            uiTicker.postDelayed(this, 600L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_autonomous_mission);

        this.app = (OrinConsoleApp) getApplication();
        this.gateway = app.gateway();
        this.endpoint = resolveEndpointFromIntent(app.loadSavedEndpoint());
        app.saveEndpoint(this.endpoint);

        this.lidarThresholdMeters = app.loadLidarThresholdMeters();
        this.lidarScanAngleDeg = app.loadLidarScanAngleDeg();
        this.lidarSpeedMps = app.loadLidarSpeedMps();
        this.colorThreshold = app.loadColorThreshold();

        String initMission = getIntent() != null ? getIntent().getStringExtra(PortalConnectActivity.EXTRA_MISSION) : null;
        if (initMission != null) {
            try {
                this.currentMission = MissionKind.valueOf(initMission);
            } catch (IllegalArgumentException ignored) {
            }
        }

        videoCanvas = findViewById(R.id.mission_video_canvas);
        rpcStatusText = findViewById(R.id.txt_mission_rpc_status);
        heartbeatText = findViewById(R.id.txt_heartbeat_counter);
        enterBtn = findViewById(R.id.btn_mission_enter);
        runToggleBtn = findViewById(R.id.btn_mission_run_toggle);
        lidarPanel = findViewById(R.id.panel_lidar_options);
        visionPanel = findViewById(R.id.panel_vision_options);
        lidarParamSummary = findViewById(R.id.txt_lidar_param_summary);
        lidarSpeedSummary = findViewById(R.id.txt_lidar_speed_summary);
        visionThresholdText = findViewById(R.id.txt_vision_threshold);
        crosshairPickBtn = findViewById(R.id.btn_crosshair_pick);
        pickedColorSwatch = findViewById(R.id.view_picked_color_swatch);
        pickedColorLabel = findViewById(R.id.txt_picked_color_label);

        tabLidar = findViewById(R.id.tab_mission_lidar);
        tabLine = findViewById(R.id.tab_mission_line);
        tabTrack = findViewById(R.id.tab_mission_track);
        tabDrive = findViewById(R.id.tab_mission_drive);

        btnLidarAvoid = findViewById(R.id.btn_lidar_mode_avoid);
        btnLidarFollow = findViewById(R.id.btn_lidar_mode_follow);
        btnLidarGuard = findViewById(R.id.btn_lidar_mode_guard);

        bindControls();
        applyMissionSelectionUI();
    }

    @Override
    protected void onResume() {
        super.onResume();
        uiTicker.post(heartbeatUiPoller);
        videoCanvas.bindStream(gateway.missionStreamUrl(endpoint, currentMission));
        gateway.connect(endpoint, new VehicleControlGateway.ConnectionListener() {
            @Override
            public void onStateChanged(boolean connected, String statusText) {
                if (connected) {
                    rpcStatusText.setText(statusText + " · 正在激活 " + currentMission.displayTitle + "…");
                    rpcStatusText.setTextColor(Color.parseColor("#1D78B8"));
                    if (!nodeEntered || enteredMission != currentMission) {
                        enterAndSyncCurrentMission();
                    }
                } else {
                    nodeEntered = false;
                    enterInFlight = false;
                    nodeRunning = false;
                    enteredMission = null;
                    runToggleBtn.setText("启动运行");
                    rpcStatusText.setText(statusText);
                    rpcStatusText.setTextColor(Color.parseColor("#B45309"));
                }
            }

            @Override
            public void onServiceAck(ServiceAck ack) {
                if (ack.serviceName.endsWith("/heartbeat") && ack.accepted) {
                    return; // Avoid spamming top banner with 1Hz heartbeat ACKs
                }
                if (ack.serviceName.endsWith("/get_target_color")) {
                    return; // Handled directly by pollVehicleLockedColor loop
                }
                renderServiceAck(ack);
            }
        });
    }

    @Override
    protected void onPause() {
        colorPollGeneration++;
        uiTicker.removeCallbacksAndMessages(null);
        if (nodeEntered && enteredMission != null) {
            gateway.exitMission(enteredMission, null);
        } else if (nodeEntered) {
            gateway.exitMission(currentMission, null);
        }
        nodeEntered = false;
        enterInFlight = false;
        nodeRunning = false;
        enteredMission = null;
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

    private void bindControls() {
        findViewById(R.id.btn_mission_back).setOnClickListener(v -> finish());

        findViewById(R.id.btn_mission_snapshot).setOnClickListener(v -> {
            String snapUrl = gateway.missionSnapshotUrl(endpoint, currentMission);
            SnapshotArchiver.captureAsync(this, snapUrl, videoCanvas.latestBitmap(), (ok, msg) ->
                    runOnUiThread(() -> {
                        rpcStatusText.setText(msg);
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                    })
            );
        });

        tabLidar.setOnClickListener(v -> switchMission(MissionKind.LIDAR_GUARD));
        tabLine.setOnClickListener(v -> switchMission(MissionKind.LINE_FOLLOW));
        tabTrack.setOnClickListener(v -> switchMission(MissionKind.OBJECT_TRACK));
        tabDrive.setOnClickListener(v -> switchMission(MissionKind.SELF_DRIVE));

        enterBtn.setOnClickListener(v -> enterAndSyncCurrentMission());

        runToggleBtn.setOnClickListener(v -> {
            final boolean targetRun = !nodeRunning;
            ensureEnteredThen(() -> gateway.setMissionRunning(currentMission, targetRun, lidarSubMode, ack -> {
                if (ack.accepted) {
                    nodeRunning = targetRun;
                    runToggleBtn.setText(nodeRunning ? "停止运行" : "启动运行");
                    if (!nodeRunning && currentMission == MissionKind.LIDAR_GUARD) {
                        highlightLidarSubMode(0);
                    }
                }
                renderServiceAck(ack);
            }));
        });

        findViewById(R.id.btn_mission_exit).setOnClickListener(v -> {
            colorPollGeneration++;
            gateway.exitMission(currentMission, ack -> {
                nodeEntered = false;
                enterInFlight = false;
                enteredMission = null;
                nodeRunning = false;
                runToggleBtn.setText("启动运行");
                highlightLidarSubMode(0);
                renderServiceAck(ack);
            });
        });

        // Lidar controls (strictly matching lidar_controller.py: 0.30..1.50m, scan_angle<=90, speed>0)
        btnLidarAvoid.setOnClickListener(v -> selectLidarSubMode(1));
        btnLidarFollow.setOnClickListener(v -> selectLidarSubMode(2));
        btnLidarGuard.setOnClickListener(v -> selectLidarSubMode(3));

        SeekBar distSeek = findViewById(R.id.seek_lidar_distance);
        int initDistProg = Math.max(0, Math.min(120, (int) Math.round((lidarThresholdMeters - 0.30) * 100.0)));
        distSeek.setProgress(initDistProg);
        refreshLidarSummaries();
        distSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                lidarThresholdMeters = Math.round((0.30 + (progress / 100.0)) * 100.0) / 100.0;
                refreshLidarSummaries();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                app.saveLidarParams(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps);
                if (nodeEntered && currentMission == MissionKind.LIDAR_GUARD) {
                    gateway.applyLidarParameters(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps, AutonomousMissionActivity.this::renderServiceAck);
                }
            }
        });

        SeekBar speedSeek = findViewById(R.id.seek_lidar_speed);
        int initSpeedProg = Math.max(0, Math.min(45, (int) Math.round((lidarSpeedMps - 0.15) * 100.0)));
        speedSeek.setProgress(initSpeedProg);
        speedSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                lidarSpeedMps = Math.round((0.15 + (progress / 100.0)) * 100.0) / 100.0;
                refreshLidarSummaries();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                app.saveLidarParams(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps);
                if (nodeEntered && currentMission == MissionKind.LIDAR_GUARD) {
                    gateway.applyLidarParameters(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps, AutonomousMissionActivity.this::renderServiceAck);
                }
            }
        });

        findViewById(R.id.btn_lidar_apply_param).setOnClickListener(v -> {
            app.saveLidarParams(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps);
            ensureEnteredThen(() ->
                    gateway.applyLidarParameters(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps, this::renderServiceAck)
            );
        });

        // Precision crosshair aiming + confirm workflow (matches WonderAi 1.4.3 hallway UX)
        videoCanvas.setCrosshairMoveListener((nx, ny) -> {
            int preview = sampleCanvasPixelInt(nx, ny);
            if (preview != 0) {
                String txt = String.format(
                        Locale.US,
                        "准星预览 RGB(%d,%d,%d) · 点上方「确认锁定」下发",
                        Color.red(preview), Color.green(preview), Color.blue(preview)
                );
                updateSwatchPreview(preview, txt, Color.parseColor("#B45309"));
            }
        });

        crosshairPickBtn.setOnClickListener(v -> {
            if (!currentMission.supportsColorPicking) {
                return;
            }
            if (!videoCanvas.isCrosshairAiming()) {
                float defaultY = (currentMission == MissionKind.LINE_FOLLOW) ? 0.78f : 0.50f;
                videoCanvas.startCrosshairAiming(0.50f, defaultY);
                crosshairPickBtn.setText("✓ 确认锁定准星颜色 · 拖动准星对准");
                rpcStatusText.setText("请在左侧画面拖动准星对准有色线/目标，再点击右侧「确认锁定准星颜色」");
                rpcStatusText.setTextColor(Color.parseColor("#B45309"));
            } else {
                double nx = videoCanvas.pickedNormX();
                double ny = videoCanvas.pickedNormY();
                videoCanvas.stopCrosshairAiming();
                resetCrosshairButtonLabel();
                if (nx >= 0.0 && ny >= 0.0) {
                    triggerNormalizedColorPick(nx, ny);
                }
            }
        });

        // Lab preset color controls (secondary option)
        findViewById(R.id.btn_color_red).setOnClickListener(v -> applyPresetLabColor("red", "#EF4444", "预标定红 (red)"));
        findViewById(R.id.btn_color_green).setOnClickListener(v -> applyPresetLabColor("green", "#22C55E", "预标定绿 (green)"));
        findViewById(R.id.btn_color_blue).setOnClickListener(v -> applyPresetLabColor("blue", "#3B82F6", "预标定蓝 (blue)"));
        findViewById(R.id.btn_color_clear).setOnClickListener(v -> {
            colorPollGeneration++;
            videoCanvas.clearReticle();
            resetCrosshairButtonLabel();
            updateSwatchPreview(Color.parseColor("#94A3B8"), "未取色 (已清除)", Color.parseColor("#4B6F91"));
            if (nodeEntered) {
                gateway.clearTargetColor(currentMission, this::renderServiceAck);
            }
        });

        SeekBar threshSeek = findViewById(R.id.seek_vision_threshold);
        int initThrProg = Math.max(0, Math.min(90, (int) Math.round((colorThreshold - 0.05) * 100.0)));
        threshSeek.setProgress(initThrProg);
        visionThresholdText.setText(String.format(Locale.US, "颜色容差阈值: %.2f (实时调节识别范围)", colorThreshold));
        threshSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                colorThreshold = Math.round((0.05 + (progress / 100.0)) * 100.0) / 100.0;
                visionThresholdText.setText(String.format(Locale.US, "颜色容差阈值: %.2f (实时调节识别范围)", colorThreshold));
                if (fromUser && nodeEntered && currentMission.supportsColorPicking) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastLiveThresholdPushMs >= 140L) {
                        lastLiveThresholdPushMs = now;
                        gateway.updateColorThreshold(currentMission, colorThreshold, null);
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                app.saveColorThreshold(colorThreshold);
                if (nodeEntered && currentMission.supportsColorPicking) {
                    gateway.updateColorThreshold(currentMission, colorThreshold, AutonomousMissionActivity.this::renderServiceAck);
                }
            }
        });
    }

    private void enterAndSyncCurrentMission() {
        if (!gateway.isConnected() || enterInFlight) {
            return;
        }
        final MissionKind target = this.currentMission;
        final int framesBeforeEnter = videoCanvas.decodedFrameCount();
        enterInFlight = true;
        gateway.enterMission(target, ack -> {
            enterInFlight = false;
            if (target != currentMission) {
                return;
            }
            nodeEntered = ack.accepted;
            enteredMission = ack.accepted ? target : null;
            nodeRunning = false;
            runToggleBtn.setText("启动运行");
            renderServiceAck(ack);
            if (!ack.accepted) {
                return;
            }
            // Re-bind MJPEG stream only if no new frames arrived yet (avoids flicker while waking idle ROS image_result)
            uiTicker.postDelayed(() -> {
                if (target == currentMission && videoCanvas.decodedFrameCount() == framesBeforeEnter) {
                    videoCanvas.bindStream(gateway.missionStreamUrl(endpoint, target));
                }
            }, 350L);

            if (target == MissionKind.LIDAR_GUARD) {
                uiTicker.postDelayed(() -> {
                    if (nodeEntered && currentMission == MissionKind.LIDAR_GUARD) {
                        gateway.applyLidarParameters(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps, this::renderServiceAck);
                    }
                }, 350L);
            } else if (target.supportsColorPicking) {
                uiTicker.postDelayed(() -> {
                    if (nodeEntered && currentMission == target) {
                        gateway.updateColorThreshold(target, colorThreshold, null);
                    }
                }, 280L);
            }
        });
    }

    private void ensureEnteredThen(Runnable action) {
        if (nodeEntered && enteredMission == currentMission) {
            action.run();
            return;
        }
        final MissionKind target = this.currentMission;
        final int framesBefore = videoCanvas.decodedFrameCount();
        gateway.enterMission(target, ack -> {
            if (target != currentMission) {
                return;
            }
            nodeEntered = ack.accepted;
            enteredMission = ack.accepted ? target : null;
            if (!ack.accepted) {
                renderServiceAck(ack);
                return;
            }
            if (videoCanvas.decodedFrameCount() == framesBefore) {
                videoCanvas.bindStream(gateway.missionStreamUrl(endpoint, target));
            }
            if (target == MissionKind.LIDAR_GUARD) {
                gateway.applyLidarParameters(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps, null);
            } else if (target.supportsColorPicking) {
                gateway.updateColorThreshold(target, colorThreshold, null);
            }
            action.run();
        });
    }

    private void triggerNormalizedColorPick(double nx, double ny) {
        final int myGen = ++colorPollGeneration;
        final MissionKind missionSnap = this.currentMission;
        int previewInt = sampleCanvasPixelInt(nx, ny);
        if (previewInt != 0) {
            updateSwatchPreview(
                    previewInt,
                    String.format(Locale.US, "⏳ 车端采集中… 预览(%d,%d,%d)", Color.red(previewInt), Color.green(previewInt), Color.blue(previewInt)),
                    Color.parseColor("#B45309")
            );
        } else {
            updateSwatchPreview(Color.parseColor("#94A3B8"), "⏳ 车端采集中 (请保持画面稳定)…", Color.parseColor("#B45309"));
        }

        ensureEnteredThen(() -> gateway.pickNormalizedColor(missionSnap, nx, ny, ack -> {
            if (myGen != colorPollGeneration || missionSnap != currentMission) {
                return;
            }
            if (!ack.accepted) {
                renderServiceAck(ack);
                updateSwatchPreview(Color.parseColor("#94A3B8"), "✗ 取色请求未通过，请重试", Color.parseColor("#CF1D42"));
                return;
            }
            rpcStatusText.setText("⏳ 已下发取色坐标，等待车端多帧 LAB 锁定…");
            rpcStatusText.setTextColor(Color.parseColor("#B45309"));
            uiTicker.postDelayed(() -> pollVehicleLockedColor(missionSnap, myGen, 1), 240L);
        }));
    }

    private void pollVehicleLockedColor(final MissionKind missionSnap, final int gen, final int attempt) {
        if (gen != colorPollGeneration || missionSnap != currentMission || !nodeEntered) {
            return;
        }
        gateway.queryPickedColor(missionSnap, ack -> {
            if (gen != colorPollGeneration || missionSnap != currentMission) {
                return;
            }
            if (ack.accepted && ack.detail != null) {
                int[] rgb = parseRgbCsv(ack.detail);
                if (rgb != null) {
                    int lockedColor = Color.rgb(rgb[0], rgb[1], rgb[2]);
                    String okLabel = String.format(Locale.US, "✓ 车端已锁定 RGB(%d,%d,%d)", rgb[0], rgb[1], rgb[2]);
                    updateSwatchPreview(lockedColor, okLabel, Color.parseColor("#06845C"));
                    rpcStatusText.setText(okLabel + " · 可微调下方阈值或点「启动运行」");
                    rpcStatusText.setTextColor(Color.parseColor("#06845C"));
                    gateway.updateColorThreshold(missionSnap, colorThreshold, null);
                    return;
                }
            }
            if (attempt < 12) {
                uiTicker.postDelayed(() -> pollVehicleLockedColor(missionSnap, gen, attempt + 1), 220L);
            } else {
                updateSwatchPreview(
                        Color.parseColor("#94A3B8"),
                        "⚠️ 车端暂未返回锁定色，请确认左侧视频流正常刷新后再取色",
                        Color.parseColor("#B45309")
                );
                rpcStatusText.setText("⚠️ 取色超时：请等待左侧摄像头画面出图稳定后重新取色");
                rpcStatusText.setTextColor(Color.parseColor("#B45309"));
            }
        });
    }

    private static int[] parseRgbCsv(String detail) {
        String[] parts = detail.trim().split(",");
        if (parts.length != 3) {
            return null;
        }
        try {
            int r = Math.max(0, Math.min(255, Integer.parseInt(parts[0].trim())));
            int g = Math.max(0, Math.min(255, Integer.parseInt(parts[1].trim())));
            int b = Math.max(0, Math.min(255, Integer.parseInt(parts[2].trim())));
            return new int[]{r, g, b};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void applyPresetLabColor(String colorName, String hexColor, String displayLabel) {
        colorPollGeneration++;
        videoCanvas.stopCrosshairAiming();
        resetCrosshairButtonLabel();
        ensureEnteredThen(() -> gateway.selectPresetColor(currentMission, colorName, ack -> {
            if (ack.accepted) {
                updateSwatchPreview(Color.parseColor(hexColor), "已启用" + displayLabel, Color.parseColor("#1D78B8"));
            }
            renderServiceAck(ack);
        }));
    }

    private void selectLidarSubMode(int mode) {
        this.lidarSubMode = mode;
        highlightLidarSubMode(mode);
        ensureEnteredThen(() -> gateway.applyLidarParameters(lidarThresholdMeters, lidarScanAngleDeg, lidarSpeedMps, paramAck -> {
            if (currentMission != MissionKind.LIDAR_GUARD) {
                return;
            }
            gateway.setMissionRunning(MissionKind.LIDAR_GUARD, true, mode, ack -> {
                if (ack.accepted) {
                    nodeRunning = true;
                    runToggleBtn.setText("停止运行");
                }
                renderServiceAck(ack);
            });
        }));
    }

    private void highlightLidarSubMode(int activeMode) {
        btnLidarAvoid.setSelected(activeMode == 1);
        btnLidarFollow.setSelected(activeMode == 2);
        btnLidarGuard.setSelected(activeMode == 3);
        int selColor = Color.parseColor("#1D78B8");
        int idleColor = Color.parseColor("#13375B");
        btnLidarAvoid.setTextColor(activeMode == 1 ? selColor : idleColor);
        btnLidarFollow.setTextColor(activeMode == 2 ? selColor : idleColor);
        btnLidarGuard.setTextColor(activeMode == 3 ? selColor : idleColor);
    }

    private void refreshLidarSummaries() {
        if (lidarParamSummary != null) {
            lidarParamSummary.setText(String.format(Locale.US, "响应距离 %.2fm · 扫描角 %d°", lidarThresholdMeters, lidarScanAngleDeg));
        }
        if (lidarSpeedSummary != null) {
            lidarSpeedSummary.setText(String.format(Locale.US, "跟随/避障速度 %.2f m/s (松手自动生效)", lidarSpeedMps));
        }
    }

    private void switchMission(MissionKind next) {
        if (next == currentMission) {
            return;
        }
        colorPollGeneration++;
        final MissionKind prev = this.currentMission;
        final boolean wasEntered = this.nodeEntered;
        this.currentMission = next;
        this.nodeEntered = false;
        this.enterInFlight = false;
        this.enteredMission = null;
        this.nodeRunning = false;
        runToggleBtn.setText("启动运行");
        highlightLidarSubMode(0);
        videoCanvas.clearReticle();
        resetCrosshairButtonLabel();
        updateSwatchPreview(Color.parseColor("#94A3B8"), "未取色 · 请点左侧画面或用准星取色", Color.parseColor("#1D78B8"));

        applyMissionSelectionUI();
        videoCanvas.bindStream(gateway.missionStreamUrl(endpoint, currentMission));

        if (wasEntered) {
            gateway.exitMission(prev, ack -> {
                if (currentMission == next && gateway.isConnected()) {
                    enterAndSyncCurrentMission();
                }
            });
        } else if (gateway.isConnected()) {
            enterAndSyncCurrentMission();
        }
    }

    private void applyMissionSelectionUI() {
        tabLidar.setSelected(currentMission == MissionKind.LIDAR_GUARD);
        tabLine.setSelected(currentMission == MissionKind.LINE_FOLLOW);
        tabTrack.setSelected(currentMission == MissionKind.OBJECT_TRACK);
        tabDrive.setSelected(currentMission == MissionKind.SELF_DRIVE);

        int selTab = Color.parseColor("#1D78B8");
        int idleTab = Color.parseColor("#4B6F91");
        tabLidar.setTextColor(currentMission == MissionKind.LIDAR_GUARD ? selTab : idleTab);
        tabLine.setTextColor(currentMission == MissionKind.LINE_FOLLOW ? selTab : idleTab);
        tabTrack.setTextColor(currentMission == MissionKind.OBJECT_TRACK ? selTab : idleTab);
        tabDrive.setTextColor(currentMission == MissionKind.SELF_DRIVE ? selTab : idleTab);

        lidarPanel.setVisibility(currentMission == MissionKind.LIDAR_GUARD ? View.VISIBLE : View.GONE);
        visionPanel.setVisibility(currentMission.supportsColorPicking ? View.VISIBLE : View.GONE);
        videoCanvas.setShowLineFollowRoiGuide(currentMission == MissionKind.LINE_FOLLOW);

        videoCanvas.setNormalizedTapListener(currentMission.supportsColorPicking, (nx, ny) -> {
            resetCrosshairButtonLabel();
            triggerNormalizedColorPick(nx, ny);
        });
        rpcStatusText.setText("当前任务: " + currentMission.displayTitle + " · 自动进入节点并同步参数");
    }

    private void resetCrosshairButtonLabel() {
        if (crosshairPickBtn != null) {
            crosshairPickBtn.setText("⊕ 准星瞄准取色 · 楼道细线推荐");
        }
    }

    private int sampleCanvasPixelInt(double nx, double ny) {
        Bitmap bmp = videoCanvas.latestBitmap();
        if (bmp != null && !bmp.isRecycled() && bmp.getWidth() > 0 && bmp.getHeight() > 0) {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int px = Math.max(0, Math.min(w - 1, (int) Math.round(nx * (w - 1))));
            int py = Math.max(0, Math.min(h - 1, (int) Math.round(ny * (h - 1))));
            int x1 = Math.min(w - 1, px + 1);
            int y1 = Math.min(h - 1, py + 1);
            int c00 = bmp.getPixel(px, py);
            int c10 = bmp.getPixel(x1, py);
            int c01 = bmp.getPixel(px, y1);
            int c11 = bmp.getPixel(x1, y1);
            int r = (Color.red(c00) + Color.red(c10) + Color.red(c01) + Color.red(c11)) / 4;
            int g = (Color.green(c00) + Color.green(c10) + Color.green(c01) + Color.green(c11)) / 4;
            int b = (Color.blue(c00) + Color.blue(c10) + Color.blue(c01) + Color.blue(c11)) / 4;
            return Color.rgb(r, g, b);
        }
        return 0;
    }

    private void updateSwatchPreview(int colorInt, String text, int labelColor) {
        if (pickedColorSwatch != null) {
            android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
            gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            gd.setCornerRadius(5f * getResources().getDisplayMetrics().density);
            gd.setColor(colorInt);
            pickedColorSwatch.setBackground(gd);
        }
        if (pickedColorLabel != null) {
            pickedColorLabel.setText(text);
            pickedColorLabel.setTextColor(labelColor);
        }
    }

    private void renderServiceAck(ServiceAck ack) {
        if (ack.accepted) {
            String msg = "ACK ✓ " + ack.serviceName + (ack.detail.isEmpty() ? "" : " (" + ack.detail + ")");
            rpcStatusText.setText(msg);
            rpcStatusText.setTextColor(Color.parseColor("#06845C"));
        } else {
            String err = "服务拒绝 ✗ " + ack.serviceName + " [" + ack.detail + "]";
            rpcStatusText.setText(err);
            rpcStatusText.setTextColor(Color.parseColor("#CF1D42"));
        }
    }
}
