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
}
