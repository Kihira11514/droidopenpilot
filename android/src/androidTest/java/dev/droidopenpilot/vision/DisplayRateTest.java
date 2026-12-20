package dev.droidopenpilot.vision;

import android.content.SharedPreferences;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Short live test. No images are collected. Only counts frames committed after BOTH views drew. */
public class DisplayRateTest {
    private record Sample(VisionEngine.Stats s,long commitNs) {}

    @Test public void measureDualDisplay() throws Exception {
        var args=InstrumentationRegistry.getArguments();
        String name=args.getString("displayRun","");
        assumeTrue(!name.isEmpty());
        assertTrue(name.matches("[A-Za-z0-9_-]{1,40}"));
        int seconds=Integer.parseInt(args.getString("seconds","45"));
        assertTrue(seconds>=5 && seconds<=120);
        var ctx=InstrumentationRegistry.getInstrumentation().getTargetContext();
        var prefs=ctx.getSharedPreferences("vision",0);
        String[] keys={"fastCapture","light","steady"};
        var saved=new HashMap<String,Boolean>();
        SharedPreferences.Editor edit=prefs.edit();
        for (String key:keys) {
            if (!args.containsKey(key)) continue;
            saved.put(key,prefs.contains(key) ? prefs.getBoolean(key,false) : null);
            edit.putBoolean(key,Boolean.parseBoolean(args.getString(key)));
        }
        String requested=args.getString("network","");
        String original=prefs.getString("network",null);
        Network expected=requested.isEmpty() ? Network.selected(original) : Network.valueOf(requested);
        if (!requested.isEmpty()) edit.putString("network",expected.name());
        File trace=new File(ctx.getCacheDir(),"display-"+name+".csv");
        assertTrue(trace.createNewFile());
        ArrayList<Sample> rows=new ArrayList<>(24*seconds+1);
        CountDownLatch done=new CountDownLatch(1);
        try {
            assertTrue(edit.commit());
            try (ActivityScenario<VisionActivity> scene=ActivityScenario.launch(VisionActivity.class)) {
                scene.onActivity(a -> a.display.listener=(s,t) -> {
                    if (s.frames<50 || done.getCount()==0) return;
                    rows.add(new Sample(s,t));
                    if (t-rows.get(0).commitNs>=seconds*1_000_000_000L) done.countDown();
                });
                boolean complete=done.await(seconds+25,TimeUnit.SECONDS);
                scene.onActivity(a -> {
                    a.display.listener=null;
                    android.os.Bundle info=new android.os.Bundle();
                    info.putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT,"\n"+a.optics()+"\n");
                    InstrumentationRegistry.getInstrumentation().sendStatus(0,info);
                });
                assertTrue("No complete display interval", complete);
            }
        } finally {
            var restore=prefs.edit();
            saved.forEach((key,old) -> { if (old==null) restore.remove(key); else restore.putBoolean(key,old); });
            if (!requested.isEmpty()) restore.putString("network",original);
            assertTrue(restore.commit());
            try (BufferedWriter w=new BufferedWriter(new FileWriter(trace))) {
                w.write("frame,stamp_ns,done_ns,commit_ns,input_ms,app_ms,pack_ms,image_ms,queue_ms,head_ms,skew_ms,physical,mono,gpu,thermal,camera_hz,imu,network,main_row_ms,wide_row_ms\n");
                for (Sample row:rows) {
                    VisionEngine.Stats s=row.s;
                    w.write(String.format(Locale.US,"%d,%d,%d,%d,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%b,%b,%b,%d,%.3f,%b,%s,%.3f,%.3f%n",
                            s.frames,s.stampNs,s.completedNs,row.commitNs,s.inputMs,s.latencyMs,
                            s.packMs,s.imageMs,s.queueMs,s.headMs,s.skewMs,s.physicalTime,s.mono,s.gpu,
                            s.thermal,s.cameraHz,Double.isFinite(s.gyro)&&Double.isFinite(s.acceleration),s.network.name(),s.mainRowMs,s.wideRowMs));
                }
            }
        }
        long before=0, lastStamp=0, lastCommit=0;
        for (Sample row:rows) {
            assertTrue(row.s.frames>before && row.s.stampNs>lastStamp && row.commitNs>lastCommit);
            assertTrue(row.commitNs>=row.s.completedNs);
            assertEquals(expected,row.s.network);
            assertFalse("Both rear lenses required",row.s.mono);
            before=row.s.frames; lastStamp=row.s.stampNs; lastCommit=row.commitNs;
        }
        assertTrue(rows.size()>1);
    }
}
