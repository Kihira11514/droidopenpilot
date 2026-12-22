package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;

public class PandaUsbTest {
    @Test public void onlyVerifiedFdPacketFormatsAreAcceptedForRedDiagnostic() {
        byte[] current={1,4,0,0,(byte)0xb9,0x60,(byte)0xe4,(byte)0x83};
        assertTrue(PandaUsb.describe(7,"test",current,20).contains("83E460B9"));
        assertTrue(PandaUsb.supported(7,current,Signals.Profile.GOLF85));
        assertFalse(PandaUsb.supported(3,current,Signals.Profile.GOLF85));
        assertFalse(PandaUsb.supported(7,current,Signals.Profile.EVO));
        current[7]^=1;
        assertFalse(PandaUsb.supported(7,current,Signals.Profile.GOLF85));
        assertTrue(PandaUsb.supported(7,new byte[]{0,0,0,0,0x76,(byte)0xf2,(byte)0xab,0x75},Signals.Profile.GOLF85));
    }

    @Test public void reportsLegacyHealthWithoutAssumingOffsets() {
        String info = PandaUsb.describe(3, "DEV", new byte[]{11,4,4}, 57);
        assertTrue(info.contains("Black Panda"));
        assertTrue(info.contains("Health 11"));
        assertTrue(info.contains("57 B（未解析）"));
    }
}
