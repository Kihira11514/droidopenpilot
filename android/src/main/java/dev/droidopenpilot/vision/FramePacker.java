package dev.droidopenpilot.vision;

import android.graphics.Rect;
import android.media.Image;
import android.util.Size;
import java.nio.ByteBuffer;

/** Two physical camera outputs or two different crops of one monocular image. */
final class FramePacker {
    private final Projection[] projections = new Projection[2];
    private final Size[] sizes = new Size[2];
    final Alignment alignment;
    private final int[] revisions = new int[2];
    private StereoCamera.Lens main;
    private RoadProjection viewport;
    private VideoOptics video=new VideoOptics(VideoOptics.Lens.LEGACY);

    void configureVideo(VideoOptics geometry) {
        video=geometry;
        viewport=null;
        sizes[0]=sizes[1]=null;
        details=geometry.summary();
    }
    private final double measuredHeight;
    volatile String details = "レンズ情報待ち";
    private final String[] info = new String[2];
    private final long[] lastDetail = new long[2];

    FramePacker() { this(new Alignment(), 0); }
    FramePacker(Alignment alignment, double measuredHeight) {
        this.alignment = alignment;
        this.measuredHeight = measuredHeight;
    }

    double height() {
        Alignment.Angles a = angles==null ? alignment.get() : angles;
        if (measuredHeight > 0) return measuredHeight;
        return a.height >= .4 && a.height <= 3.5 ? a.height : 1.22;
    }
    private Alignment.Angles angles;

    private void updateMap() {
        Alignment.Angles next = alignment.get();
        if (angles != null && (angles.pitch != next.pitch || angles.yaw != next.yaw || angles.roll != next.roll || angles.height != next.height)) {
            sizes[0] = sizes[1] = null;
            viewport=null;
        }
        angles = next;
    }

    void camera(Image main, Image wide, StereoCamera.Lens[] lenses, byte[] dest) {
        updateMap();
        this.main = lenses[0];
        pack(0, main, lenses[0], dest);
        pack(1, wide == null ? main : wide, lenses[lenses.length - 1], dest);
    }

    void video(Image image, byte[] dest) {
        updateMap();
        pack(0, image, null, dest);
        pack(1, image, null, dest);
    }

    RoadProjection viewport() {
        if (viewport==null) viewport=RoadProjection.video(sizes[0].getWidth(),sizes[0].getHeight(),video,angles);
        return viewport;
    }

    static int[] sourcePreview(Image image,RoadProjection view,int[] reusable) {
        Rect crop=image.getCropRect();
        Image.Plane[] p=image.getPlanes();
        int count=view.width*view.height;
        int[] argb=reusable.length==count ? reusable : new int[count];
        Pixels.recording(window(p[0],crop,1).slice(),p[0].getRowStride(),p[0].getPixelStride(),
                window(p[1],crop,2).slice(),p[1].getRowStride(),p[1].getPixelStride(),
                window(p[2],crop,2).slice(),p[2].getRowStride(),p[2].getPixelStride(),
                crop.width(),crop.height(),argb,view.width,view.height);
        return argb;
    }

    private static ByteBuffer window(Image.Plane plane,Rect crop,int step) {
        ByteBuffer source=plane.getBuffer().duplicate();
        long start=source.position()+(long)(crop.top/step)*plane.getRowStride()+(long)(crop.left/step)*plane.getPixelStride();
        if (start<0 || start>=source.limit()) throw new IllegalArgumentException("Invalid YUV crop");
        source.position((int)start);
        return source;
    }

    private void pack(int index, Image image, StereoCamera.Lens lens, byte[] bytes) {
        Rect crop = image.getCropRect();
        Size size=sizes[index];
        boolean resized=size==null || size.getWidth()!=crop.width() || size.getHeight()!=crop.height();
        if (lens==null && resized) viewport=null;
        if (resized || (lens!=null && revisions[index]!=lens.revision)) {
            if (resized) sizes[index]=size=new Size(crop.width(),crop.height());
            int w = size.getWidth(), h = size.getHeight();
            Optics camera = lens == null ? video.camera(w,h) : lens.optics(size,main,height());
            if (lens!=null) revisions[index]=lens.revision;
            // Keep the map current even when the ISP changes crop each frame. Limit
            // allocations for the human-readable settings summary to one per second.
            long now=android.os.SystemClock.elapsedRealtime();
            if (lens!=null && (resized || now-lastDetail[index]>=1000)) {
                lastDetail[index]=now;
                info[index] = String.format(java.util.Locale.US, "%s  %s  %d×%d  水平約 %.1f°  f %.1f / %.1f px  中心 %.1f, %.1f  %s",
                        StereoCamera.BEAM ? "背面"+lens.id : index == 0 ? "標準" : lens == main ? "同一入力" : "広角",
                        camera.factory ? "工場値" : "概算",w,h,
                        Math.toDegrees(Math.atan2(camera.cx,camera.fx)+Math.atan2(w-camera.cx,camera.fx)),camera.fx,camera.fy,camera.cx,camera.cy,
                        lens.halCorrected ? "端末補正" : camera.d != null ? "歪み補正" : "歪み値なし");
                if (index == 1) {
                    double[] r = camera.rotation, t = camera.offset;
                    double angle = Math.acos(Math.max(-1,Math.min(1,(r[0]+r[4]+r[8]-1)*.5)));
                    details = info[0] + (lens == main ? "\n単眼から2画角" : "\n" + info[1] +
                            (r == Optics.IDENTITY ? "\n相対姿勢なし" : String.format(java.util.Locale.US,
                            "\n相対回転 %.2f°  基線 %.1f mm",Math.toDegrees(angle),1000*Math.hypot(Math.hypot(t[0],t[1]),t[2]))));
                    if (projections[index]==null) android.util.Log.i(StereoCamera.TAG, details.replace('\n',' '));
                }
            }
            // A calibration update changes the mapping, not the number of output pixels.
            Projection p = projections[index];
            if (p != null && p.matches(w,h)) p.remap(camera,angles.roll,angles.pitch,angles.yaw);
            else projections[index] = new Projection(index == 1,w,h,camera,angles.roll,angles.pitch,angles.yaw);
        }
        Image.Plane[] planes = image.getPlanes();
        for (int p = 0; p < 3; p++) {
            int step = p == 0 ? 1 : 2;
            int row = planes[p].getRowStride(), pixel = planes[p].getPixelStride();
            ByteBuffer source=window(planes[p],crop,step);
            projections[index].pack(p, source, row, pixel, bytes, index * Projection.FRAME);
        }
    }
}
