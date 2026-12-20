package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class SteeringSimulationTest {
    @Test public void analyticCirclesAndStraightPreview() {
        float[] y=new float[2580];
        for (int sign:new int[]{-1,0,1}) {
            var sim=new SteeringSimulation(2.7);
            y[2062]=2*sign;
            SteeringSimulation.Sample sample=null;
            for (int i=0;i<100;i++) sample=sim.step(y,false,50000L*i,20);
            assertNotNull(sample);
            assertEquals(.005*sign,sample.curvature(),1e-9);
            assertEquals(.5*sign,sample.heading(),1e-9);
            assertEquals(sign==0 ? 100 : 200*Math.sin(.5),sample.forward(),1e-7);
            assertEquals(sign*200*(1-Math.cos(.5)),sample.lateral(),1e-7);
            assertEquals(sign==0 ? 30 : 200*Math.sin(.15),sample.x(1.5),1e-7);
            assertEquals(sign*200*(1-Math.cos(.15)),sample.y(1.5),1e-7);
        }
    }

    @Test public void closedLoopBicycleTracksSyntheticSAndRecoversOffset() {
        // A test-only feedback law with an independent reference, no hardware interface.
        // The reference alternates left and right at 15 m/s. Start 0.5 m off center.
        for (double base:new double[]{2.66,2.77,3.3}) {
            var sim=new SteeringSimulation(base);
            double heading=0,lateral=.5,referenceYaw=0,referenceY=0,peak=0;
            float[] y=new float[2580];
            for (int i=0;i<600;i++) {
                double k=.008*Math.sin(Math.PI*2*(i+.5)/200);
                double error=lateral-referenceY;
                if (i>=80) peak=Math.max(peak,Math.abs(error));
                y[2062]=(float)(225*(k-.01*error-.18*(heading-referenceYaw)));
                var state=sim.step(y,false,50000L*i,15);
                assertNotNull(state);
                lateral=.5+state.lateral();
                heading=state.heading();
                referenceY+=.75*Math.sin(referenceYaw+.375*k);
                referenceYaw+=.75*k;
            }
            assertTrue("tracking error "+peak,peak<.03);
            assertTrue(Math.abs(heading-referenceYaw)<.001);
        }
    }

    @Test public void repeatedOrMissingTimeAndNonFiniteOutputDoNotCoast() {
        var sim=new SteeringSimulation(2.7);
        float[] y=new float[2580];
        y[2062]=15;
        assertNull(sim.step(y,false,-1,10));
        var s=sim.step(y,false,0,10);
        assertEquals(1.25,s.wheel(),1e-7);
        assertTrue(s.target()>s.wheel());
        assertNull(sim.step(y,false,0,10));
        assertNull(sim.step(y,false,300000,10));
        assertNull(sim.step(y,false,320000,Double.NaN));
        y[2062]=Float.POSITIVE_INFINITY;
        assertNull(sim.step(y,false,370000,10));
        assertNull(sim.step(new float[2],true,420000,10));
        y[2062]=0;
        assertEquals(0,sim.step(y,false,470000,10).lateral(),1e-12);
    }
}
