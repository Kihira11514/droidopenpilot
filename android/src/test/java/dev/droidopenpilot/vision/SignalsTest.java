package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class SignalsTest {
    private static final long T=10_000_000_000L;
    private static byte[] packet(int flags) {
        byte[] msg=new byte[14];
        msg[0]=(byte)128;
        msg[1]=(byte)(178*8+flags); msg[2]=(byte)(178*8>>8);
        for (int i=0;i<4;i++) { msg[6+2*i]=(byte)0xc0; msg[7+2*i]=18; }
        byte xor=0;
        for (byte b:msg) xor^=b;
        msg[5]=xor;
        return msg;
    }

    @Test public void rejectEchoFdAndStale() throws Exception {
        Signals s=new Signals();
        s.select(Signals.Profile.EVO);
        PandaCan p=new PandaCan((bus,id,data,start,n) -> s.accept(bus,id,data,start,n,T));
        for (int f:new int[]{1,2,4}) p.accept(packet(f),14);
        byte[] fd=packet(0); fd[0]^=1; fd[5]^=1;
        p.accept(fd,14);
        assertEquals(0,s.frames);
        p.accept(packet(0),14);
        assertEquals(1,s.frames);
        assertTrue(Double.isNaN(s.can.at(T-1,250)));
        assertEquals(10,s.can.at(T+250_000_000,250),1e-7);
        assertTrue(Double.isNaN(s.can.at(T+251_000_000,250)));
        s.select(Signals.Profile.MQB);
        assertTrue(Double.isNaN(s.can.at(T,250)));
        s.accept(1,178,packet(0),6,8,T);
        byte[] buf=packet(0); buf[7]=0;
        s.accept(0,178,buf,6,8,T);
        assertTrue(Double.isNaN(s.can.at(T,250)));
    }

    @Test public void mebAndBmwLayouts() {
        Signals s=new Signals();
        s.select(Signals.Profile.MEB);
        s.accept(0,253,new byte[]{0,0,0,0,16,14,0,0},0,8,T);
        assertEquals(10,s.can.at(T,100),1e-6);
        byte[] lwi={0,0,100,32,0,0,0,0};
        s.accept(0,134,lwi,0,8,T);
        assertEquals(-8.43,s.steering.at(T,100),1e-5);
        lwi[1]=(byte)128; lwi[3]=0;
        s.accept(0,134,lwi,0,8,T+1);
        assertTrue(Double.isNaN(s.steering.at(T+1,100)));
        s.select(Signals.Profile.BMW);
        s.accept(0,196,new byte[]{100,0,0,0,0,0,0},0,7,T);
        assertEquals(4.28317,s.steering.at(T,100),1e-4);
        s.accept(0,206,new byte[]{64,2,64,2,64,2,64,2},0,8,T);
        assertEquals(10,s.can.at(T,250),1e-5);
    }

    @Test public void bmwForkSpeedAndSignedYawAreNotCommaSignals() {
        Signals s=new Signals();
        s.select(Signals.Profile.BMW_FORK);
        s.accept(0,196,new byte[]{-100,-1,0,0,0,0,0},0,7,T);
        assertEquals(-4.395,s.steering.at(T,0),1e-6);
        byte[] data={-12,17,0,0,0,-50,15,0};
        s.accept(0,416,data,0,8,T);
        assertEquals(51.5/3.6,s.can.at(T,0),1e-7);
        assertEquals(-2.5,Math.toDegrees(s.yawRate.at(T,0)),1e-7);
        assertFalse(Signals.stable(0,9.81,s.yawRate.at(T,0)));
        assertTrue(Signals.stable(0,9.81,Double.NaN));
        assertFalse(Signals.stable(Double.NaN,9.81,0));
        assertFalse(Signals.stable(0,Double.NaN,0));
        data[1]=33;
        s.accept(0,416,data,0,8,T+1);
        assertTrue(Double.isNaN(s.can.at(T+1,250)));
        assertTrue(Double.isNaN(s.yawRate.at(T+1,100)));
        s.disconnect();
        assertTrue(Double.isNaN(s.steering.at(T+1,250)));
        assertEquals(0,s.frames);
    }

    @Test public void vwWheelAndClusterSignals() {
        Signals s=new Signals();
        s.select(Signals.Profile.MLB);
        byte[] data=java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putLong(360L<<16 | 360L<<28 | 360L<<40 | 360L<<52).array();
        s.accept(0,259,data,0,8,T);
        assertEquals(10,s.can.at(T,100),1e-7);
        s.select(Signals.Profile.PQ);
        s.accept(0,416,new byte[]{0,0,32,28,0,0,0,0},0,8,T);
        assertEquals(10,s.can.at(T,100),1e-7);
        s.accept(0,208,new byte[]{0,0,0,0,100,16},0,6,T);
        assertEquals(-15,s.steering.at(T,100),1e-7);
        s.select(Signals.Profile.MEB);
        s.accept(0,253,new byte[]{0,0,0,0,16,14,(byte)128,0},0,8,T);
        assertTrue(Double.isNaN(s.can.at(T,100)));
        s.accept(0,1603,new byte[]{32,0,0,0,0,0,0,0},0,8,T);
        assertEquals(1,s.unitFlag.at(T,100),0);
    }

    @Test public void bicycleFollowsBothDirectionsAndDropsInvalidInput() {
        for (int step:new int[]{1,-1}) {
            SteeringSimulation sim=new SteeringSimulation(2.7);
            float[] y=new float[2580];
            y[2062]=step;
            SteeringSimulation.Sample result=null;
            for (int i=0;i<20;i++) result=sim.step(y,false,50000L*i,10);
            assertEquals(Math.toDegrees(Math.atan(.027*step)),result.wheel(),1e-6);
            assertTrue(result.lateral()*step>.4);
            assertNull(sim.step(y,false,2_000_000,10));
            assertNull(sim.step(y,false,2_050_000,Double.NaN));
            y[917+5*15+11]=y[917+6*15+11]=.015f*step;
            result=sim.step(y,true,2_100_000,10);
            assertEquals(Math.toDegrees(Math.atan(.027*step)),result.target(),1e-5);
        }
    }
}
