package dev.droidopenpilot.vision;

import android.os.SystemClock;
import android.os.Build;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

/** On-device test only. Requires CAMERA permission and at least one rear camera. */
public class LiveCameraTest {
    private void awaitLens(ActivityScenario<VisionActivity> scene, String label) {
        long deadline = SystemClock.elapsedRealtime() + 12000;
        AtomicBoolean ready = new AtomicBoolean();
        do {
            scene.onActivity(a -> ready.set(label.contentEquals(
                    String.valueOf(a.findViewById(R.id.main_view).getContentDescription()))));
            if (ready.get()) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("No live model output for " + label);
    }

    @Test public void bothInputsSwapAndRestart() {
        boolean mono = Build.MODEL.equals("M07") || Build.MODEL.equals("A015");
        String large = mono ? "全景側・単眼" : StereoCamera.BEAM ? "背面2・全景" : "超広角";
        String smallLabel = mono ? "中央・単眼" : StereoCamera.BEAM ? "背面0・中央" : "メイン";
        try (ActivityScenario<VisionActivity> scene = ActivityScenario.launch(VisionActivity.class)) {
            awaitLens(scene, large);
            scene.onActivity(a -> {
                View small = a.findViewById(R.id.small_view);
                assertTrue(small.isShown() && small.getWidth() > 0 && small.getHeight() > 0);
                assertEquals(smallLabel + "を大きく表示", small.getContentDescription());
                assertTrue(small.performClick());
            });
            awaitLens(scene, smallLabel);
            scene.onActivity(a -> {
                View button = a.findViewById(R.id.toggle);
                assertTrue(button.performClick());
                assertNull(a.findViewById(R.id.main_view).getContentDescription());
                assertNull(a.findViewById(R.id.small_view).getContentDescription());
                assertTrue(button.performClick());
            });
            awaitLens(scene, smallLabel);
            if (Build.MODEL.equals("M07")) {
                scene.onActivity(a -> assertTrue(a.findViewById(R.id.camera).performClick()));
                awaitLens(scene, large);
                scene.onActivity(a -> assertEquals("標準へ", ((android.widget.Button)a.findViewById(R.id.camera)).getText().toString()));
            }
            scene.recreate();
            awaitLens(scene, large);
        }
    }
}
