package dev.droidopenpilot.vision;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.os.Build;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;
import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/** One thread owns the session. Alternate state buffers to avoid copying history. */
final class Supercombo implements AutoCloseable {
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final Map<String, OnnxTensor> inputs = new HashMap<>(), outputs = new HashMap<>();
    private final ByteBuffer images = buffer(2 * Projection.FRAME);
    private final FloatBuffer values = buffer(2580 * 4).asFloatBuffer();
    private final OrtSession session;
    private static final String[] STATES = {"state_img_q", "state_desire_q", "state_feat_q"};

    Supercombo(AssetManager assets) throws IOException, OrtException {
        try (AssetFileDescriptor fd = assets.openFd("driving_supercombo.onnx");
             FileInputStream file = new FileInputStream(fd.getFileDescriptor());
             OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            ByteBuffer network = file.getChannel().map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getLength());
            // Medians on the same input sequence favor different CPU counts on the two Pixels.
            int threads = switch (Build.DEVICE) {
                case "bramble" -> 4;
                case "bluejay" -> 2;
                default -> 3;
            };
            options.setIntraOpNumThreads(threads);
            options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            session = env.createSession(network, options);
        }
        try {
            inputs.put("new_img", OnnxTensor.createTensor(env, images, new long[]{2,6,128,256}, OnnxJavaType.UINT8));
            inputs.put("desire", OnnxTensor.createTensor(env, new float[8]));
            // Japan, right-hand drive. Fixed timing inputs for passive bench use only.
            inputs.put("traffic_convention", OnnxTensor.createTensor(env, new float[][]{{0,1}}));
            inputs.put("action_t", OnnxTensor.createTensor(env, new float[][]{{0.2f,0.4f}}));
            outputs.put("outputs", OnnxTensor.createTensor(env, values, new long[]{1,2580}));
            for (int i = 0; i < STATES.length; i++) {
                inputs.put(STATES[i], state(i));
                outputs.put("next_" + STATES[i], state(i));
            }
        } catch (OrtException | RuntimeException e) {
            close();
            throw e;
        }
    }

    private static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    private OnnxTensor state(int i) throws OrtException {
        if (i == 0) return OnnxTensor.createTensor(env, buffer(10 * Projection.FRAME),
                new long[]{2,5,6,128,256}, OnnxJavaType.UINT8);
        int n = i == 1 ? 132 : 128, d = i == 1 ? 8 : 512;
        return OnnxTensor.createTensor(env, buffer(n * d * 4).asFloatBuffer(), new long[]{n,1,d});
    }

    float[] predict(byte[] frame) throws OrtException {
        images.rewind();
        images.put(frame).rewind();
        try (OrtSession.Result result = session.run(inputs, outputs)) {
            if (result.size() != 4) throw new IllegalStateException("Model output mismatch");
            float[] data = new float[values.capacity()];
            values.rewind();
            values.get(data).rewind();
            for (float value : data) {
                if (!Float.isFinite(value)) throw new IllegalStateException("Invalid model output");
            }
            for (String name : STATES) {
                String next = "next_" + name;
                outputs.put(next, inputs.put(name, outputs.get(next)));
            }
            return data;
        }
    }

    @Override public void close() throws OrtException {
        inputs.values().forEach(OnnxTensor::close);
        outputs.values().forEach(OnnxTensor::close);
        session.close();
    }
}
