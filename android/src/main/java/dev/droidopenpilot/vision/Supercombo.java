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
    private final ByteBuffer images;
    private final FloatBuffer values = buffer(2580 * 4).asFloatBuffer();
    private final OrtSession session;
    private final LegacyModel legacy;
    private static final String[] STATES = {"state_img_q", "state_desire_q", "state_feat_q"};

    Supercombo(AssetManager assets) throws IOException, OrtException {
        this(assets, false, Network.RELEASE);
    }
    final ImageEncoder encoder;
    private final FloatBuffer feature;

    Supercombo(AssetManager assets, boolean split, Network net) throws IOException, OrtException {
        this(assets,net,split,split);
    }

    private Supercombo(AssetManager assets, Network net, boolean split, boolean gpu) throws IOException, OrtException {
        feature = buffer(net.channels() * 4).asFloatBuffer();
        legacy = net.singleLens() ? new LegacyModel(assets,net) : null;
        if (legacy != null) {
            images=null;
            session=null;
            encoder=null;
            return;
        }
        images = split ? null : buffer(2 * Projection.FRAME);
        try (AssetFileDescriptor fd = assets.openFd(net.prefix + (split ? "head.onnx" : "driving_supercombo.onnx"));
             FileInputStream file = new FileInputStream(fd.getFileDescriptor());
             OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            ByteBuffer network = file.getChannel().map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getLength());
            // The planner runs after the GPU encoder. Keep its worker on a performance CPU.
            int threads = switch (Build.DEVICE) {
                case "bramble" -> split ? 2 : 4;
                case "bluejay", "Tetris", "M07" -> 2;
                default -> 3;
            };
            if (split && ("bramble".equals(Build.DEVICE) || "bluejay".equals(Build.DEVICE)))
                options.addConfigEntry("session.intra_op_thread_affinities","7,8");
            options.setIntraOpNumThreads(threads);
            options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");

            session = env.createSession(network, options);
        }
        try {
            encoder = split ? new ImageEncoder(assets, net, gpu) : null;
            if (split) inputs.put("view_3", OnnxTensor.createTensor(env, feature, new long[]{1,1,net.channels()}));
            else inputs.put("new_img", OnnxTensor.createTensor(env, images, new long[]{2,6,128,256}, OnnxJavaType.UINT8));
            inputs.put("desire", OnnxTensor.createTensor(env, new float[8]));
            // Japan, right-hand drive. Fixed timing inputs for passive bench use only.
            inputs.put("traffic_convention", OnnxTensor.createTensor(env, new float[][]{{0,1}}));
            inputs.put("action_t", OnnxTensor.createTensor(env, new float[][]{{0.2f,0.4f}}));
            outputs.put("outputs", OnnxTensor.createTensor(env, values, new long[]{1,2580}));
            for (int i = split ? 1 : 0; i < STATES.length; i++) {
                inputs.put(STATES[i], state(i));
                outputs.put("next_" + STATES[i], state(i));
            }
        } catch (IOException | OrtException | RuntimeException | LinkageError | OutOfMemoryError e) {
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
        return predict(frame,new float[values.capacity()]);
    }

    float[] predict(byte[] frame,float[] output) throws OrtException {
        if (frame.length!=2*Projection.FRAME || output.length!=values.capacity())
            throw new IllegalArgumentException("Inference buffer length");
        if (legacy != null) return legacy.predict(frame,output);
        if (encoder != null) encoder.encode(frame, feature);
        else { images.rewind(); images.put(frame).rewind(); }
        return predictHead(null,output);
    }

    float[] predictHead(FloatBuffer encoded,float[] data) throws OrtException {
        if (data.length!=values.capacity()) throw new IllegalArgumentException("Inference output size");
        if (encoded != null) {
            feature.rewind();
            feature.put(encoded).rewind();
        }
        try (OrtSession.Result result = session.run(inputs, outputs)) {
            if (result.size() != (encoder == null ? 4 : 3)) throw new IllegalStateException("Model output mismatch");
            values.rewind();
            values.get(data).rewind();
            for (float value : data) {
                if (!Float.isFinite(value)) throw new IllegalStateException("Invalid model output");
            }
            for (String name : STATES) {
                if (!inputs.containsKey(name)) continue;
                String next = "next_" + name;
                outputs.put(next, inputs.put(name, outputs.get(next)));
            }
            return data;
        }
    }

    static Supercombo open(AssetManager assets) throws IOException, OrtException {
        return open(assets, Network.RELEASE);
    }

    static Supercombo open(AssetManager assets, Network net) throws IOException, OrtException {
        if (!net.singleLens() && !Build.DEVICE.equals("M07")) {
            Supercombo candidate = null;
            try {
                candidate = new Supercombo(assets, true, net);
                candidate.checkAndReset(net);
                android.util.Log.i("Droidpilot", "GPU encoder verified");
                return candidate;
            } catch (OutOfMemoryError e) {
                if (candidate != null) candidate.close();
                throw e; // Do not attempt a second allocation on the CPU under memory pressure.
            } catch (Exception | LinkageError e) {
                if (candidate != null) candidate.close();
                android.util.Log.w("Droidpilot", "Falling back to CPU", e);
            }
        }
        return cpu(assets,net);
    }

    boolean accelerated() { return encoder!=null && encoder.accelerated(); }

    // Keep the full reference CPU graph for the official network. Other dual-input
    // models reuse their packaged LiteRT encoder on CPU if the GPU is unavailable.
    static Supercombo cpu(AssetManager assets, Network net) throws IOException, OrtException {
        boolean split=!net.prefix.isEmpty() && !net.singleLens();
        Supercombo fallback=new Supercombo(assets,net,split,false);
        if (split) {
            try { fallback.checkAndReset(net); }
            catch (OrtException | RuntimeException | LinkageError | OutOfMemoryError e) {
                fallback.close();
                throw e;
            }
        }
        return fallback;
    }

    private void checkAndReset(Network net) throws OrtException {
        byte[] sample = new byte[2 * Projection.FRAME];
        for (int i = 0; i < sample.length; i++) sample[i] = (byte)(i / 113);
        float[] out = predict(sample);
        if (Math.abs(out[66] - net.left) > .04f || Math.abs(out[531] - net.score) > .1f
                || Math.abs(out[1052] - net.distance) > .10f) {
            throw new IllegalStateException("GPU output outside reference tolerance");
        }
        encoder.reset();
        // Only a single inference has run: the pristine input buffers are now in outputs.
        for (int i = 1; i < STATES.length; i++) {
            String key = STATES[i], next = "next_" + key;
            outputs.put(next, inputs.put(key, outputs.get(next)));
        }
    }

    static void release(AutoCloseable resource) {
        if (resource == null) return;
        try { resource.close(); }
        catch (Exception | LinkageError e) { android.util.Log.w(StereoCamera.TAG,"Model resource close",e); }
    }

    private boolean closed;
    @Override public void close() {
        if (closed) return;
        closed=true;
        inputs.values().forEach(Supercombo::release);
        outputs.values().forEach(Supercombo::release);
        inputs.clear();
        outputs.clear();
        release(encoder);
        release(legacy);
        release(session);
    }
}
