package dev.droidopenpilot.vision;

import java.nio.ByteBuffer;

/** Camera2 YUV_420_888 to the paired MEDMODEL / SBIGMODEL frame in modeld. */
final class Projection {
    static final int W = 512, H = 256, PLANE = W * H / 4, FRAME = PLANE * 6;
    final float focal, cy;
    private final int width, height;
    private final float scale, horizon;
    private final int[][] offsets = {new int[4 * PLANE], new int[PLANE], new int[PLANE]};
    private final int[] rows = new int[3], pixels = new int[3];
    private final byte[][] raw = new byte[3][];

    Projection(boolean wide, int width, int height, float focalPixels) {
        this(wide, width, height, focalPixels, .5f);
    }

    Projection(boolean wide, int width, int height, float focalPixels, float horizon) {
        this.horizon = horizon;
        focal = wide ? 455f : 910f;
        cy = wide ? 151.8f : 47.6f;
        this.width = width;
        this.height = height;
        scale = focalPixels / focal;
    }

    // Equivalent to compile_warp.py with a centered principal point, zero extrinsics
    // and nearest-neighbor clipping. Chroma uses half-resolution coordinates.
    private void map(int plane, int rowStride, int pixelStride) {
        int step = plane == 0 ? 1 : 2;
        int[] table = offsets[plane];
        for (int y = 0; y < H / step; y++) {
            int sy = sample(y, cy / step, height / step, horizon);
            for (int x = 0; x < W / step; x++) {
                int sx = sample(x, W / (2f * step), width / step, .5f);
                int i = plane == 0 ? ((x % 2) * 2 + y % 2) * PLANE + (y / 2) * (W / 2) + x / 2
                                   : y * (W / 2) + x;
                table[i] = sy * rowStride + sx * pixelStride;
            }
        }
        rows[plane] = rowStride;
        pixels[plane] = pixelStride;
    }

    private int sample(int pos, float center, int size, float origin) {
        int i = (int) Math.rint((pos - center) * scale + size * origin);
        return Math.max(0, Math.min(size - 1, i));
    }

    void pack(int plane, ByteBuffer source, int rowStride, int pixelStride, byte[] dest, int base) {
        if (rowStride != rows[plane] || pixelStride != pixels[plane]) map(plane, rowStride, pixelStride);
        int length = source.remaining();
        if (raw[plane] == null || raw[plane].length < length) raw[plane] = new byte[length];
        if (length < offsets[plane][offsets[plane].length - 1] + 1) {
            throw new IllegalArgumentException("Truncated YUV plane");
        }
        byte[] input = raw[plane];
        source.get(input, 0, length);
        int[] index = offsets[plane];
        int start = base + (plane == 0 ? 0 : (plane + 3) * PLANE);
        for (int i = 0; i < index.length; i++) dest[start + i] = input[index[i]];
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
