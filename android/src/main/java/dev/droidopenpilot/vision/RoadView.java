package dev.droidopenpilot.vision;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Pixel coordinates here are those of modeld's virtual cameras. */
final class RoadView extends View {
    private final Bitmap virtual = Bitmap.createBitmap(Projection.W, Projection.H, Bitmap.Config.ARGB_8888);
    private Bitmap bitmap=virtual, original;
    private RoadProjection view=RoadProjection.NARROW;
    private final float[] uv=new float[2];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    // The pipeline recycles its frame as soon as update() returns. Drawing can
    // happen later on the next vsync, so never keep a pipeline-owned array.
    private final float[] snapshot=new float[2580];
    private float[] output;
    private DisplayMeter.Frame frame;
    private boolean wide, overlay;
    private String label;
    private float height;
    private boolean lanes, edges, lead, plan, uncertainty, simulation;

    void configure(android.content.SharedPreferences s) {
        lanes=s.getBoolean("lanes",true);
        edges=s.getBoolean("edges",true);
        lead=s.getBoolean("lead",true);
        plan=s.getBoolean("plan",true);
        simulation=s.getBoolean("simulation",true);
        uncertainty=s.getBoolean("uncertainty",false);
        invalidate();
    }
    private final float dp;

    RoadView(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        setClipToOutline(true);
    }

    void update(int[] rgb, boolean wide, float[] output, boolean overlay, DisplayMeter.Frame frame) {
        this.frame=frame;
        boolean mono=frame.result.mono;
        double height=frame.result.height;
        this.height=(float)height;
        boolean raw=wide && frame.result.sourcePreview;
        view=raw ? frame.result.recording : wide ? RoadProjection.WIDE : RoadProjection.NARROW;
        if (raw && (original==null || original.getWidth()!=view.width || original.getHeight()!=view.height))
            original=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888);
        bitmap=raw ? original : virtual;
        bitmap.setPixels(rgb,0,view.width,0,0,view.width,view.height);
        if (this.output == null || this.wide != wide) {
            String lens = raw ? "元映像・単眼" : mono ? (wide ? "全景側・単眼" : "中央・単眼") : StereoCamera.BEAM ? (wide ? "背面2・全景" : "背面0・中央") : (wide ? "超広角" : "メイン");
            label = lens;
            setContentDescription(overlay ? lens : lens + "を大きく表示");
        }
        this.wide = wide;
        if (overlay) System.arraycopy(output,0,snapshot,0,snapshot.length);
        this.output = snapshot;
        this.overlay = overlay;
        invalidate();
    }

    void clear() {
        output = null;
        frame = null;
        setContentDescription(null);
        original=null;
        bitmap=virtual;
        bitmap.eraseColor(0);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (output == null) return;
        float w = getWidth(), h = getHeight();
        float scale = Math.min(w / Projection.W, h / view.bottom);
        canvas.save();
        canvas.translate((w - scale * Projection.W) / 2, (h - scale * view.bottom) / 2);
        canvas.scale(scale, scale);
        rect.set(0,0,Projection.W,view.bottom);
        canvas.clipRect(rect);
        RoadProjection source=frame.result.recording;
        if (source!=null && view!=source) {
            path.reset();
            boolean ok=true;
            for (int i=0;i<4;i++) {
                if (!source.corner(i,view,uv)) { ok=false; break; }
                if (i==0) path.moveTo(uv[0],uv[1]);
                else path.lineTo(uv[0],uv[1]);
            }
            if (ok) { path.close(); canvas.clipPath(path); }
        }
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
            if (simulation && frame!=null && frame.result.simulation!=null) drawArc(canvas,frame.result.simulation);
            if (lead) drawLead(canvas);
        }
        canvas.restore();
        float x = Math.max(0, (w - scale * Projection.W) / 2) + 8 * dp;
        float y = Math.max(0, (h - scale * view.bottom) / 2) + 8 * dp;
        paint.setTextSize(11 * dp);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xbf0a1216);
        rect.set(x, y, x + paint.measureText(label) + 16 * dp, y + 22 * dp);
        canvas.drawRoundRect(rect, 5 * dp, 5 * dp, paint);
        paint.setColor(Color.WHITE);
        canvas.drawText(label, x + 8 * dp, y + 15 * dp, paint);
        if (canvas.isHardwareAccelerated() && frame!=null) frame.drawn |= overlay ? 1 : 2;
    }

    // Dots at 0.1 s steps, up to 1.5 s, using current simulated wheel angle.
    // Stop before the path could wrap back into the image behind the vehicle.
    private void drawArc(Canvas c, SteeringSimulation.Sample s) {
        paint.setStyle(Paint.Style.FILL);
        for (int i=1;i<=15;i++) {
            double t=i*.1;
            if (Math.abs(s.curvature()*s.speed()*t)>Math.PI*.5) break;
            double x=s.x(t);
            if (x<3 || x>85) continue;
            if (!view.project(x,s.y(t),height,uv)) continue;
            float u=uv[0],v=uv[1];
            if (u<0 || u>Projection.W || v<0 || v>view.bottom) continue;
            paint.setColor(0xaf101522);
            c.drawCircle(u,v,2.2f,paint);
            paint.setColor(0xfffacc5b);
            c.drawCircle(u,v,1.35f,paint);
        }
    }

    private void drawLead(Canvas c) {
        float distance=output[1907];
        if (output[2051]<0 || distance<2 || distance>150) return;
        if (!view.project(distance,output[1908],height,uv)) return;
        float u=uv[0],v=uv[1];
        if (u<0 || u>Projection.W || v<0 || v>view.bottom) return;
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
        // Same horizon and hill inversion rules as model_renderer._update_model.
        float limit=Math.max(10,Math.min(85,output[917+32*15]));
        if (plan && output[2051]>=0 && output[1907]>=2) {
            float twice=output[1907]*2;
            limit=Math.min(limit,twice-Math.min(twice*.35f,10));
        }
        float minY=Float.POSITIVE_INFINITY;
        path.reset();
        boolean active = false;
        for (int i = 0; i < 33; i++) {
            int idx = start + i * (plan ? 15 : 2);
            float x = plan ? output[idx++] : 192f * i * i / 1024;
            if (x < 3 || x > limit) { active = false; continue; }
            float dy=sigma==0 ? 0 : (float)Math.exp(output[264+idx]);
            if (dy>3) { active=false; continue; }
            if (!view.project(x,output[idx]+sigma*dy,output[idx+1]+(plan ? height : 0),uv)) {
                active=false;
                continue;
            }
            float u=uv[0],v=uv[1];
            if (plan && v>minY) continue;
            minY=v;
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
