package dev.droidopenpilot.vision;

import android.net.Uri;
import android.os.SystemClock;
import android.widget.Button;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class ReplayUiTest {
    private static void await(ActivityScenario<VisionActivity> scene, String lens) {
        long deadline = SystemClock.elapsedRealtime() + 15000;
        AtomicBoolean ready = new AtomicBoolean();
        while (SystemClock.elapsedRealtime() < deadline) {
            scene.onActivity(a -> ready.set(lens.equals(a.findViewById(R.id.main_view).getContentDescription())));
            if (ready.get()) return;
            SystemClock.sleep(100);
        }
        fail("Replay did not display " + lens);
    }

    @Test public void pauseSwapResumeAndReturnToCamera() {
        String name = InstrumentationRegistry.getArguments().getString("clip", "");
        assumeTrue(!name.isEmpty());
        assertTrue(name.matches("[A-Za-z0-9_-]+"));
        try (ActivityScenario<VisionActivity> scene = ActivityScenario.launch(VisionActivity.class)) {
            scene.onActivity(a -> a.select(Uri.fromFile(new File(a.getCacheDir(), name + ".mp4"))));
            boolean original=InstrumentationRegistry.getInstrumentation().getTargetContext()
                    .getSharedPreferences("vision",0).getBoolean("sourcePreview",true);
            await(scene, original ? "元映像・単眼" : "全景側・単眼");
            scene.onActivity(a -> {
                Button toggle = a.findViewById(R.id.toggle);
                toggle.performClick();
                assertEquals("再開", toggle.getText().toString());
                a.findViewById(R.id.small_view).performClick();
                toggle.performClick();
                assertEquals("一時停止", toggle.getText().toString());
            });
            await(scene, "中央・単眼");
            scene.onActivity(a -> a.findViewById(R.id.camera).performClick());
            await(scene, (android.os.Build.MODEL.equals("M07") || android.os.Build.MODEL.equals("A015")) ? "全景側・単眼" : StereoCamera.BEAM ? "背面2・全景" : "超広角");
        }
    }
}
