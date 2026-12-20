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
    private float height;
    private boolean lanes, edges, lead, plan, uncertainty;

    void configure(android.content.SharedPreferences s) {
        lanes=s.getBoolean("lanes",true);
        edges=s.getBoolean("edges",true);
        lead=s.getBoolean("lead",true);
        plan=s.getBoolean("plan",true);
        uncertainty=s.getBoolean("uncertainty",false);
        invalidate();
    }
    private final float dp;

    RoadView(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        setClipToOutline(true);
    }

    void update(int[] rgb, boolean wide, float[] output, boolean overlay, boolean mono, double height) {
        this.height=(float)height;
        bitmap.setPixels(rgb, 0, Projection.W, 0, 0, Projection.W, Projection.H);
        if (this.output == null || this.wide != wide) {
            String lens = mono ? (wide ? "全景側・単眼" : "中央・単眼") : StereoCamera.BEAM ? (wide ? "背面2・全景" : "背面0・中央") : (wide ? "超広角" : "メイン");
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
            if (edges) for (int i = 0; i < 2; i++) {
                drawLine(canvas,536 + 66*i,false,0xfff5a167,0);
            }
            if (lanes) for (int i = 0; i < 4; i++) {
                float p = (float) (1 / (1 + Math.exp(-output[529 + i * 2])));
                if (p < .50f) continue;
                if (uncertainty && (i == 1 || i == 2)) {
                    drawLine(canvas, i*66, false, 0xab9fccff, -1);
                    drawLine(canvas, i*66, false, 0xab9fccff, 1);
                }
                drawLine(canvas, i * 66, false, Color.argb((int)(p * 235), 255, 255, 255),0);
            }
            if (plan) drawLine(canvas, 917, true, 0xff74ffcc,0);
            if (lead) drawLead(canvas);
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

    private void drawLead(Canvas c) {
        float distance=output[1907];
        if (output[2051]<0 || distance<2 || distance>150) return;
        float f=wide ? 455 : 910;
        float u=256+f*output[1908]/distance;
        float v=(wide ? 151.8f : 47.6f)+f*height/distance;
        if (u<0 || u>Projection.W || v<0 || v>Projection.H) return;
        paint.setColor(0xffffd361);
        paint.setStyle(Paint.Style.FILL);
        path.reset();
        path.moveTo(u-7,v-8); path.lineTo(u+7,v-8); path.lineTo(u,v); path.close();
        c.drawPath(path,paint);
        paint.setTextSize(10);
        String text=Math.round(distance) + " m  " + Math.round(100/(1+Math.exp(-output[2051]))) + "%";
        if (uncertainty) text+="  σ " + Math.round(Math.exp(output[1979])) + " m";
        float width=paint.measureText(text);
        float x=Math.min(Projection.W-width-5,Math.max(5,u-width/2));
        float y=Math.max(12,v-13);
        paint.setColor(0xda0a1216);
        rect.set(x-4,y-10,x+width+4,y+3);
        c.drawRoundRect(rect,3,3,paint);
        paint.setColor(0xffffd361);
        c.drawText(text,x,y,paint);
    }

    // lane_lines are sampled on X_IDXS. plan is 33 time samples of 15 values.
    private void drawLine(Canvas c, int start, boolean plan, int color, int sigma) {
        float f = wide ? 455 : 910;
        float cy = wide ? 151.8f : 47.6f;
        path.reset();
        boolean active = false;
        for (int i = 0; i < 33; i++) {
            int idx = start + i * (plan ? 15 : 2);
            float x = plan ? output[idx++] : 192f * i * i / 1024;
            if (x < 3 || x > 85) { active = false; continue; }
            float dy=sigma==0 ? 0 : (float)Math.exp(output[264+idx]);
            if (dy>3) { active=false; continue; }
            float u = 256 + f * (output[idx]+sigma*dy) / x;
            float v = cy + f * (output[idx + 1] + (plan ? height : 0)) / x;
            if (active) path.lineTo(u, v);
            else path.moveTo(u, v);
            active = true;
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(plan ? 5 : 2);
        paint.setColor(0x66000000);
        if (sigma==0) c.drawPath(path, paint);
        paint.setStrokeWidth(plan ? 3 : sigma==0 ? 1 : .65f);
        paint.setColor(color);
        c.drawPath(path, paint);
    }
}
