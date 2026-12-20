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

    @Test public void mebGenerationsAndShortFdAreRestrictedToOfflineRecords() throws Exception {
        String prefix="(1.000000) can0 ";
        String fd48=prefix+"0FC##4"+FD.substring(0,96);
        String fd64=prefix+"0FC##4"+FD;
        var first=read(fd48,Signals.Profile.MEB);
        assertEquals(1,first.wheels());
        assertEquals(36,first.maxKph(),1e-8);
        assertEquals(0,read(fd64,Signals.Profile.MEB).speeds());
        assertEquals(0,read(fd48,Signals.Profile.MEB24).speeds());
        assertEquals(0,read(fd48,Signals.Profile.MQB).speeds());
        String shortFd=prefix+"0FD##400000000100E0000\n"+prefix+"086##40000642000000000";
        for (Signals.Profile p:new Signals.Profile[]{Signals.Profile.MEB,Signals.Profile.MEB24}) {
            var pair=read(shortFd,p);
            assertEquals(36,pair.minKph(),1e-8);
            assertEquals(-8.43,pair.maxAngle(),1e-8);
            assertEquals(0,pair.wheels());
        }
        assertEquals(0,read(shortFd,Signals.Profile.MQB).angles());
        assertEquals(0,read(fd48.replaceFirst("C012","0000"),Signals.Profile.MEB).wheels());
    }

    @Test public void evoAndMebSeparateSteeringScalesAndFrameSizes() throws Exception {
        String prefix="(1.000000) can0 ";
        String wheels=prefix+"0FC##4"+FD.substring(0,96);
        String angle=prefix+"086##40000642000000000";
        var evo=read(wheels+"\n"+angle,Signals.Profile.EVO);
        assertEquals(1,evo.wheels());
        assertEquals(36,evo.maxKph(),1e-8);
        assertEquals(-10,evo.minAngle(),1e-8);
        assertEquals(-8.43,read(angle,Signals.Profile.MEB).minAngle(),1e-8);
        assertEquals(0,read(prefix+"0FC##4"+FD,Signals.Profile.EVO).wheels());
        assertEquals(0,read(prefix+"0FD##400000000100E0000",Signals.Profile.EVO).speeds());
        String esp19=prefix+"0B2##4C012C012C012C012";
        assertEquals(36,read(esp19,Signals.Profile.EVO).maxKph(),1e-8);
        assertEquals(0,read(esp19,Signals.Profile.MEB).speeds());
    }

    @Test public void bmwForkSignsAndFlags() throws Exception {
        String sample="(0.000000) can0 0C4#9CFF0000000000\n(0.001000) can0 1A0#F411000000CE0F00\n";
        var bmw=read(sample,Signals.Profile.BMW_FORK);
        assertEquals(-4.395,bmw.maxAngle(),1e-8);
        assertEquals(51.5,bmw.maxKph(),1e-8);
        assertEquals(0,read(sample,Signals.Profile.BMW).speeds());
    }
}
