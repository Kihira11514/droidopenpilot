package dev.droidopenpilot.vision;

import android.os.Bundle;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;

/** ADB-fed stand-in for completed bulk reads. No USB device or live vehicle state. */
public class PandaStreamTest {
    @Test public void receiveSimulatedV4() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        String name = args.getString("rxFixture");
        assumeNotNull(name);
        assertTrue(name.matches("rx-[0-9a-f]{16}"));
        int length = Integer.parseInt(args.getString("rxBytes"));
        assertTrue(length > 0 && length <= 8 * 1024 * 1024);
        Signals.Profile profile = Signals.Profile.parse(args.getString("canProfile"));
        assertNotEquals(Signals.Profile.NONE, profile);
        var runner = InstrumentationRegistry.getInstrumentation();
        File dir = runner.getTargetContext().getCacheDir();
        var refs = new File(dir, name + ".values").toPath();
        assertTrue(Files.size(refs) <= 16 * 1024 * 1024);
        List<String> expected = Files.readAllLines(refs);
        Signals signals = new Signals();
        signals.select(profile);
        PandaCan decoder = new PandaCan((bus, id, data, start, n) -> {
            assertEquals(0, bus);
            String row = expected.get(signals.frames);
            boolean speed = row.startsWith("v ");
            assertTrue(speed || row.startsWith("a "));
            // Give every sample a unique stamp, including same-time pairs.
            long stamp = signals.frames + 1L;
            signals.accept(bus, id, data, start, n, stamp);
            double actual = speed ? signals.can.at(stamp, 0) * 3.6 : signals.steering.at(stamp, 0);
            assertEquals("sample " + stamp, Double.parseDouble(row.substring(2)), actual, 1e-6);
        });
        // Odd read size forces packet boundaries to differ from host writes.
        byte[] buffer = new byte[23];
        int bytes = 0, chunks = 0;
        long first = 0, last = SystemClock.elapsedRealtime();
        try (var input = new RandomAccessFile(new File(dir, name + ".rx"), "r")) {
            assertEquals(0, input.length());
            assertTrue(new File(dir, name + ".ready").createNewFile());
            while (bytes < length) {
                int n = input.read(buffer);
                long now = SystemClock.elapsedRealtime();
                if (n <= 0) {
                    assertTrue("ADB input stalled", now - last < 15_000);
                    SystemClock.sleep(2);
                    continue;
                }
                if (bytes == 0) first = now;
                last = now;
                bytes += n;
                chunks++;
                decoder.accept(buffer, n);
            }
        }
        assertEquals(length, bytes);
        assertEquals(expected.size(), decoder.received);
        assertEquals(expected.size(), signals.frames);
        assertEquals(0, decoder.returned + decoder.rejected);
        signals.disconnect();
        assertTrue(Double.isNaN(signals.can.at(expected.size(), 250)));
        Bundle report = new Bundle();
        report.putString("stream", String.format(Locale.US,
                "\nSimulated Panda v4 / %s • %d records, %d chunks, %d bytes, %.3f s\n",
                profile, decoder.received, chunks, bytes, (last - first) / 1000.));
        runner.sendStatus(0, report);
    }
}
