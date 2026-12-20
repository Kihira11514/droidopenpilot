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

    @Test public void legacyOnlyUsesNarrowAndRejectsBadBuffers() {
        var output=direct(4*PAIR).asFloatBuffer();
        byte[] old=new byte[Projection.FRAME],current=new byte[PAIR];
        Random r=new Random(17);
        r.nextBytes(old); r.nextBytes(current);
        Pixels.legacy(old,current,output);
        for (int i=0;i<old.length;i++) {
            assertEquals(old[i]&255,output.get(i),0f);
            assertEquals(current[i]&255,output.get(i+old.length),0f);
        }
        assertThrows(IllegalArgumentException.class,()->Pixels.legacy(current,current,output));
        assertThrows(IllegalArgumentException.class,()->Pixels.legacy(old,old,output));
        assertThrows(IllegalArgumentException.class,()->Pixels.legacy(old,current,output.asReadOnlyBuffer()));
        assertThrows(IllegalArgumentException.class,()->Pixels.legacy(old,current,direct(8).asFloatBuffer()));
    }

    @Test public void originalViewConvertsPaddedYuvAndRejectsTruncation() {
        ByteBuffer y=direct(11), u=direct(8), v=direct(7);
        y.put(0,(byte)16).put(2,(byte)235).put(8,(byte)70).put(10,(byte)72);
        for (int i=0;i<7;i+=2) { u.put(i,(byte)128); v.put(i,(byte)128); }
        int[] p=new int[4];
        Pixels.recording(y,4,1,u,4,2,v,4,2,3,3,p,2,2);
        assertArrayEquals(new int[]{0xff000000,0xffffffff,0xff3f3f3f,0xff414141},p);
        assertThrows(IllegalArgumentException.class,()->Pixels.recording(y,4,1,u,4,2,v,4,2,3,3,p,3,2));
        assertThrows(IllegalArgumentException.class,()->Pixels.recording(y,4,1,u,4,2,direct(6),4,2,3,3,p,2,2));
    }

    @Test public void physicalWarpMatchesJavaIncludingDistortionAndCropChanges() {
        byte[] src=new byte[672*480+31];
        new Random(310).nextBytes(src);
        var direct=direct(src.length).put(src);
        byte[] expected=new byte[PAIR], actual=new byte[PAIR];
        for (int k=0;k<2;k++) {
            Projection nativePath=new Projection(k==1,640,480,400);
            Projection reference=new Projection(k==1,640,480,400);
            for (int delta : new int[]{0,10,-10,4}) {
                Optics c=Optics.create(640,480,20+delta,30,3900,2920,425,
                        new float[]{2385,2389,1980,1514,1.1f},new float[]{.03f,-.008f,.002f,.003f,-.0006f},
                        new float[]{0,0,0,1},new float[]{.003f,-.006f,.002f,.999975f},
                        new float[3],new float[]{.0113f,.0005f,-.0005f},1.27);
                for (var proj:List.of(nativePath,reference)) proj.remap(c,.012,-.035,.021);
                for (int plane=0;plane<3;plane++) {
                    int stride=plane==0 ? 1 : 2;
                    int row=plane==2 && delta==4 ? 648 : 672;
                    int pos=16+plane;
                    direct.position(pos);
                    nativePath.pack(plane,direct,row,stride,actual,k*Projection.FRAME);
                    reference.pack(plane,ByteBuffer.wrap(src,pos,src.length-pos),row,stride,expected,k*Projection.FRAME);
                }
                assertArrayEquals(expected,actual);
            }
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
