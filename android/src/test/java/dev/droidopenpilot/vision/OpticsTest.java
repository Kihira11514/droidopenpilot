package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class OpticsTest {
    @Test public void centerCropAndDistortion() {
        Optics c=Optics.create(640,360,20,40,1280,960,100,
                new float[]{1200,1204,670,510,6},new float[]{.1f,0,0,0,0},null,null,null,null,1.2);
        assertTrue(c.factory);
        assertEquals(600,c.fx,0);
        assertEquals(602,c.fy,0);
        assertEquals(325,c.cx,0);
        assertEquals(175,c.cy,0);
        double[] uv=new double[2];
        c.project(.5,0,1,0,uv);
        assertArrayEquals(new double[]{632.5,175},uv,1e-5);
        Optics noK=Optics.create(640,480,0,0,1280,960,400,
                new float[]{1,1,0,Float.NaN,0},new float[5],null,null,null,null,1);
        assertFalse(noK.factory);
        assertNull(noK.d);
        assertEquals(400,noK.fx,0);
    }
    @Test public void finiteDepthTranslationAndRotation() {
        float[] identity={0,0,0,1};
        Optics c=Optics.create(640,480,0,0,1280,960,500,
                null,null,identity,identity,new float[3],new float[]{.012f,0,0},1.2);
        double[] uv=new double[2];
        c.project(0,0,1,0,uv);
        assertEquals(320,uv[0],0);
        c.project(0,.2,1,.2,uv);
        assertEquals(319,uv[0],1e-6);
        assertArrayEquals(new double[]{0,-1,0,1,0,0,0,0,1},
                Optics.matrix(new float[]{0,0,.70710677f,.70710677f}),1e-6);
        assertNull(Optics.matrix(new float[4]));
    }
    @Test public void beamUsesSpecifiedSpacingOnlyForKnownMetadata() {
        float[] q={0,1,0,0};
        Optics c=Optics.create(1280,720,0,0,4080,3072,529,null,null,q,q,
                new float[]{-.0095f,-.0001f,0},new float[3],1.2);
        Optics pair=c.beamBaseline();
        assertEquals(.050, Math.hypot(pair.offset[0],pair.offset[1]),1e-8);
        assertTrue(pair.offset[0]>0 && pair.offset[1]<0);
        assertSame(pair,pair.beamBaseline());
        assertSame(c.rotation,pair.rotation);
        Optics fallback=new Optics(400,320,240);
        assertSame(fallback,fallback.beamBaseline());
    }

    @Test public void usePerFrameIntrinsicsWithoutRebuildingForSubpixelNoise() {
        float[] base={3200,3200,2016,1512,0};
        float[] atFocus={3210,3209,2016,1512,0};
        assertSame(atFocus,Optics.selectIntrinsics(base,base,atFocus,4032,3024));
        assertSame(atFocus,Optics.selectIntrinsics(base,atFocus,new float[]{3210.3f,3209,2016.2f,1512,0},4032,3024));
        assertSame(base,Optics.selectIntrinsics(base,atFocus,new float[]{100,0,2016,1512,0},4032,3024));
        assertSame(base,Optics.selectIntrinsics(base,atFocus,null,4032,3024));
    }

    @Test public void timingUsesTheSameRowOnBothSensorsOrFallsBackToFirstRow() {
        long a=ExposureClock.middleDelay(12_000_000L,0,3000,3000);
        long b=ExposureClock.middleDelay(8_000_000L,300,900,3000);
        assertEquals(6_000_000L,a);
        assertEquals(2_000_000L,b);
        assertEquals(0,ExposureClock.skew(10_000_000,14_000_000,a,b));
        assertEquals(-4_000_000,ExposureClock.skew(10_000_000,14_000_000,-1,b));
        assertEquals(-1,ExposureClock.middleDelay(null,0,3000,3000));
        assertEquals(-1,ExposureClock.middleDelay(50L,400,2700,3000));
    }

    @Test public void crossRequestPairsWaitForTheLaggingSensor() {
        assertTrue(ExposureClock.awaitMetadata(500,0,2,1));
        assertTrue(ExposureClock.awaitMetadata(0,500,1,2));
        assertFalse(ExposureClock.awaitMetadata(500,519,2,1));
        assertFalse(ExposureClock.awaitMetadata(0,0,2,2));
        assertFalse(ExposureClock.awaitMetadata(0,500,2,1));
    }

    @Test public void physicalTimestampsAreNotAssumedIdentical() {
        ExposureClock clock=new ExposureClock();
        clock.put(100,101,120);
        clock.put(110,111,130);
        assertEquals(-19,clock.get(100,0)-clock.get(100,1));
        for (int i=0;i<16;i++) clock.put(120+i,130+i,150+i);
        assertEquals(0,clock.get(100,1));
    }
}
