package dev.droidopenpilot.vision;

import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Opt-in QA of the app window during playback of a test file. Never export a live camera frame. */
public class ReplayViewportTest {
    @Test public void recordedCurve() throws Exception {
        var args=InstrumentationRegistry.getArguments();
        String clip=args.getString("clip",""), run=args.getString("replayPreview","");
        assumeTrue(!run.isEmpty());
        assertTrue(run.matches("[A-Za-z0-9_-]{1,40}") && clip.matches("[A-Za-z0-9_-]{1,40}"));
        int second=Integer.parseInt(args.getString("second","18"));
        assertTrue(second>=3 && second<=120);
        var ctx=InstrumentationRegistry.getInstrumentation().getTargetContext();
        File input=new File(ctx.getCacheDir(),clip+".mp4");
        File output=new File(ctx.getCacheDir(),run+".png");
        assertTrue(input.isFile());
        CountDownLatch done=new CountDownLatch(1);
        AtomicInteger result=new AtomicInteger(-1);
        Bitmap[] picture={null};
        long[] times={0,0,0,0};
        try (ActivityScenario<VisionActivity> scene=ActivityScenario.launch(VisionActivity.class)) {
            scene.onActivity(a -> {
                a.select(Uri.fromFile(input));
                a.display.listener=(s,t) -> {
                    if (!a.replaying() || s.timeUs<1_000_000 || !s.mono || picture[0]!=null) return;
                    if (times[0]==0) times[0]=t;
                    times[1]=t;
                    times[2]++;
                    times[3]=s.timeUs;
                    if (s.timeUs<second*1_000_000L) return;
                    var window=a.getWindow();
                    var view=window.getDecorView();
                    picture[0]=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
                    PixelCopy.request(window,picture[0],code -> {
                        result.set(a.replaying() && a.last!=null && a.last.timeUs>=second*1_000_000L ? code : -1);
                        done.countDown();
                    },new Handler(Looper.getMainLooper()));
                };
            });
            assertTrue("recorded file did not reach requested position",done.await(second*3L+15,TimeUnit.SECONDS));
            scene.onActivity(a -> {
                a.display.listener=null;
                System.out.println(a.optics());
            });
            assertEquals(PixelCopy.SUCCESS,result.get());
            assertTrue(output.createNewFile());
            try (FileOutputStream out=new FileOutputStream(output)) {
                assertTrue(picture[0].compress(Bitmap.CompressFormat.PNG,100,out));
            }
            assertTrue(times[2]>1 && times[1]>times[0]);
            System.out.println("videoUs="+times[3]+" rendered="+times[2]+" hz="+(times[2]-1)*1e9/(times[1]-times[0]));
        } finally {
            if (picture[0]!=null && done.getCount()==0) picture[0].recycle();
        }
    }
}
