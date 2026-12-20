package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class AlignmentTest {
    private static float[] pose(float side,float down) {
        float[] y=new float[2580];
        y[887]=20; y[888]=side; y[889]=down;
        y[894]=-4; y[899]=.001f; y[907]=1.31f; y[913]=-4;
        return y;
    }
    private static void feed(Alignment a,float[] y,int n) {
        for (int i=0;i<n;i++) a.observe(y,20);
    }

    @Test public void speedTurnAndFiniteGates() {
        Alignment a=new Alignment();
        float[] y=pose(.1f,0);
        for (int i=0;i<200;i++) {
            a.observe(y,Double.NaN);
            a.observe(y,15*.44704);
            a.observe(y,new byte[0]);
        }
        y[892]=.035f;
        feed(a,y,200);
        y[892]=0; y[887]=6.7f;
        feed(a,y,200);
        y[887]=20; y[894]=Float.NaN;
        feed(a,y,200);
        assertEquals(0,a.get().percent);
        assertFalse(a.get().valid);
    }
    @Test public void seedThenFiveBlocksAndPersistence() {
        String[] saved={null};
        Alignment a=new Alignment(null,s -> saved[0]=s);
        feed(a,pose(.4f,1),100);
        assertEquals(0,a.get().blocks);
        assertNull(saved[0]);
        assertEquals(1.22,a.get().height,0);
        assertEquals(Math.atan2(.4,20),a.get().yaw,1e-7);
        assertEquals(-Math.atan2(1,20),a.get().pitch,1e-7);
        float[] y=pose(0,0);
        feed(a,y,499);
        assertEquals(99,a.get().percent);
        assertFalse(a.get().valid);
        feed(a,y,1);
        assertTrue(a.get().valid);
        assertEquals(100,a.get().percent);
        Alignment b=new Alignment(saved[0],null);
        assertTrue(b.get().valid);
        assertEquals(1.31,b.get().height,1e-6);
        assertEquals(.001,b.get().wideRoll,1e-6);
        assertEquals(a.get().yaw,b.get().yaw,1e-10);
        y[913]=-3.5f;
        feed(b,y,100);
        y[913]=-4; y[894]=-2;
        feed(b,y,100);
        assertEquals(5,b.get().blocks);
        feed(b,pose(0,0),5200);
        assertTrue(b.get().valid);
        assertEquals(50,b.get().blocks);
        assertEquals(0,new Alignment("5,0,0,NaN,0,0,0,1",null).get().percent);
    }
    @Test public void invalidMountAndRemount() {
        Alignment invalid=new Alignment();
        feed(invalid,pose(3,0),600);
        assertEquals(Alignment.Status.INVALID,invalid.get().status);
        String[] saved={null};
        Alignment a=new Alignment(null,s -> saved[0]=s);
        feed(a,pose(0,0),600);
        feed(a,pose(.8f,0),100);
        assertEquals(Alignment.Status.RECALIBRATING,a.get().status);
        assertNull(saved[0]);
        assertEquals(0,a.get().blocks);
        assertEquals(Math.atan2(.8,20)/6,a.get().yaw,1e-7);
        assertEquals(Math.atan2(.8,20),a.get().yawSpread,1e-7);
        for (int i=0;i<10;i++) a.observe(pose(0,0),0);
        assertTrue(a.get().yawSpread>Math.toRadians(2));
        assertEquals(Math.atan2(.8,20),a.get().yaw,1e-7);
        feed(a,pose(0,0),1);
        assertEquals(0,a.get().yawSpread,0);
        feed(a,pose(0,0),499);
        assertTrue(a.get().valid);
    }
}
