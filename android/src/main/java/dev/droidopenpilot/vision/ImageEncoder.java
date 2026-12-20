package dev.droidopenpilot.vision;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.gpu.GpuDelegate;

final class ImageEncoder implements AutoCloseable {
    private final FloatBuffer input = ByteBuffer.allocateDirect(24 * Projection.PLANE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    private final byte[][] history = new byte[4][2 * Projection.FRAME];
    private int pos;
    private final Interpreter interpreter;
    private final GpuDelegate delegate;

    boolean accelerated() { return delegate!=null; }

    ImageEncoder(AssetManager assets, Network net, boolean gpu) throws IOException {
        try (AssetFileDescriptor fd = assets.openFd((net == Network.SMOKED ? "" : net.prefix) + "encoder.tflite");
             FileInputStream file = new FileInputStream(fd.getFileDescriptor())) {
            var network = file.getChannel().map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getLength());
            Interpreter.Options options = new Interpreter.Options().setNumThreads(3);
            delegate = gpu ? new GpuDelegate(new GpuDelegate.Options()
                    .setPrecisionLossAllowed(true)
                    .setInferencePreference(GpuDelegate.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED)) : null;
            try {
                if (delegate!=null) options.addDelegate(delegate);
                interpreter = new Interpreter(network, options);
            } catch (RuntimeException | LinkageError | OutOfMemoryError e) {
                if (delegate!=null) delegate.close();
                throw e;
            }
        }
    }

    void encode(byte[] frame, FloatBuffer output) {
        // Gather the pair four updates ago and the current pair, grouped by lens.
        byte[] old = history[pos];
        Pixels.normalize(old, frame, input);
        System.arraycopy(frame, 0, old, 0, frame.length);
        pos = (pos+1) % history.length;
        input.rewind();
        output.rewind();
        interpreter.run(input, output);
        output.rewind();
    }

    void reset() {
        for (byte[] frame : history) java.util.Arrays.fill(frame, (byte)0);
        pos = 0;
    }

    @Override public void close() {
        try { interpreter.close(); }
        finally { if (delegate!=null) delegate.close(); }
    }
}
