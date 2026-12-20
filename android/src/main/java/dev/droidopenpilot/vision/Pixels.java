package dev.droidopenpilot.vision;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/** JNI only touches buffers for the duration of the call. */
final class Pixels {
    static { System.loadLibrary("vision"); }

    static native void preferPerformanceCores();
    static void normalize(byte[] older, byte[] current, FloatBuffer input) {
        images(older,current,writable(input),false);
    }
    static void legacy(byte[] older, byte[] current, FloatBuffer input) {
        images(older,current,writable(input),true);
    }
    private static FloatBuffer writable(FloatBuffer output) {
        if (output==null || output.isReadOnly() || output.order()!=java.nio.ByteOrder.nativeOrder())
            throw new IllegalArgumentException("Invalid frame destination");
        return output;
    }
    private static native void images(byte[] older, byte[] current, FloatBuffer input, boolean legacy);
    static void remap(double[] lens, int width, int height, int row, int pixel, ByteBuffer indices) {
        if (indices==null || indices.isReadOnly()) throw new IllegalArgumentException("Read-only map");
        project(lens,width,height,row,pixel,indices);
    }
    private static native void project(double[] lens, int width, int height, int row, int pixel, ByteBuffer indices);
    static native void gather(ByteBuffer plane, int position, int remaining, ByteBuffer indices, byte[] output, int start);
    static native void recording(ByteBuffer y, int yRow, int yStep, ByteBuffer u, int uRow, int uStep,
                                 ByteBuffer v, int vRow, int vStep, int w, int h, int[] argb, int cols, int rows);
    static native void preview(byte[] frame, int offset, int[] argb);
}
