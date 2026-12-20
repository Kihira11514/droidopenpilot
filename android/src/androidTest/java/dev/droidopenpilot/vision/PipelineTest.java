package dev.droidopenpilot.vision;

import android.os.Bundle;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic 720p dual YUV. Timings include JNI, with stable buffers and a warm projection map. */
public class PipelineTest {
    static ByteBuffer direct(int size) {
        return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
    }
    private static final int PAIR=2*Projection.FRAME;

    @Test public void normalizedChannelsMatchTheCpuReference() {
        var output=direct(8*PAIR).asFloatBuffer();
        byte[] a=new byte[PAIR], b=new byte[PAIR];
        Random r=new Random(613);
        r.nextBytes(a);
        r.nextBytes(b);
        Pixels.normalize(a,b,output);
        for (int i=0;i<Projection.PLANE;i++) for (int c=0;c<24;c++) {
            int ix=i+(c/12*6+c%6)*Projection.PLANE;
            int val=((c%12<6 ? a : b)[ix]&255);
            assertEquals((val-127.5f)*(1.f/63.75f),output.get(i*24+c),0f);
        }
    }

    @Test public void pipeline() {
        byte[] src=new byte[1280*720+32];
        new Random(123).nextBytes(src);
        ByteBuffer plane=direct(src.length).put(src);
        plane.position(16);
        Projection[] lenses={new Projection(false,1280,720,930),new Projection(true,1280,720,480)};
        int[][] preview=new int[2][Projection.W*Projection.H];
        byte[] frame=new byte[PAIR], old=new byte[PAIR];
        FloatBuffer input=direct(8*PAIR).asFloatBuffer();
        String[] labels={"pack","normalize","preview","total"};
        long[][] samples=new long[4][400];
        for (int i=-80;i<samples[0].length;i++) {
            long start=System.nanoTime();
            for (int k=0;k<2;k++) for (int j=0;j<3;j++)
                lenses[k].pack(j,plane,1280,j==0?1:2,frame,k*Projection.FRAME);
            long packed=System.nanoTime();
            Pixels.normalize(old,frame,input);
            long end=System.nanoTime();
            for (int k=0;k<2;k++) Pixels.preview(frame,k*Projection.FRAME,preview[k]);
            long done=System.nanoTime();
            if (i<0) continue;
            samples[0][i]=packed-start;
            samples[1][i]=end-packed;
            samples[2][i]=done-end;
            samples[3][i]=done-start;
        }
        StringBuilder stats=new StringBuilder();
        for (int i=0;i<samples.length;i++) {
            long[] t=samples[i];
            Arrays.sort(t);
            stats.append(labels[i]).append(" median_us=").append(t[t.length/2]/1000)
                    .append(" p95_us=").append(t[t.length*95/100]/1000).append("\n");
        }
        stats.append("pixels=").append(Arrays.deepHashCode(preview)).append(" packed=").append(Arrays.hashCode(frame)).append("\n");
        Bundle data=new Bundle();
        data.putString("stream",stats.toString());
        InstrumentationRegistry.getInstrumentation().sendStatus(0,data);
        byte[] heap=new byte[PAIR];
        ByteBuffer heapPlane=ByteBuffer.wrap(src);
        for (int k=0;k<2;k++) for (int j=0;j<3;j++)
        {
            heapPlane.position(16);
            lenses[k].pack(j,heapPlane,1280,j==0?1:2,heap,k*Projection.FRAME);
        }
        assertArrayEquals(heap,frame);
    }
}
