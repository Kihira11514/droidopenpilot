package dev.droidopenpilot.vision;

/** Lens intrinsics after the ISP's centre crop. R,t map a main-camera ray to this sensor.
 * Camera2 pose quaternions map the common reference frame into each optical frame.
 */
final class Optics {
    static final double[] IDENTITY = {1,0,0,0,1,0,0,0,1};
    final double fx, fy, cx, cy, skew;
    final double[] d, rotation, offset;
    final boolean factory;
    final double height;

    Optics(double f, double x, double y) {
        this(f,f,x,y,0,null,IDENTITY,new double[3],false,1.22);
    }

    private Optics(double fx, double fy, double cx, double cy, double skew, double[] d,
                   double[] rotation, double[] offset, boolean factory, double height) {
        this.fx = fx; this.fy = fy; this.cx = cx; this.cy = cy; this.skew = skew;
        this.d = d; this.rotation = rotation; this.offset = offset;
        this.factory = factory; this.height = height;
    }

    static boolean finite(float[] values, int n) {
        if (values == null || values.length != n) return false;
        for (float x : values) if (!Float.isFinite(x)) return false;
        return true;
    }

    /** Camera2 returns a per-capture K on some autofocus cameras. Use it only
     * in the native sensor coordinate system, with bounded jitter for stable maps. */
    static float[] selectIntrinsics(float[] fixed,float[] previous,float[] measured,int w,int h) {
        if (!finite(measured,5) || w<=0 || h<=0 || measured[0]<w*.1 || measured[1]<h*.1
                || measured[0]>w*10. || measured[1]>h*10. || measured[2]<=0 || measured[2]>=w
                || measured[3]<=0 || measured[3]>=h) return fixed;
        if (finite(fixed,5) && fixed[0]>0 && fixed[1]>0) {
            for (int i=0;i<2;i++) if (Math.abs(measured[i]-fixed[i])>fixed[i]*.2) return fixed;
        }
        if (finite(previous,5) && previous[0]>0 && previous[1]>0) {
            boolean close=true;
            for (int i=0;i<5;i++) close &= Math.abs(previous[i]-measured[i])<=1;
            if (close) return previous;
        }
        return measured;
    }

    static double[] matrix(float[] q) {
        if (!finite(q,4)) return null;
        double x=q[0],y=q[1],z=q[2],w=q[3], n=x*x+y*y+z*z+w*w;
        if (Math.abs(n-1) > .01) return null;
        double t=2/n;
        return new double[]{1-t*(y*y+z*z), t*(x*y-z*w), t*(x*z+y*w),
                t*(x*y+z*w), 1-t*(x*x+z*z), t*(y*z-x*w),
                t*(x*z-y*w), t*(y*z+x*w), 1-t*(x*x+y*y)};
    }

    static Optics create(int width, int height, int left, int top, int cropW, int cropH,
                         double fallback, float[] k, float[] distortion, float[] mainQ, float[] q,
                         float[] mainT, float[] t, double mount) {
        boolean factory = finite(k,5) && k[0] > 0 && k[1] > 0 && cropW > 0 && cropH > 0;
        double fx=fallback, fy=fallback, cx=width*.5, cy=height*.5, skew=0;
        double[] d=null, r=IDENTITY, delta=new double[3];
        if (factory) {
            double scale = Math.max((double)width/cropW, (double)height/cropH);
            fx=k[0]*scale; fy=k[1]*scale;
            cx+=(k[2]-left-.5*cropW)*scale;
            cy+=(k[3]-top-.5*cropH)*scale;
            skew=k[4]*scale;
            if (finite(distortion,5)) {
                d=new double[5];
                for (int i=0;i<5;i++) d[i]=distortion[i];
            }
        }
        double[] a=matrix(mainQ), b=matrix(q);
        if (a!=null && b!=null) {
            r=new double[9];
            for (int i=0;i<9;i++) for (int j=0;j<3;j++) r[i]+=b[i/3*3+j]*a[i%3*3+j];
            if (finite(mainT,3) && finite(t,3)) {
                for (int i=0;i<9;i++) delta[i/3]+=b[i]*(mainT[i%3]-t[i%3]);
            }
        }
        return new Optics(fx,fy,cx,cy,skew,d,r,delta,factory,mount);
    }

    // X4100 firmware reports about 9.5 mm for the 50 mm Beam Pro rear pair.
    // Keep the reported direction and rotation, replacing only this known placeholder length.
    Optics beamBaseline() {
        double n = Math.hypot(Math.hypot(offset[0],offset[1]),offset[2]);
        if (!(n > .008 && n < .011)) return this;
        double[] t = offset.clone();
        for (int i=0; i<3; i++) t[i] *= .050/n;
        return new Optics(fx,fy,cx,cy,skew,d,rotation,t,factory,height);
    }

    // Inverse image sampling, Brown-Conrady order k1,k2,k3,p1,p2 (Camera2).
    // Correct parallax on the ground plane. Use the rotation at infinity above the horizon.
    void project(double x, double y, double z, double down, double[] uv) {
        double invDepth = Math.max(0, down) / height;
        double X = rotation[0]*x+rotation[1]*y+rotation[2]*z+offset[0]*invDepth;
        double Y = rotation[3]*x+rotation[4]*y+rotation[5]*z+offset[1]*invDepth;
        double Z = rotation[6]*x+rotation[7]*y+rotation[8]*z+offset[2]*invDepth;
        double u=X/Z, v=Y/Z;
        if (d!=null) {
            double r2=u*u+v*v, radial=1+r2*(d[0]+r2*(d[1]+r2*d[2]));
            double xy=2*u*v;
            double dx=d[3]*xy+d[4]*(r2+2*u*u);
            double dy=d[4]*xy+d[3]*(r2+2*v*v);
            u=u*radial+dx; v=v*radial+dy;
        }
        uv[0]=cx+fx*u+skew*v;
        uv[1]=cy+fy*v;
    }
}
