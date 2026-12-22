package dev.droidopenpilot.vision;

import android.app.AlertDialog;
import android.os.SystemClock;
import android.net.Uri;
import android.widget.TextView;
import java.io.File;
import java.nio.file.Files;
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

    @Test public void golfDiagnosticsRoundTrip() {
        var inst=InstrumentationRegistry.getInstrumentation();
        var prefs=inst.getTargetContext().getSharedPreferences("vision",0);
        String original=prefs.getString("profile",null);
        Network network=Network.selected(prefs.getString("network",null));
        try (var scene=ActivityScenario.launch(VisionActivity.class)) {
            waitFor(scene,network);
            scene.onActivity(a -> assertTrue(a.findViewById(R.id.settings).performClick()));
            inst.waitForIdleSync();
            scene.onActivity(a -> {
                var d=a.settings.dialog;
                a.settings.selectVehicle("Volkswagen Golf 8.5 日本仕様 2025\nゴルフ8.5 ハッチバック / MIB4 / 実車未確認\nDroidpilot");
                assertTrue(d.findViewById(R.id.spec_suggestion).performClick());
                assertEquals(Signals.Profile.GOLF85.ordinal(),((Spinner)d.findViewById(R.id.profile)).getSelectedItemPosition());
                assertEquals("2.62",((EditText)d.findViewById(R.id.wheelbase)).getText().toString());
                d.cancel();
            });
            assertEquals(original,prefs.getString("profile",null));
            var monitor=inst.addMonitor(VehicleActivity.class.getName(),null,false);
            scene.onActivity(a -> assertTrue(a.findViewById(R.id.diagnostics).performClick()));
            var vehicle=inst.waitForMonitorWithTimeout(monitor,5000);
            assertNotNull(vehicle);
            inst.waitForIdleSync();
            inst.runOnMainSync(vehicle::finish);
            inst.waitForIdleSync();
            waitFor(scene,network);
        }
    }

    @Test public void recordingStaysOfflineInSettings() throws Exception {
        var ctx=InstrumentationRegistry.getInstrumentation().getTargetContext();
        var prefs=ctx.getSharedPreferences("vision",0);
        String format=prefs.getString("profile",null);
        File fixture=File.createTempFile("candump-", ".log",ctx.getCacheDir());
        String sample="(1.000000) can0 0FC##1"+"0000000000000000C012C012C012C012"+String.join("",java.util.Collections.nCopies(48,"00"))+"\n";
        Files.write(fixture.toPath(),sample.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        try (ActivityScenario<VisionActivity> scene=ActivityScenario.launch(VisionActivity.class)) {
            waitFor(scene,Network.selected(prefs.getString("network","")));
            scene.onActivity(a -> a.findViewById(R.id.settings).performClick());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scene.onActivity(a -> {
                Spinner spin=a.settings.dialog.findViewById(R.id.profile);
                spin.setSelection(Signals.Profile.MEB24.ordinal());
                a.settings.openLog(Uri.fromFile(fixture));
            });
            boolean[] ready={false};
            long limit=SystemClock.elapsedRealtime()+5000;
            do {
                scene.onActivity(a -> {
                    TextView result=a.settings.dialog.findViewById(R.id.can_summary);
                    ready[0]=result.getText().toString().contains("36.0 〜 36.0 km/h");
                    assertEquals(0,a.received());
                });
                if (ready[0]) break;
                SystemClock.sleep(50);
            } while (SystemClock.elapsedRealtime()<limit);
            assertTrue(ready[0]);
            scene.onActivity(a -> a.settings.dialog.cancel());
            assertEquals(format,prefs.getString("profile",null));
        } finally { Files.deleteIfExists(fixture.toPath()); }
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
                a.settings.selectVehicle("Volkswagen ID.4 2024-25\nACC\nsunny, openpilot");
                Spinner format=d.findViewById(R.id.profile);
                assertEquals(0,format.getSelectedItemPosition());
                assertTrue(d.findViewById(R.id.spec_suggestion).performClick());
                assertEquals(Signals.Profile.MEB24.ordinal(),format.getSelectedItemPosition());
                assertEquals("2.77",((EditText)d.findViewById(R.id.wheelbase)).getText().toString());
                a.settings.selectVehicle("BMW E90 2005-11\nCruise\nBMW-E8x-E9x");
                assertEquals(0,format.getSelectedItemPosition());
                assertTrue(d.findViewById(R.id.spec_suggestion).performClick());
                assertEquals(Signals.Profile.BMW_FORK.ordinal(),format.getSelectedItemPosition());
                assertEquals("2.76",((EditText)d.findViewById(R.id.wheelbase)).getText().toString());
                EditText h=d.findViewById(R.id.mount_height);
                h.setText("10");
                d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                assertTrue(d.isShowing());
                assertNotNull(h.getError());
                d.findViewById(R.id.reset_mount).performClick();
                d.cancel();
            });
            Network other=selected==Network.CHEDDAR ? Network.RELEASE : Network.CHEDDAR;
            for (Network network:new Network[]{other,Network.STAR,Network.ARNE,Network.SATO,Network.SUNNY,selected}) {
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
