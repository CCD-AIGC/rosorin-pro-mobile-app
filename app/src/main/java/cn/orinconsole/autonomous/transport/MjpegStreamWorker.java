package cn.orinconsole.autonomous.transport;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Multipart MJPEG stream reader with generation-token isolation.
 * Parses both Content-Length headers and SOI/EOI JPEG markers reliably off the main thread.
 */
public final class MjpegStreamWorker {

    public interface FrameListener {
        void onFrameDecoded(Bitmap bitmap, int frameSeq);
        void onStreamIssue(String status);
    }

    private final AtomicLong generation = new AtomicLong(0);
    private volatile HttpURLConnection activeConn;

    public void startStream(String streamUrl, FrameListener listener) {
        final long token = generation.incrementAndGet();
        closeCurrentConnectionAsync();
        Thread worker = new Thread(() -> runLoop(token, streamUrl, listener), "orin-mjpeg-" + token);
        worker.setDaemon(true);
        worker.start();
    }

    public void stopStream() {
        generation.incrementAndGet();
        closeCurrentConnectionAsync();
    }

    private void closeCurrentConnectionAsync() {
        final HttpURLConnection prev = this.activeConn;
        this.activeConn = null;
        if (prev != null) {
            Thread disconnectThread = new Thread(prev::disconnect, "orin-mjpeg-disc");
            disconnectThread.setDaemon(true);
            disconnectThread.start();
        }
    }

    private void runLoop(long token, String streamUrl, FrameListener listener) {
        int seq = 0;
        while (generation.get() == token) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(streamUrl).openConnection();
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(5000);
                conn.setUseCaches(false);
                this.activeConn = conn;

                int code = conn.getResponseCode();
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IOException("HTTP " + code);
                }

                try (InputStream raw = new BufferedInputStream(conn.getInputStream(), 32768)) {
                    while (generation.get() == token) {
                        byte[] jpegBytes = readNextJpegPart(raw);
                        if (jpegBytes == null || generation.get() != token) {
                            break;
                        }
                        Bitmap bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length);
                        if (bmp != null && generation.get() == token) {
                            seq++;
                            listener.onFrameDecoded(bmp, seq);
                        }
                    }
                }
            } catch (Exception e) {
                if (generation.get() == token) {
                    listener.onStreamIssue("视频流重连中 (" + e.getMessage() + ")");
                    try {
                        Thread.sleep(1200L);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
    }

    private static byte[] readNextJpegPart(InputStream in) throws IOException {
        int contentLength = -1;
        ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(128);

        // Scan part headers until blank line or direct JPEG SOI marker (FF D8)
        int prev = -1;
        while (true) {
            int cur = in.read();
            if (cur < 0) {
                return null;
            }
            if (prev == 0xFF && cur == 0xD8) {
                return readUntilJpegEoi(in);
            }
            if (cur == '\n') {
                String line = new String(lineBuf.toByteArray()).trim();
                lineBuf.reset();
                if (line.isEmpty()) {
                    if (contentLength > 0 && contentLength < 8 * 1024 * 1024) {
                        byte[] exact = new byte[contentLength];
                        int off = 0;
                        while (off < contentLength) {
                            int n = in.read(exact, off, contentLength - off);
                            if (n < 0) {
                                return null;
                            }
                            off += n;
                        }
                        return exact;
                    }
                } else if (line.toLowerCase(Locale.US).startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(15).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            } else if (cur != '\r') {
                lineBuf.write(cur);
            }
            prev = cur;
        }
    }

    private static byte[] readUntilJpegEoi(InputStream in) throws IOException {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream(32768);
        jpeg.write(0xFF);
        jpeg.write(0xD8);
        int prev = -1;
        while (jpeg.size() < 8 * 1024 * 1024) {
            int cur = in.read();
            if (cur < 0) {
                return null;
            }
            jpeg.write(cur);
            if (prev == 0xFF && cur == 0xD9) {
                return jpeg.toByteArray();
            }
            prev = cur;
        }
        return null;
    }
}
