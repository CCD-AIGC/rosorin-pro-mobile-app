package cn.orinconsole.autonomous.contract;

import java.util.Objects;

/**
 * Immutable connection endpoint for a ROS-capable mobile robot console.
 */
public final class VehicleEndpoint {
    public final String host;
    public final int controlPort;
    public final int videoPort;
    public final String label;

    public VehicleEndpoint(String host, int controlPort, int videoPort, String label) {
        this.host = Objects.requireNonNull(host, "host").trim();
        this.controlPort = controlPort;
        this.videoPort = videoPort;
        this.label = label == null || label.trim().isEmpty() ? this.host : label.trim();
    }

    public String wsUrl() {
        return "ws://" + host + ":" + controlPort;
    }

    public String httpBaseUrl() {
        return "http://" + host + ":" + videoPort;
    }
}
