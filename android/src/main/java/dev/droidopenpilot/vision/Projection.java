package dev.droidopenpilot.vision;

import java.nio.ByteBuffer;

/** Camera2 YUV_420_888 to the paired MEDMODEL / SBIGMODEL frame in modeld. */
final class Projection {
    static final int W = 512, H = 256, PLANE = W * H / 4, FRAME = PLANE * 6;
    private final double focal, cy;
    private final int width, height;
    private Optics optics;
    private double[] rotation;
    private final ByteBuffer[] offsets = new ByteBuffer[3];
    private double[] calibration;
    private final int[] rows = new int[3], pixels = new int[3];
    private final byte[][] raw = new byte[3][];

    Projection(boolean wide, int width, int height, float focalPixels) {
        this(wide, width, height, focalPixels, .5f);
    }

    Projection(boolean wide, int width, int height, float focalPixels, float horizon) {
        this(wide, width, height, focalPixels, horizon, 0, 0);
    }

    Projection(boolean wide, int width, int height, double focalPixels, double horizon, double yaw, double pitch) {
        this(wide, width, height, new Optics(focalPixels, width*.5, height*horizon), 0, -pitch, yaw);
    }

    Projection(boolean wide, int width, int height, Optics optics, double roll, double pitch, double yaw) {
        focal = wide ? 455f : 910f;
        cy = wide ? 151.8 : 47.6;
        this.width = width;
        this.height = height;
        remap(optics,roll,pitch,yaw);
    }

    boolean matches(int w, int h) { return width==w && height==h; }

    void remap(Optics camera, double roll, double pitch, double yaw) {
        optics = camera;
        rotation = Alignment.rotation(roll,pitch,yaw);
        calibration = null;
        java.util.Arrays.fill(rows,0);
    }

    // Shared by the Y and UV table builders. Keep direct offsets resident for the
    // lifetime of this projection. No int[] copy or pin on the camera thread per frame.
    private double[] parameters() {
        if (calibration == null) {
            double[] p = new double[34];
            System.arraycopy(rotation,0,p,0,9);
            System.arraycopy(optics.rotation,0,p,9,9);
            System.arraycopy(optics.offset,0,p,18,3);
            p[21]=optics.fx; p[22]=optics.fy; p[23]=optics.cx; p[24]=optics.cy; p[25]=optics.skew;
            if (optics.d!=null) System.arraycopy(optics.d,0,p,26,5);
            p[31]=optics.height; p[32]=cy; p[33]=focal;
            calibration=p;
        }
        return calibration;
    }

    private ByteBuffer table(int plane, int rowStride, int pixelStride, boolean direct) {
        if (rowStride<=0 || pixelStride<=0 || width<2 || height<2 ||
                (height-1L)*rowStride + (width-1L)*pixelStride > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid YUV layout");
        // Interleaved U/V planes normally only differ by their starting address.
        int slot=plane==2 && rows[1]==rowStride && pixels[1]==pixelStride ? 1 : plane;
        ByteBuffer map=offsets[slot];
        if (map==null || map.isDirect()!=direct) {
            int bytes=(slot==0 ? 4 : 1)*PLANE*Integer.BYTES;
            map=(direct ? ByteBuffer.allocateDirect(bytes) : ByteBuffer.allocate(bytes))
                    .order(java.nio.ByteOrder.nativeOrder());
            offsets[slot]=map;
            rows[slot]=0;
        }
        if (rows[slot]!=rowStride || pixels[slot]!=pixelStride) {
            if (direct) Pixels.remap(parameters(),width,height,rowStride,pixelStride,map);
            else referenceMap(slot,rowStride,pixelStride,map.asIntBuffer());
            rows[slot]=rowStride;
            pixels[slot]=pixelStride;
        }
        return map;
    }

    // JVM reference for the native projection. Chroma uses half resolution.
    private void referenceMap(int plane, int rowStride, int pixelStride, java.nio.IntBuffer table) {
        int step = plane == 0 ? 1 : 2;
        double[] uv = new double[2], m = rotation;
        for (int y = 0; y < H / step; y++) {
            double ry = (y * step - cy) / focal;
            for (int x = 0; x < W / step; x++) {
                double rx = (x * step - 256.) / focal;
                // Device (forward, right, down) to camera (right, down, forward).
                optics.project(m[3]+m[4]*rx+m[5]*ry, m[6]+m[7]*rx+m[8]*ry,
                        m[0]+m[1]*rx+m[2]*ry, ry, uv);
                int sx = sample(uv[0]/step, width/step);
                int sy = sample(uv[1]/step, height/step);
                int i = plane == 0 ? ((x % 2) * 2 + y % 2) * PLANE + (y / 2) * (W / 2) + x / 2
                                   : y * (W / 2) + x;
                table.put(i,sy * rowStride + sx * pixelStride);
            }
        }
    }

    private static int sample(double value, int size) {
        int i = (int) Math.rint(value);
        return Math.max(0, Math.min(size - 1, i));
    }

    void pack(int plane, ByteBuffer source, int rowStride, int pixelStride, byte[] dest, int base) {
        ByteBuffer map=table(plane,rowStride,pixelStride,source.isDirect());
        int length = source.remaining();
        int start = base + (plane == 0 ? 0 : (plane + 3) * PLANE);
        if (source.isDirect()) {
            Pixels.gather(source, source.position(), length, map, dest, start);
            return;
        }
        if (raw[plane] == null || raw[plane].length < length) raw[plane] = new byte[length];
        byte[] input = raw[plane];
        source.get(input, 0, length);
        var index=map.asIntBuffer();
        for (int i = 0; i < index.capacity(); i++) {
            int at=index.get(i);
            if (at < 0 || at >= length) throw new IllegalArgumentException("Truncated YUV plane");
            dest[start + i] = input[at];
        }
    }

    // Draw exactly what each of the two image inputs saw, including its crop.
    static void preview(byte[] frame, int base, int[] rgb) {
        for (int i = 0; i < PLANE; i++) {
            int u = (frame[base + 4 * PLANE + i] & 255) - 128;
            int v = (frame[base + 5 * PLANE + i] & 255) - 128;
            int offset = (i / (W / 2)) * W * 2 + (i % (W / 2)) * 2;
            int r = 409 * v + 128, g = -100 * u - 208 * v + 128, b = 516 * u + 128;
            for (int k = 0; k < 4; k++) {
                int y = 298 * ((frame[base + k * PLANE + i] & 255) - 16);
                rgb[offset + (k & 1) * W + (k >> 1)] = 0xff000000
                        | clamp((y + r) >> 8) << 16 | clamp((y + g) >> 8) << 8 | clamp((y + b) >> 8);
            }
        }
    }

    private static int clamp(int x) {
        return Math.min(255, Math.max(0, x));
    }
}
