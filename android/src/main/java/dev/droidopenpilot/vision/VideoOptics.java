package dev.droidopenpilot.vision;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;

/** Rectilinear front recordings only. No live camera parameters or saved mount state here. */
final class VideoOptics {
    // Ratios refer to the recording after any edits. These are priors, not EXIF measurements.
    enum Lens {
        AUTO("自動・前方約61°  /  推定保留時は約74°",1141.5/1344),
        ROAD("前方映像・約61°  /  OS04C10 標準を目安",1141.5/1344),
        DASH("ドラレコ・約74°",.66),
        WIDE("広角・約90°",.5),
        NARROW("望遠・約52°",1.025),
        OS_MAIN("OS04C10 標準  1344×760",1141.5/1344),
        OS_WIDE("OS04C10 広角  1344×760",425.25/1344),
        AR_MAIN("AR0231 / OX03C10 標準  1928×1208",2648./1928),
        AR_WIDE("AR0231 / OX03C10 広角  1928×1208",567./1928),
        LEGACY("従来の動画設定・約74°  /  中心固定",.66);

        final String title;
        final double ratio;
        Lens(String name, double ratio) { this.title=name; this.ratio=ratio; }
        boolean estimateCenter() { return this==AUTO || this==ROAD || this==DASH || this==WIDE || this==NARROW; }
        static Lens selected(String name) {
            for (Lens lens:values()) if (lens.name().equals(name)) return lens;
            return AUTO;
        }
    }

    final Lens lens;
    final double center, horizon;
    final boolean detected;

    VideoOptics(Lens preset) {
        this(preset,.5,preset.estimateCenter() || preset==Lens.LEGACY ? .60 : .50,false);
    }

    private VideoOptics(Lens lens, double center, double horizon, boolean detected) {
        this.lens=lens==Lens.AUTO && !detected ? Lens.DASH : lens;
        this.center=center;
        this.horizon=horizon;
        this.detected=detected;
    }

    Optics camera(int width, int height) {
        return new Optics(width*lens.ratio,width*center,height*horizon);
    }

    String summary() {
        return String.format(Locale.US,"動画・単眼  水平約 %.1f°  %s  %.1f%% / %.1f%%",
                Math.toDegrees(2*Math.atan(.5/lens.ratio)),
                detected ? "消失点推定" : lens.estimateCenter() ? "推定保留・初期中心" : "固定中心",
                100*center,100*horizon);
    }

    /** Short luma-only prepass, then lock one coarse projection for the entire recording.
     * Opposite edge directions vote independently. Never steer the crop as the road bends.
     * This is a video input prior. calibrationd still estimates the residual mounting angles.
     */
    static final class Probe {
        private static final int W=480, H=270, SAMPLES=9, BINS=300, SLOPES=50, MAX=10;
        private final int[] luma=new int[W*H], votes=new int[2*SLOPES*BINS];
        private final double[] xs=new double[SAMPLES], ys=new double[SAMPLES];
        private final double[] slopes=new double[MAX*2], x90=new double[MAX*2], peak=new double[MAX*2];
        private int valid, frames;
        boolean done() { return frames>=2*SAMPLES-1; }

        void add(ByteBuffer image, int width, int height, int row, int pixel) {
            if (done() || (frames++ & 1)!=0 || width<W || height<H) return;
            if (row<=0 || pixel<=0 || (height-1L)*row+(width-1L)*pixel>=image.remaining())
                throw new IllegalArgumentException("Truncated video Y plane");
            int start=image.position();
            for (int j=0;j<H;j++) {
                int a=start+(int)((4*j+1L)*height/(4*H))*row;
                int b=start+(int)((4*j+3L)*height/(4*H))*row;
                for (int i=0;i<W;i++) {
                    int c=(int)((4*i+1L)*width/(4*W))*pixel;
                    int d=(int)((4*i+3L)*width/(4*W))*pixel;
                    luma[j*W+i]=((image.get(a+c)&255)+(image.get(a+d)&255)
                            +(image.get(b+c)&255)+(image.get(b+d)&255)+2)/4;
                }
            }
            Arrays.fill(votes,0);
            for (int y=127;y<=261;y++) for (int x=1;x<W-1;x++) {
                int i=y*W+x;
                int a=luma[i-W-1], b=luma[i-W+1], c=luma[i+W-1], d=luma[i+W+1];
                int dx=b+d-a-c+2*(luma[i+1]-luma[i-1]);
                if (Math.abs(dx)<=70) continue;
                int dy=c+d-a-b+2*(luma[i+W]-luma[i-W]);
                if (Math.abs(dy)<=28) continue;
                double ratio=-(double)dy/dx;
                int side=ratio>0 ? 1 : 0;
                int weight=Math.min(250,Math.abs(dx));
                for (int j=0;j<SLOPES;j++) {
                    double slope=(2*side-1)*(j+7)*.05;
                    if (Math.abs(ratio-slope)>=.42*Math.abs(slope)+.23) continue;
                    int col=(int)(50+(x+(243-y)*slope)*200/W);
                    if (col>0 && col<BINS-1) {
                        int k=(side*SLOPES+j)*BINS+col;
                        votes[k-1]+=weight;
                        votes[k]+=weight;
                        votes[k+1]+=weight;
                    }
                }
            }
            strongest(0);
            strongest(1);
            double best=7500;
            for (int a=0;a<MAX;a++) for (int b=MAX;b<MAX*2;b++) {
                if (peak[a]==0 || peak[b]==0) continue;
                double dy=(x90[b]-x90[a])/(slopes[a]-slopes[b]);
                double x=x90[a]+slopes[a]*dy, y=.90+dy*W/H;
                if (x<.35 || x>.65 || y<.40 || y>.80) continue;
                double asymmetry=(slopes[a]+slopes[b])/(slopes[a]-slopes[b]);
                double score=Math.sqrt(peak[a]*peak[b])*Math.exp(-(x-.5)*(x-.5)/.04-asymmetry*asymmetry/.28);
                if (score>best) { best=score; xs[valid]=x; ys[valid]=y; }
            }
            if (best>7500) valid++;
        }

        private void strongest(int side) {
            int base=side*SLOPES*BINS;
            for (int k=side*MAX;k<(side+1)*MAX;k++) {
                int top=0;
                for (int i=1;i<SLOPES*BINS;i++) if (votes[base+i]>votes[base+top]) top=i;
                int row=top/BINS, col=top%BINS;
                slopes[k]=(2*side-1)*(row+7)*.05;
                x90[k]=(col-49.5)/200;
                double offset=(x90[k]-.5)*(2*side-1);
                peak[k]=offset>=.045 && offset<=.34 ? votes[base+top] : 0;
                for (int j=Math.max(0,row-3); j<=Math.min(row+3,SLOPES-1);j++)
                    Arrays.fill(votes,base+j*BINS+Math.max(0,col-6),base+j*BINS+Math.min(BINS,col+7),0);
            }
        }

        private double median(double[] input) {
            double[] sorted=Arrays.copyOf(input,valid);
            Arrays.sort(sorted);
            return (sorted[(valid-1)/2]+sorted[valid/2])*.5;
        }

        VideoOptics result(Lens preset) {
            if (valid<6 || !preset.estimateCenter()) return new VideoOptics(preset);
            double x=median(xs), y=median(ys);
            int inliers=0;
            for (int i=0;i<valid;i++) if (Math.abs(xs[i]-x)<=.025 && Math.abs(ys[i]-y)<=.035) inliers++;
            if (inliers<6 || Math.abs(x-.5)>.09) return new VideoOptics(preset);
            return new VideoOptics(preset,x,y,true);
        }
    }
}
