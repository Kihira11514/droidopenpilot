package dev.droidopenpilot.vision;

/** Immutable rendering geometry carried with a specific packed frame.
 * Coordinates are expressed on a 512-unit-wide canvas, preserving aspect ratio. */
final class RoadProjection {
    static final RoadProjection NARROW=new RoadProjection(Projection.W,Projection.H,910,256,47.6,Optics.IDENTITY);
    static final RoadProjection WIDE=new RoadProjection(Projection.W,Projection.H,455,256,151.8,Optics.IDENTITY);
    final int width, height;
    final float bottom;
    private final double focal, cx, cy;
    private final double[] r;

    private RoadProjection(int width,int height,double focal,double cx,double cy,double[] rotation) {
        this.width=width;
        this.height=height;
        this.bottom=Projection.W*(float)height/width;
        this.focal=focal;
        this.cx=cx;
        this.cy=cy;
        this.r=rotation;
    }

    static RoadProjection video(int width,int height,VideoOptics lens,Alignment.Angles angles) {
        if (width<2 || width>16384 || height<2 || height>width)
            throw new IllegalArgumentException("Invalid landscape dimensions");
        int w=Math.min(960,width), h=Math.max(1,(int)Math.round((double)w*height/width));
        return new RoadProjection(w,h,Projection.W*lens.lens.ratio,Projection.W*lens.center,
                Projection.W*lens.horizon*h/w,Alignment.rotation(angles.roll,angles.pitch,angles.yaw));
    }

    boolean project(double x,double y,double z,float[] dst) {
        double depth=r[0]*x+r[1]*y+r[2]*z;
        if (!(depth>1e-5)) return false;
        dst[0]=(float)(cx+focal*(r[3]*x+r[4]*y+r[5]*z)/depth);
        dst[1]=(float)(cy+focal*(r[6]*x+r[7]*y+r[8]*z)/depth);
        return Float.isFinite(dst[0]) && Float.isFinite(dst[1]);
    }

    // Map the four source corners with R transpose to clip border-replicated
    // model pixels when a virtual lens extends beyond the recording.
    boolean corner(int i,RoadProjection target,float[] dst) {
        double u=((i==0 || i==3 ? 0 : Projection.W)-cx)/focal;
        double v=((i<2 ? 0 : bottom)-cy)/focal;
        return target.project(r[0]+r[3]*u+r[6]*v,r[1]+r[4]*u+r[7]*v,r[2]+r[5]*u+r[8]*v,dst);
    }
}
