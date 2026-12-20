package dev.droidopenpilot.vision;

import android.content.res.AssetManager;
import ai.onnxruntime.*;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;

/** Two consecutive narrow YUV frames and 512 recurrent floats. No GPU or wide input. */
final class LegacyModel implements AutoCloseable {
    private static final int N=Projection.FRAME;
    private final OrtEnvironment env=OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final Map<String,OnnxTensor> inputs=new HashMap<>(), outputs=new HashMap<>();
    private final LegacyLayout layout;
    private final FloatBuffer images=buffer(2*N), history=buffer(512), result;
    private final byte[] previous=new byte[N];
    private final float[] raw;

    private static FloatBuffer buffer(int n) {
        return ByteBuffer.allocateDirect(4*n).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    LegacyModel(AssetManager assets, Network network) throws OrtException, IOException {
        layout=new LegacyLayout(network);
        raw=new float[layout.length];
        result=buffer(raw.length);
        try (var fd=assets.openFd(network.prefix+"driving_supercombo.onnx");
             var file=new FileInputStream(fd.getFileDescriptor());
             var opts=new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(3);
            opts.addConfigEntry("session.intra_op.allow_spinning","0");
            session=env.createSession(file.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    fd.getStartOffset(),fd.getLength()),opts);
        }
        try {
            inputs.put("desire",OnnxTensor.createTensor(env,new float[1][8]));
            inputs.put("traffic_convention",OnnxTensor.createTensor(env,new float[][]{{0,1}}));
            inputs.put("input_imgs",OnnxTensor.createTensor(env,images,new long[]{1,12,128,256}));
            inputs.put("initial_state",OnnxTensor.createTensor(env,history,new long[]{1,512}));
            outputs.put("outputs",OnnxTensor.createTensor(env,result,new long[]{1,layout.length}));
        } catch (OrtException | RuntimeException | LinkageError | OutOfMemoryError ex) {
            close();
            throw ex;
        }
    }

    float[] predict(byte[] pair,float[] output) throws OrtException {
        if (pair.length!=2*N) throw new IllegalArgumentException("Frame length");
        images.rewind();
        Pixels.legacy(previous,pair,images);
        try (var values=session.run(inputs,outputs)) {
            if (values.size()!=1) throw new IllegalStateException("Legacy output mismatch");
            result.rewind();
            result.get(raw);
            result.rewind();
            layout.display(raw,output);
            history.rewind();
            history.put(raw,raw.length-512,512);
            history.rewind();
            System.arraycopy(pair,0,previous,0,N);
            return output;
        }
    }

    @Override public void close() {
        inputs.values().forEach(Supercombo::release);
        outputs.values().forEach(Supercombo::release);
        inputs.clear();
        outputs.clear();
        Supercombo.release(session);
    }
}
