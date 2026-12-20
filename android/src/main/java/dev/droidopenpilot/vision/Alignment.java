package dev.droidopenpilot.vision;

import java.util.Arrays;

/** Estimate optical-axis correction from v1.0 camera odometry, reset for every new source. */
final class Alignment {
    static final class Angles {
        final double yaw, pitch;
        final boolean valid;
        Angles(double yaw, double pitch, boolean valid) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.valid = valid;
        }
    }

    private static final int BLOCK = 40;
    private final double[] right = new double[BLOCK], down = new double[BLOCK];
    private volatile Angles current = new Angles(0, 0, false);
    private int count, skip = 10;
    private final byte[] last = new byte[512];
    private boolean seen;

    Angles get() { return current; }

    private static double median(double[] a) {
        Arrays.sort(a);
        return .5 * (a[BLOCK/2 - 1] + a[BLOCK/2]);
    }

    private static double deviation(double[] a, double center) {
        for (int i = 0; i < a.length; i++) a[i] = Math.abs(a[i] - center);
        return median(a);
    }

    // Reject stationary live previews even if the network guesses a nonzero speed indoors.
    private boolean hasMotion(byte[] pair) {
        int change = 0;
        for (int i = 0; i < last.length; i++) {
            byte value = pair[(i * 253) % (4 * Projection.PLANE)];
            change += Math.abs((value & 255) - (last[i] & 255));
            last[i] = value;
        }
        boolean moving = seen && change > 3 * last.length;
        seen = true;
        return moving;
    }

    void observe(float[] out, byte[] livePair) {
        boolean moving = livePair == null || hasMotion(livePair);
        if (skip > 0) { skip--; return; }
        float forward = out[887], turn = out[892];
        if (!moving || !Float.isFinite(forward) || !Float.isFinite(turn) || !Float.isFinite(out[888])
                || !Float.isFinite(out[889]) || forward < 6.7f || Math.abs(turn) > .035f) return;
        right[count] = Math.atan2(out[888], forward);
        down[count] = Math.atan2(out[889], forward);
        if (++count < BLOCK) return;
        count = 0;
        double dx = median(right), dy = median(down);
        if (deviation(right, dx) > .012 || deviation(down, dy) > .018) return;
        double yaw = current.yaw + (Math.abs(dx) > .005 ? dx : 0);
        double pitch = current.pitch + (Math.abs(dy) > .006 ? dy : 0);
        if (Math.abs(yaw) > .10 || Math.abs(pitch) > .16) return;
        current = new Angles(Math.rint(yaw * 10000) / 10000, Math.rint(pitch * 10000) / 10000, true);
        skip = 10;
    }
}
