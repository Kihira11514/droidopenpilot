package dev.droidopenpilot.vision;

import android.content.pm.PackageManager;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

/** No vehicle required. Exercises the Android runtime, never opens a USB device. */
public class PandaBenchTest {
    // USB receive format v4. ESP_21 at 36 km/h, LWI_01 at -8.43 degrees (MEB).
    private static final byte[] PAIR = {
        -128,-24,7,0,0,113, 0,0,0,0,16,14,0,0,
        -128,48,4,0,0,-16, 0,0,100,32,0,0,0,0
    };

    @Test public void usbHostAvailable() {
        var ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST));
        assertNotNull(ctx.getSystemService(UsbManager.class).getDeviceList());
    }

    @Test public void splitPacketsAndSignalExpiry() throws Exception {
        Signals signals = new Signals();
        signals.select(Signals.Profile.MEB24);
        long time = 1_000_000_000L;
        PandaCan can = new PandaCan((bus, id, bytes, pos, n) -> signals.accept(bus, id, bytes, pos, n, time));
        PandaCheck check = new PandaCheck(Signals.Profile.MEB24);
        for (int i=0; i<1000; i++) {
            int split = i % PAIR.length;
            byte[] tail = Arrays.copyOfRange(PAIR, split, PAIR.length);
            can.accept(PAIR, split);
            can.accept(tail, tail.length);
            check.transfer(PAIR, split);
            check.transfer(tail, tail.length);
        }
        assertEquals(2000, can.received);
        assertEquals(2000, signals.frames);
        assertEquals(36, signals.can.at(time, 250) * 3.6, 1e-6);
        assertEquals(-8.43, signals.steering.at(time, 250), 1e-6);
        assertTrue(Double.isNaN(signals.can.at(time + 251_000_000L, 250)));
        signals.disconnect();
        assertTrue(Double.isNaN(signals.steering.at(time, 250)));
        String summary = check.report(PandaCheck.DURATION_MS);
        assertTrue(summary, summary.contains("車速候補 1000 件　操舵角候補 1000 件"));
        Bundle result = new Bundle();
        result.putString("stream", "\n合成パケットのみ  36 km/h, -8.43°  •  2,000 件\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(0, result);
    }

    @Test public void invalidDataCannotBecomeSpeed() throws Exception {
        PandaCheck check = new PandaCheck(Signals.Profile.MEB);
        for (int flag : new int[]{1,2,4}) {
            byte[] packet = PAIR.clone();
            packet[1] ^= flag;
            packet[5] ^= flag;
            check.transfer(packet, 14);
        }
        String text = check.report(PandaCheck.DURATION_MS);
        assertTrue(text, text.contains("標準 Classic CAN 0 件"));
        assertTrue(text, text.contains("車速候補 0 件"));
        byte[] bad = PAIR.clone();
        bad[10] ^= 1;
        try {
            check.transfer(bad, bad.length);
            fail("damaged frame accepted");
        } catch (IOException e) {
            assertTrue(e.getMessage().contains("チェックサム"));
        }
    }
}
