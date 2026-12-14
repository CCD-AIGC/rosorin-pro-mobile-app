package cn.orinconsole.autonomous.transport;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Transport-only UDP broadcast / loopback discovery helper.
 * Takes caller-provided port and probe payload so transport stays protocol-neutral.
 */
public final class UdpLanProbe {

    public static final class Reply {
        public final String senderIp;
        public final String payloadText;

        public Reply(String senderIp, String payloadText) {
            this.senderIp = senderIp;
            this.payloadText = payloadText;
        }
    }

    private UdpLanProbe() {
    }

    public static List<Reply> probeTargets(int targetPort, String asciiToken, List<String> extraTargets, int timeoutMs) {
        Map<String, Reply> discovered = new LinkedHashMap<>();
        byte[] probeBytes = asciiToken.getBytes(StandardCharsets.US_ASCII);
        List<InetAddress> targets = collectBroadcastAndExtraAddresses(extraTargets);

        try (DatagramSocket socket = new DatagramSocket(null)) {
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(0));
            socket.setSoTimeout(Math.max(250, timeoutMs / 2));

            for (int round = 0; round < 2; round++) {
                for (InetAddress addr : targets) {
                    try {
                        socket.send(new DatagramPacket(probeBytes, probeBytes.length, addr, targetPort));
                    } catch (Exception ignored) {
                    }
                }
                long deadline = System.currentTimeMillis() + (timeoutMs / 2L);
                byte[] rxBuf = new byte[256];
                while (System.currentTimeMillis() < deadline) {
                    try {
                        DatagramPacket pkt = new DatagramPacket(rxBuf, rxBuf.length);
                        socket.receive(pkt);
                        String ip = pkt.getAddress().getHostAddress();
                        String text = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8).trim();
                        if (!text.isEmpty() && !text.equals(asciiToken)) {
                            discovered.put(ip, new Reply(ip, text));
                        }
                    } catch (Exception ignored) {
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return new ArrayList<>(discovered.values());
    }

    /**
     * Direct TCP port reachability check for AP hotspot mode (e.g. 192.168.149.1:9090)
     * where some legacy OS images disable UDP broadcast replies while rosbridge is online.
     */
    public static boolean isTcpEndpointReachable(String host, int port, int timeoutMs) {
        if (host == null || host.trim().isEmpty() || port <= 0 || port > 65535) {
            return false;
        }
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host.trim(), port), Math.max(250, timeoutMs));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static List<InetAddress> collectBroadcastAndExtraAddresses(List<String> extraTargets) {
        List<InetAddress> result = new ArrayList<>();
        try {
            result.add(InetAddress.getByName("255.255.255.255"));
            result.add(InetAddress.getByName("127.0.0.1"));
            result.add(InetAddress.getByName("10.0.2.2"));
            if (extraTargets != null) {
                for (String host : extraTargets) {
                    try {
                        result.add(InetAddress.getByName(host));
                    } catch (Exception ignored) {
                    }
                }
            }
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress bcast = ia.getBroadcast();
                    if (bcast instanceof Inet4Address) {
                        result.add(bcast);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }
}
