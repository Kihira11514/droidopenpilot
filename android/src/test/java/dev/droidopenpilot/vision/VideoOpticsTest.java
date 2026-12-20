package dev.droidopenpilot.vision;

import java.nio.ByteBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class VideoOpticsTest {
    @Test public void rejectsWeakEvidenceAndMalformedBuffers() {
        var p=new VideoOptics.Probe();
        ByteBuffer blank=ByteBuffer.allocate(480*270);
        for (int i=0;i<17;i++) p.add(blank,480,270,480,1);
        assertTrue(p.done());
        var camera=p.result(VideoOptics.Lens.DASH);
        assertFalse(camera.detected);
        assertEquals(.60,camera.horizon,0);
        assertEquals(.5,camera.center,0);
        assertThrows(IllegalArgumentException.class,
                () -> new VideoOptics.Probe().add(blank,480,270,481,1));
    }

    @Test public void estimatesStaticConvergenceWithPaddingAndOneOutlier() {
        int stride=512, start=16;
        var p=new VideoOptics.Probe();
        for (int i=0;i<17;i++) {
            ByteBuffer data=ByteBuffer.allocate(start+stride*270);
            int center=i==4 ? 275 : 220;
            for (int y=180;y<=260;y++) for (int step:new int[]{-1,1})
                for (int dx=-2;dx<=2;dx++)
                    data.put(start+stride*y+center+step*(y-175)+dx,(byte)220);
            data.position(start);
            p.add(data,480,270,stride,1);
        }
        var result=p.result(VideoOptics.Lens.ROAD);
        assertTrue(result.detected);
        assertEquals(220./480,result.center,.02);
        assertEquals(175./270,result.horizon,.03);
        assertFalse(p.result(VideoOptics.Lens.OS_WIDE).detected);
    }

    @Test public void openpilotRecordingIntrinsics() {
        for (var mode:VideoOptics.Lens.values()) assertSame(mode,VideoOptics.Lens.selected(mode.name()));
        assertEquals(1141.5,new VideoOptics(VideoOptics.Lens.OS_MAIN).camera(1344,760).fx,1e-8);
        Optics wide=new VideoOptics(VideoOptics.Lens.OS_WIDE).camera(1344,760);
        assertEquals(425.25,wide.fx,1e-8);
        assertEquals(672,wide.cx,1e-8);
        assertEquals(380,wide.cy,1e-8);
        assertEquals(2648,new VideoOptics(VideoOptics.Lens.AR_MAIN).camera(1928,1208).fx,1e-8);
        assertEquals(567,new VideoOptics(VideoOptics.Lens.AR_WIDE).camera(1928,1208).fx,1e-8);
    }
}
