package dev.droidopenpilot.vision;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/** JNI only touches buffers for the duration of the call. */
final class Pixels {
    static { System.loadLibrary("vision"); }

    static native void preferPerformanceCores();
    static native void normalize(byte[] older, byte[] current, FloatBuffer input);
    static native void gather(ByteBuffer plane, int position, int remaining, int[] indices, byte[] output, int start);
    static native void preview(byte[] frame, int offset, int[] argb);
}
