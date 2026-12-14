package cn.orinconsole.autonomous.transport;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Self-contained RFC 6455 WebSocket client session using pure java.net.Socket.
 * All socket connect, read, and write operations execute strictly off the UI thread.
 */
public final class Rfc6455WebSocketSession {

    public interface EventHandler {
        void onOpen();
        void onTextMessage(String text);
        void onClosed(String reason);
    }

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private final String host;
    private final int port;
    private final String path;
    private final EventHandler handler;
    private final BlockingQueue<FrameOut> outboundQueue = new LinkedBlockingQueue<>(256);
    private final AtomicBoolean open = new AtomicBoolean(false);
    private final AtomicBoolean closing = new AtomicBoolean(false);
    private final SecureRandom maskRandom = new SecureRandom();

    private volatile Socket socket;

    private static final class FrameOut {
        final int opcode;
        final byte[] payload;

        FrameOut(int opcode, byte[] payload) {
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    public Rfc6455WebSocketSession(String host, int port, String path, EventHandler handler) {
        this.host = host;
        this.port = port;
        this.path = (path == null || path.isEmpty()) ? "/" : path;
        this.handler = handler;
    }

    public void startAsync() {
        Thread connectThread = new Thread(this::runLifecycle, "orin-ws-reader");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    public boolean isOpen() {
        return open.get() && !closing.get();
    }

    public boolean sendText(String json) {
        if (!isOpen() || json == null) {
            return false;
        }
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        return outboundQueue.offer(new FrameOut(0x1, bytes));
    }

    public void closeAsync() {
        if (closing.compareAndSet(false, true)) {
            open.set(false);
            outboundQueue.clear();
            outboundQueue.offer(new FrameOut(0x8, new byte[0]));
            Thread closer = new Thread(() -> {
                Socket s = this.socket;
                if (s != null) {
                    try {
                        s.close();
                    } catch (IOException ignored) {
                    }
                }
            }, "orin-ws-close");
            closer.setDaemon(true);
            closer.start();
        }
    }

    private void runLifecycle() {
        Socket localSocket = new Socket();
        this.socket = localSocket;
        try {
            localSocket.setTcpNoDelay(true);
            localSocket.connect(new InetSocketAddress(host, port), 3500);
            InputStream in = new BufferedInputStream(localSocket.getInputStream(), 16384);
            OutputStream out = new BufferedOutputStream(localSocket.getOutputStream(), 16384);

            performHandshake(in, out);
            if (closing.get()) {
                localSocket.close();
                return;
            }
            open.set(true);

            Thread writerThread = new Thread(() -> runWriter(out), "orin-ws-writer");
            writerThread.setDaemon(true);
            writerThread.start();

            handler.onOpen();
            readFramesLoop(in);
        } catch (Exception e) {
            open.set(false);
            if (!closing.get()) {
                handler.onClosed(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        } finally {
            open.set(false);
            try {
                localSocket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void performHandshake(InputStream in, OutputStream out) throws Exception {
        byte[] nonce = new byte[16];
        maskRandom.nextBytes(nonce);
        String wsKey = Base64.encodeToString(nonce, Base64.NO_WRAP);

        String request = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + ":" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
        out.write(request.getBytes(StandardCharsets.US_ASCII));
        out.flush();

        ByteArrayOutputStream headerBuf = new ByteArrayOutputStream(512);
        int state = 0;
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("EOF during WebSocket HTTP upgrade");
            }
            headerBuf.write(b);
            if (headerBuf.size() > 16384) {
                throw new IOException("Oversized HTTP upgrade header");
            }
            if ((state == 0 && b == '\r') || (state == 2 && b == '\r')) {
                state++;
            } else if ((state == 1 && b == '\n') || (state == 3 && b == '\n')) {
                state++;
                if (state == 4) {
                    break;
                }
            } else {
                state = (b == '\r') ? 1 : 0;
            }
        }

        String headers = new String(headerBuf.toByteArray(), StandardCharsets.US_ASCII);
        String[] lines = headers.split("\r\n");
        if (lines.length == 0 || !lines[0].contains("101")) {
            throw new IOException("Unexpected upgrade status: " + (lines.length > 0 ? lines[0] : "empty"));
        }

        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        byte[] digest = sha1.digest((wsKey + WS_GUID).getBytes(StandardCharsets.US_ASCII));
        String expectedAccept = Base64.encodeToString(digest, Base64.NO_WRAP);
        boolean acceptVerified = false;
        for (String line : lines) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase(Locale.US);
                String v = line.substring(colon + 1).trim();
                if ("sec-websocket-accept".equals(k) && expectedAccept.equals(v)) {
                    acceptVerified = true;
                }
            }
        }
        if (!acceptVerified) {
            throw new IOException("Missing or mismatched Sec-WebSocket-Accept");
        }
    }

    private void runWriter(OutputStream out) {
        try {
            while (!closing.get() || !outboundQueue.isEmpty()) {
                FrameOut frame = outboundQueue.take();
                writeMaskedFrame(out, frame.opcode, frame.payload);
                if (frame.opcode == 0x8) {
                    break;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private synchronized void writeMaskedFrame(OutputStream out, int opcode, byte[] payload) throws IOException {
        int len = payload.length;
        out.write(0x80 | (opcode & 0x0F));
        if (len <= 125) {
            out.write(0x80 | len);
        } else if (len <= 65535) {
            out.write(0x80 | 126);
            out.write((len >>> 8) & 0xFF);
            out.write(len & 0xFF);
        } else {
            out.write(0x80 | 127);
            long l = len;
            for (int shift = 56; shift >= 0; shift -= 8) {
                out.write((int) ((l >>> shift) & 0xFF));
            }
        }
        byte[] mask = new byte[4];
        maskRandom.nextBytes(mask);
        out.write(mask);
        byte[] masked = new byte[len];
        for (int i = 0; i < len; i++) {
            masked[i] = (byte) (payload[i] ^ mask[i & 3]);
        }
        out.write(masked);
        out.flush();
    }

    private void readFramesLoop(InputStream in) throws IOException {
        ByteArrayOutputStream fragBuffer = new ByteArrayOutputStream();
        int fragOpcode = 0;
        while (!closing.get()) {
            int b0 = in.read();
            if (b0 < 0) {
                if (!closing.get()) {
                    handler.onClosed("Peer closed WebSocket");
                }
                return;
            }
            int b1 = readByteStrict(in);
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long payloadLen = b1 & 0x7F;
            if (payloadLen == 126) {
                payloadLen = ((readByteStrict(in) & 0xFF) << 8) | (readByteStrict(in) & 0xFF);
            } else if (payloadLen == 127) {
                payloadLen = 0;
                for (int i = 0; i < 8; i++) {
                    payloadLen = (payloadLen << 8) | (readByteStrict(in) & 0xFFL);
                }
            }
            if (payloadLen < 0 || payloadLen > 4 * 1024 * 1024) {
                throw new IOException("Frame exceeds 4 MiB limit: " + payloadLen);
            }
            byte[] mask = null;
            if (masked) {
                mask = readFully(in, 4);
            }
            byte[] data = readFully(in, (int) payloadLen);
            if (mask != null) {
                for (int i = 0; i < data.length; i++) {
                    data[i] = (byte) (data[i] ^ mask[i & 3]);
                }
            }

            if (opcode == 0x8) {
                if (!closing.get()) {
                    handler.onClosed("Server sent Close frame");
                }
                return;
            } else if (opcode == 0x9) {
                outboundQueue.offer(new FrameOut(0xA, data));
            } else if (opcode == 0xA) {
                // Pong
            } else if (opcode == 0x1 || opcode == 0x0) {
                if (opcode == 0x1) {
                    fragBuffer.reset();
                    fragOpcode = 0x1;
                }
                fragBuffer.write(data);
                if (fin && fragOpcode == 0x1) {
                    String text = new String(fragBuffer.toByteArray(), StandardCharsets.UTF_8);
                    fragBuffer.reset();
                    fragOpcode = 0;
                    handler.onTextMessage(text);
                }
            }
        }
    }

    private static int readByteStrict(InputStream in) throws IOException {
        int v = in.read();
        if (v < 0) {
            throw new EOFException("Unexpected EOF in WebSocket frame");
        }
        return v;
    }

    private static byte[] readFully(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) {
                throw new EOFException("Unexpected EOF reading frame payload");
            }
            off += n;
        }
        return buf;
    }
}
