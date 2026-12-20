package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class PandaUsbTest {
    @Test public void reportsLegacyHealthWithoutAssumingOffsets() {
        String info = PandaUsb.describe(3, "DEV", new byte[]{11,4,4}, 57);
        assertTrue(info.contains("Black Panda"));
        assertTrue(info.contains("Health 11"));
        assertTrue(info.contains("57 B（未解析）"));
    }
}
