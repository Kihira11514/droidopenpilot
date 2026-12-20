package dev.droidopenpilot.vision;

import android.os.SystemClock;
import android.os.BatteryManager;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Run with -e seconds 7200 -e run id. Record counters only; never save camera frames. */
public class SoakTest {
    @Test public void measure() throws Exception {
        var args=InstrumentationRegistry.getArguments();
        int seconds=Integer.parseInt(args.getString("seconds","0"));
        assumeTrue(seconds>0);
        String run=args.getString("run","");
        assertTrue(run.matches("[a-zA-Z0-9_-]{1,32}"));
        var ctx=InstrumentationRegistry.getInstrumentation().getTargetContext();
        var power=ctx.getSystemService(BatteryManager.class);
        File file=new File(ctx.getCacheDir(),"soak-"+run+".csv");
        assertTrue(file.createNewFile());
        try (BufferedWriter w=new BufferedWriter(new FileWriter(file));
             ActivityScenario<VisionActivity> scene=ActivityScenario.launch(VisionActivity.class)) {
            AtomicReference<VisionActivity> instance=new AtomicReference<>();
            scene.onActivity(instance::set);
            long start=0, first=0, last=-1, alive=SystemClock.elapsedRealtime();
            w.write("ms,frames,input_ms,app_ms,skew_ms,physical,mono,gpu,thermal,imu,battery,charging,camera_hz\n");
            long deadline=alive+20000;
            while (true) {
                // Sample actual head completions independently of any display decimation.
                VisionEngine.Stats st=instance.get().completed();
                long now=SystemClock.elapsedRealtime();
                if (st==null || st.frames==last) {
                    assertTrue("No new output", now<deadline);
                    SystemClock.sleep(50);
                    continue;
                }
                deadline=now+10000;
                long completed=st.completedNs/1_000_000L;
                if (start==0) { start=completed; first=st.frames; }
                assertTrue(st.frames>last);
                last=st.frames;
                int battery=power.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                w.write(String.format(Locale.US,"%d,%d,%.3f,%.3f,%.3f,%b,%b,%b,%d,%b,%d,%b,%.2f%n",
                        completed-start,last,st.inputMs,st.latencyMs,st.skewMs,st.physicalTime,st.mono,
                        st.gpu,st.thermal,Double.isFinite(st.gyro)&&Double.isFinite(st.acceleration),
                        battery,power.isCharging(),st.cameraHz));
                w.flush();
                assertTrue("Charging required",battery>15 || power.isCharging());
                if (completed-start>=seconds*1000L) break;
                SystemClock.sleep(1000);
            }
            assertTrue("No model output",last>first);
        }
    }
}
