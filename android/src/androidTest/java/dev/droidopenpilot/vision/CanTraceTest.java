package dev.droidopenpilot.vision;

import android.os.Bundle;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;

/** Optional offline comparison. Each candump line must have one independent DBC reference. */
public class CanTraceTest {
    @Test public void compareRecordedSignals() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        String trace = args.getString("canTrace");
        assumeNotNull(trace);
        assertTrue(trace.matches("[a-zA-Z0-9_-]{1,48}"));
        Signals.Profile profile = Signals.Profile.parse(args.getString("canProfile"));
        assertNotEquals(Signals.Profile.NONE, profile);
        var runner = InstrumentationRegistry.getInstrumentation();
        File cache = runner.getTargetContext().getCacheDir();
        var log = new File(cache, trace + ".log").toPath();
        var reference = new File(cache, trace + ".values").toPath();
        CanRecording.Summary total;
        try (var input = Files.newInputStream(log)) {
            total = CanRecording.read(input, profile);
        }
        int speed = 0, angle = 0;
        try (var rows = Files.newBufferedReader(log); var targets = Files.newBufferedReader(reference)) {
            String line;
            while ((line = rows.readLine()) != null) {
                String target = targets.readLine();
                assertNotNull(target);
                boolean velocity = target.startsWith("v ");
                assertTrue(velocity || target.startsWith("a "));
                double expected = Double.parseDouble(target.substring(2));
                assertTrue(Double.isFinite(expected));
                var sample = CanRecording.read(new ByteArrayInputStream(line.getBytes(StandardCharsets.US_ASCII)), profile);
                assertEquals(velocity ? 1 : 0, sample.speeds());
                assertEquals(velocity ? 0 : 1, sample.angles());
                assertEquals("line " + (speed + angle + 1), expected,
                        velocity ? sample.minKph() : sample.minAngle(), 1e-6);
                if (velocity) speed++; else angle++;
            }
            assertNull(targets.readLine());
        }
        assertEquals(0, total.skipped());
        assertEquals(speed + angle, total.frames());
        assertEquals(speed, total.speeds());
        assertEquals(angle, total.angles());
        Bundle report = new Bundle();
        report.putString("stream", "\n" + trace + "  " + profile + "\n" + total.describe() + "\n");
        runner.sendStatus(0, report);
    }
}
