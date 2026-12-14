package cn.orinconsole.autonomous.transport;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;

/**
 * Zero-permission-popup Wi-Fi process route binder for Android 8.0+ (API 26+).
 *
 * When a phone connects to a robot AP hotspot (e.g. HW-xxxx / WN-xxxx / OrinAuto-xxxx)
 * that has no Internet access while 5G/4G cellular data remains enabled, Android routes
 * sockets over cellular by default. Binding the process to the active TRANSPORT_WIFI
 * network forces all WebSocket (:9090), MJPEG (:8080), and UDP (:9027) traffic onto Wi-Fi
 * automatically without requiring the user to turn off 5G mobile data or grant location permissions.
 */
public final class WifiRouteBinder {

    public interface StatusListener {
        void onRouteStateChanged(RouteSnapshot snapshot);
    }

    public static final class RouteSnapshot {
        public final boolean wifiConnected;
        public final boolean processBoundToWifi;
        public final boolean cellularActive;
        public final String wifiIpv4;

        public RouteSnapshot(boolean wifiConnected, boolean processBoundToWifi, boolean cellularActive, String wifiIpv4) {
            this.wifiConnected = wifiConnected;
            this.processBoundToWifi = processBoundToWifi;
            this.cellularActive = cellularActive;
            this.wifiIpv4 = wifiIpv4 != null ? wifiIpv4 : "";
        }

        public String humanSummary() {
            if (wifiConnected && processBoundToWifi) {
                String ipInfo = wifiIpv4.isEmpty() ? "" : (" · 本机 " + wifiIpv4);
                return "✓ 已自动锁定 Wi-Fi 控车通道" + ipInfo + (cellularActive ? " (已绕过 5G 流量)" : "");
            }
            if (wifiConnected) {
                return "Wi-Fi 已连接" + (wifiIpv4.isEmpty() ? "" : (" (" + wifiIpv4 + ")")) + " · 正在绑定路由…";
            }
            if (cellularActive) {
                return "⚠️ 当前仅开启 5G/4G 流量、尚未连接车机 Wi-Fi！请点右侧「连车机 Wi-Fi」";
            }
            return "⚠️ 当前未连接任何 Wi-Fi 热点，请先连接车机热点 (HW-/WN-/OrinAuto-)";
        }
    }

    private final ConnectivityManager cm;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile Network boundWifiNetwork;
    private volatile StatusListener statusListener;
    private boolean callbackRegistered = false;

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network network) {
            bindToWifi(network);
        }

        @Override
        public void onLinkPropertiesChanged(Network network, LinkProperties linkProperties) {
            if (boundWifiNetwork == null) {
                bindToWifi(network);
            } else {
                dispatchSnapshot();
            }
        }

        @Override
        public void onLost(Network network) {
            if (network != null && network.equals(boundWifiNetwork)) {
                boundWifiNetwork = null;
                try {
                    cm.bindProcessToNetwork(null);
                } catch (Exception ignored) {
                }
            }
            dispatchSnapshot();
        }
    };

    public WifiRouteBinder(Context appContext) {
        this.cm = (ConnectivityManager) appContext.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    public synchronized void start() {
        if (cm == null || callbackRegistered) {
            return;
        }
        try {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            cm.requestNetwork(req, wifiCallback);
            callbackRegistered = true;
        } catch (Exception ignored) {
            // Fallback to passive active-network inspection if requestNetwork is restricted
            try {
                NetworkRequest passive = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .build();
                cm.registerNetworkCallback(passive, wifiCallback);
                callbackRegistered = true;
            } catch (Exception ignored2) {
            }
        }
        refreshNow();
    }

    public void setStatusListener(StatusListener listener) {
        this.statusListener = listener;
        dispatchSnapshot();
    }

    public void refreshNow() {
        if (cm == null) {
            return;
        }
        try {
            for (Network net : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    bindToWifi(net);
                    return;
                }
            }
            // No Wi-Fi present -> ensure stale binding is cleared so loopback/emulator still works
            if (boundWifiNetwork != null) {
                boundWifiNetwork = null;
                cm.bindProcessToNetwork(null);
            }
        } catch (Exception ignored) {
        }
        dispatchSnapshot();
    }

    /**
     * Temporarily unbinds when user explicitly targets loopback (127.0.0.1) or emulator gateway (10.0.2.2)
     * over cellular-emulated AVD, and re-binds for real LAN / AP Wi-Fi hosts.
     */
    public void syncBindingForTargetHost(String host) {
        if (cm == null) {
            return;
        }
        if ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "10.0.2.2".equals(host)) {
            try {
                cm.bindProcessToNetwork(null);
            } catch (Exception ignored) {
            }
            return;
        }
        if (boundWifiNetwork != null) {
            try {
                cm.bindProcessToNetwork(boundWifiNetwork);
            } catch (Exception ignored) {
            }
        } else {
            refreshNow();
        }
    }

    private void bindToWifi(Network network) {
        if (cm == null || network == null) {
            return;
        }
        boundWifiNetwork = network;
        try {
            cm.bindProcessToNetwork(network);
        } catch (Exception ignored) {
        }
        dispatchSnapshot();
    }

    public RouteSnapshot inspectCurrentState() {
        if (cm == null) {
            return new RouteSnapshot(false, false, false, "");
        }
        boolean wifiUp = false;
        boolean cellUp = false;
        String ipv4 = "";
        try {
            for (Network net : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                if (caps == null) {
                    continue;
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    wifiUp = true;
                    LinkProperties lp = cm.getLinkProperties(net);
                    if (lp != null) {
                        for (LinkAddress la : lp.getLinkAddresses()) {
                            InetAddress addr = la.getAddress();
                            if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                                ipv4 = addr.getHostAddress();
                                break;
                            }
                        }
                    }
                } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    cellUp = true;
                }
            }
        } catch (Exception ignored) {
        }
        boolean isBound = false;
        try {
            Network bound = cm.getBoundNetworkForProcess();
            isBound = bound != null && wifiUp;
        } catch (Exception ignored) {
        }
        return new RouteSnapshot(wifiUp, isBound, cellUp, ipv4);
    }

    private void dispatchSnapshot() {
        final RouteSnapshot snap = inspectCurrentState();
        mainHandler.post(() -> {
            StatusListener l = this.statusListener;
            if (l != null) {
                l.onRouteStateChanged(snap);
            }
        });
    }
}
