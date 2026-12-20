package dev.droidopenpilot.vision;

import android.os.SystemClock;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

/** On-device test only. Requires CAMERA permission and two exposed rear cameras. */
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
        try (ActivityScenario<VisionActivity> scene = ActivityScenario.launch(VisionActivity.class)) {
            awaitLens(scene, "超広角");
            scene.onActivity(a -> {
                View small = a.findViewById(R.id.small_view);
                assertTrue(small.isShown() && small.getWidth() > 0 && small.getHeight() > 0);
                assertEquals("メインを大きく表示", small.getContentDescription());
                assertTrue(small.performClick());
            });
            awaitLens(scene, "メイン");
            scene.onActivity(a -> {
                View button = a.findViewById(R.id.toggle);
                assertTrue(button.performClick());
                assertNull(a.findViewById(R.id.main_view).getContentDescription());
                assertNull(a.findViewById(R.id.small_view).getContentDescription());
                assertTrue(button.performClick());
            });
            awaitLens(scene, "メイン");
            scene.recreate();
            awaitLens(scene, "超広角");
        }
    }
}
