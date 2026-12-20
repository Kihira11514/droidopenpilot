package dev.droidopenpilot.vision;

import android.content.res.AssetManager;
import ai.onnxruntime.*;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;

/** oremaxis/ichiropilot 1ad7628: previous and current narrow YUV, 512 recurrent floats.
 * Map its 5 plan hypotheses and 2 lead hypotheses into the display fields only.
 */
final class IchiroModel implements AutoCloseable {
    private static final int N = Projection.FRAME;
    private final float[] images = new float[2*N], history = new float[512];
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final Map<String,OnnxTensor> constants = new HashMap<>();

    IchiroModel(AssetManager assets) throws OrtException, IOException {
        try (var fd=assets.openFd("ichiro/driving_supercombo.onnx");
             var file=new FileInputStream(fd.getFileDescriptor());
             var opts=new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(3);
            opts.addConfigEntry("session.intra_op.allow_spinning","0");
            session=env.createSession(file.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    fd.getStartOffset(),fd.getLength()),opts);
        }
        try {
            constants.put("desire",OnnxTensor.createTensor(env,new float[1][8]));
            constants.put("traffic_convention",OnnxTensor.createTensor(env,new float[][]{{0,1}}));
        } catch (OrtException | RuntimeException | LinkageError | OutOfMemoryError ex) {
            close();
            throw ex;
        }
    }

    float[] predict(byte[] pair) throws OrtException {
        System.arraycopy(images,N,images,0,N);
        for (int i=0;i<N;i++) images[N+i]=pair[i]&255;
        try (var x=OnnxTensor.createTensor(env,FloatBuffer.wrap(images),new long[]{1,12,128,256});
             var state=OnnxTensor.createTensor(env,FloatBuffer.wrap(history),new long[]{1,512})) {
            var feed=new HashMap<>(constants);
            feed.put("input_imgs",x);
            feed.put("initial_state",state);
            try (var result=session.run(feed)) {
                float[] raw=((float[][])result.get(0).getValue())[0];
                if (raw.length!=6472) throw new IllegalStateException("IchiroPilot output size");
                for (float v:raw) if (!Float.isFinite(v)) throw new IllegalStateException("IchiroPilot output");
                System.arraycopy(raw,5960,history,0,512);
                return display(raw);
            }
        }
    }

    static float[] display(float[] raw) {
        float[] y=new float[2580];
        int best=0;
        for (int i=1;i<5;i++) if (raw[991*i+990]>raw[best+990]) best=991*i;
        System.arraycopy(raw,best,y,917,990);
        System.arraycopy(raw,4955,y,0,800);
        System.arraycopy(raw,5948,y,887,12);
        // Legacy nets do not estimate ground height, wide extrinsics or lateral action.
        y[907]=1.22f;
        y[913]=-10;
        for (int i=0;i<3;i++) {
            int lead=raw[5755+48+i]>=raw[5806+48+i] ? 5755 : 5806;
            System.arraycopy(raw,lead,y,1907+i*24,24);
            System.arraycopy(raw,lead+24,y,1979+i*24,24);
            y[2051+i]=raw[5857+i];
        }
        return y;
    }

    @Override public void close() {
        constants.values().forEach(Supercombo::release);
        constants.clear();
        Supercombo.release(session);
    }
}
