package dev.droidopenpilot.vision;

import android.net.Uri;
import android.os.Bundle;
import android.os.Debug;
import android.os.SystemClock;
import android.widget.Button;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

public class RecoveryTest {
    private static final Set<String> OWNED = Set.of("physical-cameras","motion","planner");

    private static long threads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.isAlive() && OWNED.contains(thread.getName())).count();
    }

    private static void await(ActivityScenario<VisionActivity> scene, boolean live) {
        AtomicBoolean ready=new AtomicBoolean();
        long until=SystemClock.elapsedRealtime()+20_000;
        do {
            scene.onActivity(a -> {
                if (live) ready.set(a.last!=null && a.last.timeUs<0 && a.last.frames>5);
                else ready.set(a.completed()==null && "開始".contentEquals(((Button)a.findViewById(R.id.toggle)).getText()));
            });
            if (ready.get() && (live || threads()==0)) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime()<until);
        fail("Expected live="+live+", threads="+threads());
    }

    @Test public void badVideoReleasesNativeSessionAndCameraRestarts() throws Exception {
        var instrumentation=InstrumentationRegistry.getInstrumentation();
        File bad=File.createTempFile("empty-stream-", ".mp4",instrumentation.getTargetContext().getCacheDir());
        StringBuilder info=new StringBuilder();
        try (var scene=ActivityScenario.launch(VisionActivity.class)) {
            await(scene,true);
            for (int i=0;i<3;i++) {
                scene.onActivity(a -> a.select(Uri.fromFile(bad)));
                await(scene,false);
                info.append("failed video ").append(i+1).append(" stopped threads=").append(threads())
                        .append(" nativeKiB=").append(Debug.getNativeHeapAllocatedSize()/1024).append("\n");
                scene.onActivity(a -> a.select(null));
                await(scene,true);
                assertTrue(threads()<=3);
            }
            scene.onActivity(a -> { a.select(null); a.select(null); a.select(null); });
            await(scene,true);
            scene.onActivity(a -> a.findViewById(R.id.toggle).performClick());
            await(scene,false);
            Bundle report=new Bundle();
            report.putString("stream",info.append("rapid restart passed, stopped threads=").append(threads()).append("\n").toString());
            instrumentation.sendStatus(0,report);
        } finally {
            assertTrue(bad.delete() || !bad.exists());
        }
    }

    private static java.nio.ByteBuffer map(int... indices) {
        var result=PipelineTest.direct(4*indices.length);
        result.asIntBuffer().put(indices);
        return result;
    }

    @Test public void invalidNativeBuffersThrowThenRecover() {
        int n=Projection.FRAME;
        var plane=PipelineTest.direct(32);
        byte[] frame=new byte[2*n];
        byte[] output={7,8,9,10};
        assertThrows(IllegalArgumentException.class, () -> Pixels.gather(plane,0,32,map(-1),output,0));
        assertThrows(IllegalArgumentException.class, () -> Pixels.gather(plane,16,17,map(16),output,0));
        assertThrows(IllegalArgumentException.class, () -> Pixels.gather(plane,16,16,map(16),output,0));
        assertThrows(IllegalArgumentException.class, () -> Pixels.gather(plane,0,8,map(0,1),output,3));
        assertThrows(IllegalArgumentException.class, () -> Pixels.normalize(frame,frame,plane.asFloatBuffer()));
        assertThrows(IllegalArgumentException.class, () -> Pixels.preview(frame,n+1,new int[4*Projection.PLANE]));
        assertArrayEquals(new byte[]{7,8,9,10},output);
        plane.put(0,(byte)53);
        var table=PipelineTest.direct(4*Projection.PLANE);
        assertThrows(IllegalArgumentException.class, () -> Pixels.remap(new double[34],640,480,640,1,table));
        assertThrows(IllegalArgumentException.class, () -> Pixels.remap(new double[34],640,480,640,1,table.asReadOnlyBuffer()));
        assertThrows(IllegalArgumentException.class, () -> Pixels.remap(new double[33],640,480,640,1,table));
        Pixels.gather(plane,0,32,map(0),output,2);
        assertArrayEquals(new byte[]{7,8,53,10},output);
    }
}
