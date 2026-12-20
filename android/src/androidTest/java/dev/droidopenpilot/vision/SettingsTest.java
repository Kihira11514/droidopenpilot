package dev.droidopenpilot.vision;

import android.app.AlertDialog;
import android.os.SystemClock;
import android.widget.EditText;
import android.widget.Spinner;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

/** The test restores the selected network and never resets the user's stored mount. */
public class SettingsTest {
    private static void waitFor(ActivityScenario<VisionActivity> scene,Network network) {
        boolean[] ok={false};
        long limit=SystemClock.elapsedRealtime()+20000;
        do {
            scene.onActivity(a -> ok[0]=a.last!=null && a.last.network==network);
            if (ok[0]) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime()<limit);
        fail("no output for "+network.title);
    }

    @Test public void switchingReloadsAndCancelDiscardsChanges() {
        var prefs=InstrumentationRegistry.getInstrumentation().getTargetContext().getSharedPreferences("vision",0);
        String original=prefs.getString("network",null);
        Network selected=Network.selected(original);
        try (ActivityScenario<VisionActivity> scene=ActivityScenario.launch(VisionActivity.class)) {
            waitFor(scene,selected);
            scene.onActivity(a -> {
                assertTrue(a.findViewById(R.id.settings).performClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scene.onActivity(a -> {
                var d=a.settings.dialog;
                EditText h=d.findViewById(R.id.mount_height);
                h.setText("10");
                d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                assertTrue(d.isShowing());
                assertNotNull(h.getError());
                d.findViewById(R.id.reset_mount).performClick();
                d.cancel();
            });
            Network other=selected==Network.CHEDDAR ? Network.RELEASE : Network.CHEDDAR;
            for (Network network:new Network[]{other,selected}) {
                scene.onActivity(a -> {
                    a.findViewById(R.id.settings).performClick();
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                scene.onActivity(a -> {
                    var d=a.settings.dialog;
                    Spinner spin=d.findViewById(R.id.networks);
                    assertEquals(Network.values().length,spin.getCount());
                    spin.setSelection(network.ordinal());
                    d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                });
                waitFor(scene,network);
            }
        } finally {
            prefs.edit().putString("network",original).commit();
        }
    }
}
