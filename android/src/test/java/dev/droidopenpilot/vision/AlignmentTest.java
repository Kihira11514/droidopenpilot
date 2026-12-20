package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class AlignmentTest {
    private static float[] pose(float forward, float side, float vertical, float turn) {
        float[] o = new float[2580];
        o[887] = forward;
        o[888] = side;
        o[889] = vertical;
        o[892] = turn;
        return o;
    }

    @Test public void rejectsStoppedTurningStaticAndUnstableSamples() {
        Alignment a = new Alignment();
        byte[] still = new byte[Projection.FRAME * 2];
        for (int i = 0; i < 100; i++) {
            a.observe(pose(0, 0, 0, 0), null);
            a.observe(pose(10, 1, 0, .08f), null);
            a.observe(pose(10, .1f, .5f, 0), still);
            a.observe(pose(10, i % 2 == 0 ? .6f : -.6f, 0, 0), null);
        }
        assertFalse(a.get().valid);
        assertEquals(0, a.get().yaw, 0);
    }

    @Test public void oneOutlierDoesNotAffectMedianOrExceedLimits() {
        Alignment a = new Alignment();
        for (int i = 0; i < 49; i++) a.observe(pose(10, .2f, -.7f, 0), null);
        assertFalse(a.get().valid);
        a.observe(pose(10, -2, 3, 0), null);
        assertTrue(a.get().valid);
        assertEquals(.0200, a.get().yaw, .0001);
        assertEquals(-.0699, a.get().pitch, .0001);
        for (int i = 0; i < 50; i++) a.observe(pose(10, 3, 3, 0), null);
        assertEquals(.0200, a.get().yaw, .0001);
    }
}
