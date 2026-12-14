package cn.orinconsole.autonomous.transport;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Environment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Fetches an HTTP snapshot frame (with live MJPEG Bitmap fallback) and archives it cleanly.
 */
public final class SnapshotArchiver {

    public interface SaveCallback {
        void onComplete(boolean ok, String message);
    }

    private SnapshotArchiver() {
    }

    public static void captureAsync(Context context, String snapshotUrl, Bitmap fallbackFrame, SaveCallback callback) {
        final Context appCtx = context.getApplicationContext();
        Thread worker = new Thread(() -> {
            Bitmap target = fetchHttpBitmap(snapshotUrl);
            String sourceTag = "HTTP /snapshot";
            if (target == null && fallbackFrame != null && !fallbackFrame.isRecycled()) {
                target = fallbackFrame.copy(Bitmap.Config.ARGB_8888, false);
                sourceTag = "MJPEG 实时帧";
            }
            if (target == null) {
                callback.onComplete(false, "抓拍失败：尚未获取到有效相机画面");
                return;
            }
            try {
                File dir = new File(appCtx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "OrinSnapshots");
                if (!dir.exists() && !dir.mkdirs()) {
                    dir = appCtx.getFilesDir();
                }
                String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
                File outFile = new File(dir, "orin_capture_" + stamp + ".jpg");
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    target.compress(Bitmap.CompressFormat.JPEG, 92, fos);
                    fos.flush();
                }
                callback.onComplete(true, "已保存快照 (" + sourceTag + "): " + outFile.getName());
            } catch (Exception e) {
                callback.onComplete(false, "保存快照异常: " + e.getMessage());
            }
        }, "orin-snapshot-io");
        worker.setDaemon(true);
        worker.start();
    }

    private static Bitmap fetchHttpBitmap(String snapshotUrl) {
        if (snapshotUrl == null || snapshotUrl.isEmpty()) {
            return null;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(snapshotUrl).openConnection();
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3000);
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            try (InputStream in = conn.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream(32768)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                byte[] raw = out.toByteArray();
                return BitmapFactory.decodeByteArray(raw, 0, raw.length);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
