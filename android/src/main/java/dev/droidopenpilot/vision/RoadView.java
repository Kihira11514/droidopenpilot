package dev.droidopenpilot.vision;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Pixel coordinates here are those of modeld's virtual cameras. */
final class RoadView extends View {
    private final Bitmap bitmap = Bitmap.createBitmap(Projection.W, Projection.H, Bitmap.Config.ARGB_8888);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private float[] output;
    private boolean wide, overlay;
    private String label;
    private final float dp;

    RoadView(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        setClipToOutline(true);
    }

    void update(int[] rgb, boolean wide, float[] output, boolean overlay, boolean mono) {
        bitmap.setPixels(rgb, 0, Projection.W, 0, 0, Projection.W, Projection.H);
        if (this.output == null || this.wide != wide) {
            String lens = mono ? (wide ? "全景側・単眼" : "中央・単眼") : (wide ? "超広角" : "メイン");
            label = lens;
            setContentDescription(overlay ? lens : lens + "を大きく表示");
        }
        this.wide = wide;
        this.output = output;
        this.overlay = overlay;
        invalidate();
    }

    void clear() {
        output = null;
        setContentDescription(null);
        bitmap.eraseColor(0);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (output == null) return;
        float w = getWidth(), h = getHeight();
        float scale = Math.min(w / Projection.W, h / Projection.H);
        canvas.save();
        canvas.translate((w - scale * Projection.W) / 2, (h - scale * Projection.H) / 2);
        canvas.scale(scale, scale);
        rect.set(0, 0, Projection.W, Projection.H);
        canvas.clipRect(rect);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        canvas.drawBitmap(bitmap, null, rect, paint);
        if (overlay) {
            for (int i = 0; i < 4; i++) {
                float p = (float) (1 / (1 + Math.exp(-output[529 + i * 2])));
                if (p >= .50f) drawLine(canvas, i * 66, false, Color.argb((int)(p * 235), 255, 255, 255));
            }
            drawLine(canvas, 917, true, 0xff74ffcc);
        }
        canvas.restore();
        float x = Math.max(0, (w - scale * Projection.W) / 2) + 8 * dp;
        float y = Math.max(0, (h - scale * Projection.H) / 2) + 8 * dp;
        paint.setTextSize(11 * dp);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xbf0a1216);
        rect.set(x, y, x + paint.measureText(label) + 16 * dp, y + 22 * dp);
        canvas.drawRoundRect(rect, 5 * dp, 5 * dp, paint);
        paint.setColor(Color.WHITE);
        canvas.drawText(label, x + 8 * dp, y + 15 * dp, paint);
    }

    // lane_lines are sampled on X_IDXS. plan is 33 time samples of 15 values.
    private void drawLine(Canvas c, int start, boolean plan, int color) {
        float f = wide ? 455 : 910;
        float cy = wide ? 151.8f : 47.6f;
        path.reset();
        boolean active = false;
        for (int i = 0; i < 33; i++) {
            int idx = start + i * (plan ? 15 : 2);
            float x = plan ? output[idx++] : 192f * i * i / 1024;
            if (x < 3 || x > 85) { active = false; continue; }
            float u = 256 + f * output[idx] / x;
            float v = cy + f * (output[idx + 1] + (plan ? 1.22f : 0)) / x;
            if (active) path.lineTo(u, v);
            else path.moveTo(u, v);
            active = true;
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(plan ? 5 : 2);
        paint.setColor(0x66000000);
        c.drawPath(path, paint);
        paint.setStrokeWidth(plan ? 3 : 1);
        paint.setColor(color);
        c.drawPath(path, paint);
    }
}
