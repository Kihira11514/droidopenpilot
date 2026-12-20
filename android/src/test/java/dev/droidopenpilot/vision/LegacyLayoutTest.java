package dev.droidopenpilot.vision;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class LegacyLayoutTest {
    @Test public void checkpointsMapPlansLanesAndLeadsWithoutLastFrameResidue() {
        for (Network net:new Network[]{Network.ICHIRO,Network.ARNE,Network.SATO}) {
            LegacyLayout layout=new LegacyLayout(net);
            int cols=net==Network.ARNE ? 30 : 15, group=cols*66+1;
            int lanes=group*5, edges=lanes+528+(cols==30 ? 4 : 8);
            int size=cols==30 ? 4 : 24, lead=edges+264, stride=size*2+3;
            float[] raw=new float[layout.length], out=new float[2580];
            Arrays.fill(out,Float.NaN);
            raw[group*4-1]=1;
            raw[group*3+cols*9]=10;
            raw[lanes+66]=-1.5f;
            raw[lanes+528+(cols==30 ? 1 : 3)]=.91f;
            raw[edges]=2;
            raw[lead+stride]=21;
            raw[lead+stride+size*2]=4;
            raw[raw.length-524]=15;
            layout.display(raw,out);
            for (float v:out) assertTrue(Float.isFinite(v));
            assertEquals(10,out[1052],0);
            assertEquals(-1.5,out[66],0);
            assertEquals(.91,out[531],1e-6);
            assertEquals(2,out[536],0);
            assertEquals(21,out[1907],0);
            assertEquals(15,out[887],0);
            assertEquals(0,out[2062],0);
            Arrays.fill(raw,0);
            layout.display(raw,out);
            assertEquals(0,out[1907],0);
            raw[0]=Float.NaN;
            assertThrows(IllegalStateException.class,()->layout.display(raw,out));
            assertThrows(IllegalArgumentException.class,()->layout.display(new float[0],out));
        }
        assertThrows(IllegalArgumentException.class,()->new LegacyLayout(Network.STAR));
    }
}
