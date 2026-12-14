# OrinAutonomousConsole — ROSOrin Pro 自研 Android 手机控制端源码

**当前版本**：`v1.5.0`（`versionCode = 150`）
**包名**：`cn.orinconsole.autonomous`
**技术栈**：纯原生 Java + Android SDK（`minSdk 26` / `targetSdk 34`），**零第三方网络/UI 依赖**，支持确定性可复现打包（AAPT2 + javac + D8 + zipalign + apksigner）。

## 核心能力

- **局域网自动发现与 Wi-Fi 路由绑定**：UDP `:9027` 广播扫描发现车机，Wi-Fi 无外网热点场景自动绑定蜂窝/Wi-Fi 路由（`WifiRouteBinder`）。
- **低延迟全向控车与重力感应**：ROSBridge RFC 6455 WebSocket（`:9090`）原生实现，支持全向摇杆、`GravityTiltController` 手腕倾角零点校准与一键急停。
- **实时视频流与智能视觉任务**：MJPEG 流（`:8080`）独立线程帧解析，支持楼道巡线、目标追踪、十字准星精准取色与容差阈值调节、实时抓拍存档。
- **雷达避障 / 跟随 / 警卫模式**：支持 90° 扫描角与跟随速度/响应距离调节。
- **6 自由度机械臂控制**：与车机出厂 `init_pose.yaml`（`500, 730, 150, 150, 500, 500`）零位严格对齐，支持「下发:开/关」安全锁止；启动及进页绝不静默自动挪臂。
- **系统协同**：连接车机时自动通过 `/system/sync_clock` 同步时间，支持车机低电量（`<10.4V`）告警显示。

## 源码目录结构

```text
.
├── app/src/main/
│   ├── AndroidManifest.xml
│   ├── java/cn/orinconsole/autonomous/
│   │   ├── OrinConsoleApp.java
│   │   ├── adapter/rosorin/          # ROSOrin 协议适配与线缆配置
│   │   ├── contract/                 # 控制网关接口与数据契约
│   │   ├── transport/                # RFC6455 WebSocket / MJPEG / UDP 发现 / Wi-Fi 路由
│   │   ├── ui/                       # 连接门户、横屏驾驶舱、重力控制、自主任务页
│   │   └── widget/                   # 自定义 MJPEG 画布与全向摇杆控件
│   └── res/                          # 布局、主题、矢量图标与资源
├── build.sh                          # 确定性单脚本构建（生成未签名/签名 APK）
└── README.md
```

## 本地编译打包

需要安装 **JDK 17/21**、**Android SDK (`platforms/android-34`, `build-tools/34.0.0`)** 以及 `r8/d8`：

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_SDK_ROOT=/path/to/android-sdk
export D8_JAR=/path/to/r8-8.3.37.jar

# 仅编译未签名 APK（输出到 ./dist/）
./build.sh

# 编译并使用自有密钥库签名
SIGN_KS=/path/to/your.jks \
SIGN_KS_PASS=your_store_pass \
SIGN_KEY_ALIAS=your_alias \
./build.sh
```

> 预编译安装包请直接前往本仓库 [Releases](../../releases) 下载。
