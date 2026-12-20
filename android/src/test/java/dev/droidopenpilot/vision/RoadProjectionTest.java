package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class RoadProjectionTest {
    @Test public void fullViewAndModelViewsUseIdenticalCoordinates() {
        var captured=RoadProjection.video(3840,2160,new VideoOptics(VideoOptics.Lens.WIDE),new Alignment().get());
        assertEquals(960,captured.width);
        assertEquals(540,captured.height);
        assertEquals(288,captured.bottom,0);
        float[] p=new float[2];
        assertTrue(captured.project(10,1,1.22,p));
        assertEquals(256+25.6,p[0],.001);
        assertEquals(288*.6+25.6*1.22,p[1],.001);
        assertTrue(RoadProjection.NARROW.project(10,1,1.22,p));
        assertEquals(347,p[0],.001);
        assertEquals(47.6+91*1.22,p[1],.001);
        assertFalse(captured.project(-1,0,0,p));
        assertThrows(IllegalArgumentException.class,()->RoadProjection.video(100,200,
                new VideoOptics(VideoOptics.Lens.WIDE),new Alignment().get()));
    }

    @Test public void inverseClipTracksEachFramesCalibration() {
        var angles=new Alignment("5,0.012,0.035,-0.024,0,0,0,1.28",null).get();
        var view=RoadProjection.video(960,540,new VideoOptics(VideoOptics.Lens.ROAD),angles);
        var out=new float[2];
        for (int i=0;i<4;i++) {
            assertTrue(view.corner(i,RoadProjection.WIDE,out));
            assertTrue(view.project(1,(out[0]-256)/455.,(out[1]-151.8)/455.,out));
            assertEquals(i==0 || i==3 ? 0 : 512,out[0],.0001);
            assertEquals(i<2 ? 0 : 288,out[1],.0001);
        }
    }
}
