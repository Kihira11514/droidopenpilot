package dev.droidopenpilot.vision;

import android.content.res.AssetManager;
import android.util.Log;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class InferenceTest {
    @Test public void compareThreeStepSequenceToDesktopCpu() throws Exception {
        AssetManager assets = InstrumentationRegistry.getInstrumentation().getTargetContext().getAssets();
        // ORT 1.23.2 CPU on macOS arm64. Compare lane y, edge y and plan x.
        int[] at = {0,66,132,198,536,602,1022,1052};
        float[][] expected = {
            {-4.4492f,-1.7109f,1.6416f,4.3945f,-5.3047f,4.0781f,7.7461f,12.8594f},
            {-4.3320f,-1.7197f,1.4229f,4.0703f,-4.3945f,3.5137f,8.1250f,13.4766f},
            {-4.1406f,-1.6006f,1.3574f,4.0977f,-4.1211f,3.6094f,8.7031f,14.4219f},
        };
        byte[] image = new byte[2 * Projection.FRAME];
        try (Supercombo model = new Supercombo(assets)) {
            for (int k = 0; k < 3; k++) {
                for (int j = 0; j < image.length; j++) image[j] = (byte)(j / 113 + k * 17);
                float[] out = model.predict(image);
                float[] actual = new float[at.length];
                for (int i = 0; i < at.length; i++) actual[i] = out[at[i]];
                Log.i("DroidpilotTest", "step=" + k + " " + Arrays.toString(actual));
                assertArrayEquals("step " + k, expected[k], actual, .01f);
            }
        }
    }

    @Test public void selectedBackendMatchesCpuAcrossImageHistory() throws Exception {
        AssetManager assets = InstrumentationRegistry.getInstrumentation().getTargetContext().getAssets();
        byte[] frame = new byte[2 * Projection.FRAME];
        float[][] reference = new float[8][];
        double maxLane = 0, maxDistance = 0;
        for (int run = 0; run < 2; run++) {
            try (Supercombo m = run == 0 ? new Supercombo(assets) : Supercombo.open(assets)) {
                if (run == 1) Log.i("DroidpilotTest", "Backend " + (m.encoder == null ? "CPU" : "GPU"));
                for (int k = 0; k < reference.length; k++) {
                    for (int j = 0; j < frame.length; j++) frame[j] = (byte)(j / 113 + k * 17);
                    float[] out = m.predict(frame);
                    if (run == 0) { reference[k] = out; continue; }
                    for (int i : new int[]{531, 533}) {
                        double actual = 1 / (1 + Math.exp(-out[i]));
                        double expected = 1 / (1 + Math.exp(-reference[k][i]));
                        maxLane = Math.max(maxLane, Math.abs(actual - expected));
                    }
                    for (int i : new int[]{66, 132, 1052, 1053}) {
                        maxDistance = Math.max(maxDistance, Math.abs(out[i] - reference[k][i]));
                    }
                }
            }
        }
        Log.i("DroidpilotTest", "maxLane=" + maxLane + " maxDistance=" + maxDistance);
        assertTrue(maxLane < .03);
        assertTrue(maxDistance < .20);
    }

    @Test public void allPackagedNetworksLoadWithFreshHistory() throws Exception {
        AssetManager assets = InstrumentationRegistry.getInstrumentation().getTargetContext().getAssets();
        byte[] frame = new byte[2 * Projection.FRAME];
        for (Network net : Network.values()) {
            for (int i=0;i<frame.length;i++) frame[i]=(byte)(i/113);
            try (Supercombo model = Supercombo.open(assets,net)) {
                float[] y = model.predict(frame);
                assertEquals(net.title, net.left,y[66],.04f);
                assertEquals(net.title, net.score,y[531],.1f);
                assertEquals(net.title, net.distance,y[1052],.10f);
                for (int i=0;i<frame.length;i++) frame[i]+=17;
                float[] second=model.predict(frame);
                double expected=switch(net) {
                    case STAR -> -1.584334;
                    case ARNE -> -1.682969;
                    case SATO -> -1.679320;
                    case DRAGON -> -1.475759;
                    case ICHIRO -> -1.473804;
                    case CHEDDAR -> -1.527318;
                    default -> -1.719613;
                };
                assertEquals(net.title,expected,second[66],.04);
            }
        }
    }

    @Test public void fallbackUsesSameSplitWeightsOnCpu() throws Exception {
        AssetManager assets=InstrumentationRegistry.getInstrumentation().getTargetContext().getAssets();
        byte[] frame=new byte[2*Projection.FRAME];
        for (int i=0;i<frame.length;i++) frame[i]=(byte)(i/113);
        for (Network net:new Network[]{Network.STAR,Network.DRAGON,Network.CHEDDAR,Network.SMOKED}) {
            try (Supercombo m=Supercombo.cpu(assets,net)) {
                assertFalse(m.accelerated());
                float[] y=m.predict(frame);
                assertEquals(net.title,net.left,y[66],.04f);
                assertEquals(net.title,net.score,y[531],.1f);
                assertEquals(net.title,net.distance,y[1052],.1f);
            }
        }
    }

    @Test public void nativePreviewMatchesJavaReference() {
        byte[] bytes = new byte[2 * Projection.FRAME];
        new java.util.Random(381).nextBytes(bytes);
        int[] ref = new int[Projection.W * Projection.H], actual = new int[ref.length];
        for (int offset : new int[]{0, Projection.FRAME}) {
            Projection.preview(bytes, offset, ref);
            Pixels.preview(bytes, offset, actual);
            assertArrayEquals(ref, actual);
        }
    }
}
