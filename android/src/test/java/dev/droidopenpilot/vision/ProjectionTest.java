package dev.droidopenpilot.vision;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProjectionTest {
    @Test public void separateLensesAndChromaWithPadding() {
        byte[] dest = new byte[2 * Projection.FRAME];
        Arrays.fill(dest, (byte) 42);
        Projection lens = new Projection(true, 640, 480, 455);
        int row = 672;
        ByteBuffer y = ByteBuffer.allocate(row * 480);
        int center = 240 * row + 320;
        y.put(center, (byte) 1);
        y.put(center + row, (byte) 2);
        y.put(center + 1, (byte) 3);
        y.put(center + row + 1, (byte) 4);
        ByteBuffer uv = ByteBuffer.allocate(row * 240);
        uv.put(120 * row + 320, (byte) 5);
        uv.put(120 * row + 321, (byte) 6);
        lens.pack(0, y, row, 1, dest, Projection.FRAME);
        lens.pack(1, uv.duplicate(), row, 2, dest, Projection.FRAME);
        uv.position(1);
        lens.pack(2, uv.slice(), row, 2, dest, Projection.FRAME);
        int sample = 76 * 256 + 128;
        for (int i = 0; i < 6; i++) {
            assertEquals(42, dest[sample + i * Projection.PLANE]);
            assertEquals(i + 1, dest[Projection.FRAME + sample + i * Projection.PLANE]);
        }
    }

    @Test public void narrowPrincipalPointAndClamping() {
        byte[] dest = new byte[Projection.FRAME];
        Projection lens = new Projection(false, 640, 480, 910);
        ByteBuffer y = ByteBuffer.allocate(640 * 480);
        y.put(240 * 640 + 320, (byte) 55);
        lens.pack(0, y, 640, 1, dest, 0);
        assertEquals(55, dest[24 * 256 + 128]);
        Projection clipped = new Projection(false, 640, 480, 2000);
        y.clear();
        y.put(479 * 640 + 639, (byte) 71);
        clipped.pack(0, y, 640, 1, dest, 0);
        assertEquals(71, dest[4 * Projection.PLANE - 1]);
    }

    @Test public void previewPreservesLumaOrderAndRange() {
        byte[] data = new byte[Projection.FRAME];
        Arrays.fill(data, (byte) 128);
        data[0] = 16;
        data[Projection.PLANE] = (byte) 235;
        data[2 * Projection.PLANE] = 16;
        int[] pixels = new int[Projection.W * Projection.H];
        Projection.preview(data, 0, pixels);
        assertEquals(0xff000000, pixels[0]);
        assertEquals(0xff000000, pixels[1]);
        assertEquals(0xffffffff, pixels[Projection.W]);
    }
}
