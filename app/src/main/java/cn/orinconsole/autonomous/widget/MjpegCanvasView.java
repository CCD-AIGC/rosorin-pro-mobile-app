package cn.orinconsole.autonomous.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import cn.orinconsole.autonomous.transport.MjpegStreamWorker;

import java.util.Locale;

/**
 * Aspect-preserving MJPEG live video canvas supporting BOTH:
 * 1. Direct tap-to-pick inside the 4:3 rendered frame rectangle (dstRect), AND
 * 2. Precision draggable crosshair aiming mode (for narrow hallway tape / small targets
 *    where a fingertip would otherwise occlude the target).
 */
public final class MjpegCanvasView extends View {

    public interface NormalizedTapListener {
        void onNormalizedTap(double normX, double normY);
    }

    public interface CrosshairMoveListener {
        void onCrosshairMoved(double normX, double normY);
    }

    private final MjpegStreamWorker streamWorker = new MjpegStreamWorker();
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reticleOuterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint reticlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint roiHintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudBracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint loupeBitmapPaint = new Paint();
    private final Paint loupeLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dstRect = new RectF();
    private final RectF bannerRect = new RectF();
    private final android.graphics.Rect loupeSrcRect = new android.graphics.Rect();
    private final RectF loupeDstRect = new RectF();

    private volatile Bitmap currentFrame;
    private volatile int frameCount = 0;
    private volatile String statusBanner = "等待视频流连接…";

    private boolean tapPickEnabled = false;
    private boolean crosshairAiming = false;
    private boolean showLineFollowRoiGuide = false;
    private float pickedNormX = -1f;
    private float pickedNormY = -1f;
    private float downX = -1f;
    private float downY = -1f;
    private NormalizedTapListener tapListener;
    private CrosshairMoveListener moveListener;

    public MjpegCanvasView(Context context) {
        super(context);
        initPaints();
    }

    public MjpegCanvasView(Context context, AttributeSet attrs) {
        super(context, attrs);
        initPaints();
    }

    private void initPaints() {
        bgPaint.setColor(Color.parseColor("#10243C"));
        gridPaint.setColor(Color.parseColor("#1C3A5E"));
        gridPaint.setStrokeWidth(2f);

        textPaint.setColor(Color.parseColor("#E0F2FE"));
        textPaint.setTextSize(28f);

        reticleOuterPaint.setColor(Color.parseColor("#FACC15"));
        reticleOuterPaint.setStyle(Paint.Style.STROKE);
        reticleOuterPaint.setStrokeWidth(4.5f);

        reticlePaint.setColor(Color.parseColor("#38BDF8"));
        reticlePaint.setStyle(Paint.Style.STROKE);
        reticlePaint.setStrokeWidth(3.0f);

        roiHintPaint.setColor(Color.parseColor("#6658B0E3"));
        roiHintPaint.setStyle(Paint.Style.STROKE);
        roiHintPaint.setStrokeWidth(2.0f);

        hudBracketPaint.setColor(Color.parseColor("#8C58B0E3"));
        hudBracketPaint.setStyle(Paint.Style.STROKE);
        hudBracketPaint.setStrokeWidth(2.5f);
        hudBracketPaint.setStrokeCap(Paint.Cap.ROUND);

        pillBgPaint.setColor(Color.parseColor("#D9132F4C"));
        pillBgPaint.setStyle(Paint.Style.FILL);

        loupeBitmapPaint.setFilterBitmap(false);
        loupeLabelPaint.setColor(Color.parseColor("#FACC15"));
        loupeLabelPaint.setTextSize(10f * getResources().getDisplayMetrics().density);
        loupeLabelPaint.setFakeBoldText(true);
    }

    public void bindStream(String streamUrl) {
        statusBanner = "正在连接视频流: " + streamUrl;
        postInvalidate();
        streamWorker.startStream(streamUrl, new MjpegStreamWorker.FrameListener() {
            @Override
            public void onFrameDecoded(Bitmap bitmap, int seq) {
                currentFrame = bitmap;
                frameCount = seq;
                statusBanner = String.format(Locale.US, "MJPEG #%d (%dx%d)", seq, bitmap.getWidth(), bitmap.getHeight());
                postInvalidate();
            }

            @Override
            public void onStreamIssue(String status) {
                statusBanner = status;
                postInvalidate();
            }
        });
    }

    public void releaseStream() {
        streamWorker.stopStream();
    }

    public Bitmap latestBitmap() {
        return currentFrame;
    }

    public int decodedFrameCount() {
        return frameCount;
    }

    public void setNormalizedTapListener(boolean enabled, NormalizedTapListener listener) {
        this.tapPickEnabled = enabled;
        this.tapListener = listener;
        if (!enabled) {
            this.crosshairAiming = false;
            this.pickedNormX = -1f;
            this.pickedNormY = -1f;
        }
        invalidate();
    }

    public void setCrosshairMoveListener(CrosshairMoveListener moveListener) {
        this.moveListener = moveListener;
    }

    public void setShowLineFollowRoiGuide(boolean show) {
        this.showLineFollowRoiGuide = show;
        invalidate();
    }

    public void startCrosshairAiming(float initNormX, float initNormY) {
        this.crosshairAiming = true;
        if (this.pickedNormX < 0f || this.pickedNormY < 0f) {
            this.pickedNormX = Math.max(0.05f, Math.min(0.95f, initNormX));
            this.pickedNormY = Math.max(0.05f, Math.min(0.95f, initNormY));
        }
        if (this.moveListener != null) {
            this.moveListener.onCrosshairMoved(this.pickedNormX, this.pickedNormY);
        }
        invalidate();
    }

    public void stopCrosshairAiming() {
        this.crosshairAiming = false;
        invalidate();
    }

    public boolean isCrosshairAiming() {
        return crosshairAiming;
    }

    public float pickedNormX() {
        return pickedNormX;
    }

    public float pickedNormY() {
        return pickedNormY;
    }

    public void clearReticle() {
        this.crosshairAiming = false;
        this.pickedNormX = -1f;
        this.pickedNormY = -1f;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        canvas.drawRect(0, 0, w, h, bgPaint);

        int step = Math.max(48, w / 16);
        for (int x = step; x < w; x += step) {
            canvas.drawLine(x, 0, x, h, gridPaint);
        }
        for (int y = step; y < h; y += step) {
            canvas.drawLine(0, y, w, y, gridPaint);
        }

        Bitmap bmp = this.currentFrame;
        if (bmp != null && !bmp.isRecycled() && bmp.getWidth() > 0 && bmp.getHeight() > 0) {
            computeAspectFitRect(w, h, bmp.getWidth(), bmp.getHeight(), dstRect);
            canvas.drawBitmap(bmp, null, dstRect, null);

            if (tapPickEnabled && showLineFollowRoiGuide) {
                // Subtle visual guide for line_following.py bottom detection band (y = 0.66 .. 0.92)
                float roiTop = dstRect.top + 0.65f * dstRect.height();
                float roiBot = dstRect.top + 0.93f * dstRect.height();
                canvas.drawRect(dstRect.left + 8f, roiTop, dstRect.right - 8f, roiBot, roiHintPaint);
            }

            if (tapPickEnabled && pickedNormX >= 0f && pickedNormY >= 0f) {
                float cx = dstRect.left + pickedNormX * dstRect.width();
                float cy = dstRect.top + pickedNormY * dstRect.height();
                if (crosshairAiming) {
                    canvas.drawCircle(cx, cy, 28f, reticleOuterPaint);
                    canvas.drawCircle(cx, cy, 8f, reticlePaint);
                    canvas.drawLine(cx - 42f, cy, cx - 10f, cy, reticleOuterPaint);
                    canvas.drawLine(cx + 10f, cy, cx + 42f, cy, reticleOuterPaint);
                    canvas.drawLine(cx, cy - 42f, cx, cy - 10f, reticleOuterPaint);
                    canvas.drawLine(cx, cy + 10f, cx, cy + 42f, reticleOuterPaint);
                    drawCrosshairLoupe(canvas, bmp, dstRect, pickedNormX, pickedNormY);
                } else {
                    canvas.drawCircle(cx, cy, 12f, reticlePaint);
                    canvas.drawCircle(cx, cy, 4f, reticleOuterPaint);
                }
            }
        } else {
            // Default to ROSOrin 640x480 (4:3) frame geometry before first frame arrives
            computeAspectFitRect(w, h, 640, 480, dstRect);
            float tw = textPaint.measureText(statusBanner);
            float tx = Math.max(28f, (w - tw) * 0.5f);
            float ty = h * 0.5f;
            bannerRect.set(tx - 24f, ty - 34f, Math.min(w - 20f, tx + tw + 24f), ty + 16f);
            canvas.drawRoundRect(bannerRect, 16f, 16f, pillBgPaint);
            canvas.drawRoundRect(bannerRect, 16f, 16f, hudBracketPaint);
            canvas.drawText(statusBanner, tx, ty, textPaint);
        }
        drawHudCornerBrackets(canvas, dstRect);
    }

    private void drawCrosshairLoupe(Canvas canvas, Bitmap bmp, RectF frameRect, float nx, float ny) {
        int bmpW = bmp.getWidth();
        int bmpH = bmp.getHeight();
        if (bmpW < 24 || bmpH < 24 || frameRect.width() < 120f || frameRect.height() < 120f) {
            return;
        }
        float d = getResources().getDisplayMetrics().density;
        float loupeSize = Math.min(frameRect.height() * 0.42f, 64f * d);
        float marginX = 12f * d;
        float topOffset = Math.max(12f * d, 52f * d);
        boolean placeRight = (nx < 0.5f);
        float left = placeRight ? (frameRect.right - loupeSize - marginX) : (frameRect.left + marginX);
        float top = frameRect.top + topOffset;
        if (top + loupeSize > frameRect.bottom - 10f * d) {
            top = Math.max(frameRect.top + 8f * d, frameRect.bottom - loupeSize - 10f * d);
        }

        int halfPatch = 9;
        int patch = halfPatch * 2;
        int px = Math.max(0, Math.min(bmpW - 1, Math.round(nx * (bmpW - 1))));
        int py = Math.max(0, Math.min(bmpH - 1, Math.round(ny * (bmpH - 1))));
        int srcLeft = Math.max(0, Math.min(bmpW - patch, px - halfPatch));
        int srcTop = Math.max(0, Math.min(bmpH - patch, py - halfPatch));
        loupeSrcRect.set(srcLeft, srcTop, srcLeft + patch, srcTop + patch);
        loupeDstRect.set(left, top, left + loupeSize, top + loupeSize);

        canvas.drawRoundRect(loupeDstRect.left - 3f, loupeDstRect.top - 3f,
                loupeDstRect.right + 3f, loupeDstRect.bottom + 3f, 8f, 8f, pillBgPaint);
        canvas.drawBitmap(bmp, loupeSrcRect, loupeDstRect, loupeBitmapPaint);
        canvas.drawRect(loupeDstRect, reticleOuterPaint);

        float scale = loupeSize / patch;
        float cx = loupeDstRect.left + (px - srcLeft + 0.5f) * scale;
        float cy = loupeDstRect.top + (py - srcTop + 0.5f) * scale;
        canvas.drawRect(cx - scale, cy - scale, cx + scale, cy + scale, reticlePaint);
        canvas.drawText("6x 采样区", loupeDstRect.left + 4f * d, loupeDstRect.bottom - 4f * d, loupeLabelPaint);
    }

    private void drawHudCornerBrackets(Canvas canvas, RectF r) {
        if (r.width() < 80f || r.height() < 80f) {
            return;
        }
        float pad = 10f;
        float len = 22f;
        float l = r.left + pad;
        float t = r.top + pad;
        float rt = r.right - pad;
        float b = r.bottom - pad;
        canvas.drawLine(l, t, l + len, t, hudBracketPaint);
        canvas.drawLine(l, t, l, t + len, hudBracketPaint);
        canvas.drawLine(rt - len, t, rt, t, hudBracketPaint);
        canvas.drawLine(rt, t, rt, t + len, hudBracketPaint);
        canvas.drawLine(l, b - len, l, b, hudBracketPaint);
        canvas.drawLine(l, b, l + len, b, hudBracketPaint);
        canvas.drawLine(rt - len, b, rt, b, hudBracketPaint);
        canvas.drawLine(rt, b - len, rt, b, hudBracketPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!tapPickEnabled || tapListener == null) {
            return super.onTouchEvent(event);
        }
        int w = getWidth();
        int h = getHeight();
        Bitmap bmp = this.currentFrame;
        if (bmp != null && !bmp.isRecycled() && bmp.getWidth() > 0 && bmp.getHeight() > 0) {
            computeAspectFitRect(w, h, bmp.getWidth(), bmp.getHeight(), dstRect);
        } else {
            computeAspectFitRect(w, h, 640, 480, dstRect);
        }
        if (dstRect.width() <= 1f || dstRect.height() <= 1f) {
            return true;
        }

        int action = event.getActionMasked();
        if (crosshairAiming) {
            // Dragging anywhere moves the precision crosshair smoothly within [0.02 .. 0.98] of dstRect
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                float nx = (event.getX() - dstRect.left) / dstRect.width();
                float ny = (event.getY() - dstRect.top) / dstRect.height();
                this.pickedNormX = Math.max(0.02f, Math.min(0.98f, nx));
                this.pickedNormY = Math.max(0.02f, Math.min(0.98f, ny));
                invalidate();
                if (moveListener != null) {
                    moveListener.onCrosshairMoved(this.pickedNormX, this.pickedNormY);
                }
                if (action == MotionEvent.ACTION_UP) {
                    performClick();
                }
                return true;
            }
            return true;
        }

        // Direct tap mode: tap inside rendered 4:3 frame immediately picks normalized color
        // (ignores finger drags larger than touchSlop to prevent accidental overwrites)
        if (action == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            return true;
        }
        if (action == MotionEvent.ACTION_UP && dstRect.contains(event.getX(), event.getY())) {
            int slop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
            if (downX < 0f || Math.hypot(event.getX() - downX, event.getY() - downY) <= slop) {
                float nx = (event.getX() - dstRect.left) / dstRect.width();
                float ny = (event.getY() - dstRect.top) / dstRect.height();
                this.pickedNormX = Math.max(0.01f, Math.min(0.99f, nx));
                this.pickedNormY = Math.max(0.01f, Math.min(0.99f, ny));
                invalidate();
                tapListener.onNormalizedTap(this.pickedNormX, this.pickedNormY);
                performClick();
            }
            downX = -1f;
            downY = -1f;
            return true;
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private static void computeAspectFitRect(int viewW, int viewH, int bmpW, int bmpH, RectF out) {
        float scale = Math.min((float) viewW / bmpW, (float) viewH / bmpH);
        float drawW = bmpW * scale;
        float drawH = bmpH * scale;
        float left = (viewW - drawW) * 0.5f;
        float top = (viewH - drawH) * 0.5f;
        out.set(left, top, left + drawW, top + drawH);
    }
}
