package cn.orinconsole.autonomous.contract;

/**
 * Structured result of a service RPC call over a robot bridge.
 */
public final class ServiceAck {
    public final String requestId;
    public final String serviceName;
    public final boolean accepted;
    public final String detail;

    public ServiceAck(String requestId, String serviceName, boolean accepted, String detail) {
        this.requestId = requestId;
        this.serviceName = serviceName;
        this.accepted = accepted;
        this.detail = detail == null ? "" : detail;
    }
}
