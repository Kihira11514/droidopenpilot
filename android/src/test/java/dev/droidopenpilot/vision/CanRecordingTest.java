package dev.droidopenpilot.vision;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class CanRecordingTest {
    private static final String FD="00".repeat(8)+"C012".repeat(4)+"00".repeat(48);
    private static final String ESP="0FD#00000000100E0000";
    private static CanRecording.Summary read(String rows,Signals.Profile p) throws IOException {
        return CanRecording.read(new ByteArrayInputStream(rows.getBytes(StandardCharsets.US_ASCII)),p);
    }

    @Test public void mebFdIsOfflineOnly() throws Exception {
        String input="(1.000000) can0 "+ESP+"\r\n"+
                "(1.000000) can0 100#FF\n(1.015000) can0 086#0000642000000000\n"+
                "(1.020000) can0 0FC##5"+FD;
        var r=read(input,Signals.Profile.MEB24);
        assertEquals(4,r.frames());
        assertEquals(2,r.speeds());
        assertEquals(1,r.wheels());
        assertEquals(1,r.angles());
        assertEquals(36,r.minKph(),1e-8);
        assertEquals(36,r.maxKph(),1e-8);
        assertEquals(-8.43,r.minAngle(),1e-8);
        assertEquals(0,read(input,Signals.Profile.MEB).wheels());
        Signals live=new Signals();
        live.select(Signals.Profile.MEB24);
        live.accept(0,252,new byte[64],0,64,1);
        assertTrue(Double.isNaN(live.can.at(1,0)));
    }

    @Test public void malformedOrUnusableFramesCannotInventMeasurements() throws Exception {
        String t="(1700000000.000001) can0 ";
        String log=t+"0FC##1"+FD+"\n"+t+"0FC##1"+FD.replaceFirst("C012","0000")+"\n"+
                t+"0FC##2"+FD+"\n"+t+"0FC##1"+FD.substring(2)+"\n"+t+"0FC#"+FD+"\n"+
                t+"000000FD#00\n"+t+"F01#00\n"+t+"0FD#zz\n"+t+"0FD#R\n"+t+"0FD#1\n"+
                "(1700000000.000002) can1 "+ESP+"\n(1.000000) can0 "+ESP+"\n";
        var r=read(log,Signals.Profile.MEB24);
        assertEquals(2,r.frames());
        assertEquals(10,r.skipped());
        assertEquals(1,r.wheels());
        assertEquals(1,r.speeds());
        for (String bad:new String[]{"", "\0", "x".repeat(257), t+"0FC##1A", "(1.000000) can0 0FD#R"}) {
            assertThrows(IOException.class,()->read(bad,Signals.Profile.MEB24));
        }
        assertThrows(IOException.class,()->read(log,Signals.Profile.NONE));
    }

    @Test public void bmwForkSignsAndFlags() throws Exception {
        String sample="(0.000000) can0 0C4#9CFF0000000000\n(0.001000) can0 1A0#F411000000CE0F00\n";
        var bmw=read(sample,Signals.Profile.BMW_FORK);
        assertEquals(-4.395,bmw.maxAngle(),1e-8);
        assertEquals(51.5,bmw.maxKph(),1e-8);
        assertEquals(0,read(sample,Signals.Profile.BMW).speeds());
    }
}
