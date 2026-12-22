package dev.droidopenpilot.vision;

import org.junit.Test;
import static org.junit.Assert.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

public class ObdTest {
    @Test public void acceptsOnlyPrivateLocalAddressesAndValidPorts() throws Exception {
        InetAddress target=ElmSession.endpoint("192.168.0.10","35000").getAddress();
        assertTrue(ElmSession.onLink(InetAddress.getByName("192.168.0.5"),24,target));
        assertFalse(ElmSession.onLink(InetAddress.getByName("192.168.1.5"),24,target));
        assertFalse(ElmSession.onLink(target,24,target));
        assertFalse(ElmSession.onLink(target,24,InetAddress.getByName("192.168.0.255")));
        assertFalse(ElmSession.onLink(target,0,InetAddress.getByName("192.168.0.1")));
        for(String host:new String[]{"example.org","127.0.0.1","192.168.0.1\n04","0.0.0.0","8.8.8.8","192.168.0.999","10.1","::1"})
            assertThrows(IOException.class,()->ElmSession.endpoint(host,"35000"));
        for(String p:new String[]{"-1","0","65536","35000\r04"})
            assertThrows(IOException.class,()->ElmSession.endpoint("192.168.1.1",p));
    }

    @Test public void asciiEchoAutoscanHeadersAndEcuSelection() throws Exception {
        assertEquals("車速　88 km/h",ObdDecoder.value(13,ObdDecoder.decode("010D\rSEARCHING...41 0d 58\r","010D",null).data));
        String many="7E9 03 41 0D 03\r7E8 03 41 0D 0A AA AA AA AA";
        assertEquals(10,ObdDecoder.decode(many,"010D",null).data[0]);
        assertEquals(3,ObdDecoder.decode(many,"010D","7E9").data[0]);
        assertEquals(80,ObdDecoder.decode("18 DA F1 10 03 41 0D 50","010D",null).data[0]);
        for (String s:new String[]{"NO DATA","7F 01 11","7E9 03 41 0D 22","7E8 04 41 0D 33","7E8 03 41 0C 33","7E8 03 41 0D 3G"})
            assertThrows(IOException.class,()->ObdDecoder.decode(s,"010D","7E8"));
        assertThrows(IOException.class,()->ObdDecoder.decode("410D01\r410D02","010D",null));
        assertThrows(IOException.class,()->ObdDecoder.value(12,new byte[1]));
    }

    @Test public void troubleCodeFramesAndMalformedData() throws Exception {
        for(String s:new String[]{"43 04 01 33 52 34 A1 0B C2 22",
                "00A\r0: 43 04 01 33 52 34\r1: A1 0B C2 22",
                "7E8 10 0A 43 04 01 33 52 34\r7E8 21 A1 0B C2 22 00 00 00"}) {
            String codes=ObdDecoder.troubleCodes(ObdDecoder.decode(s,"03",null).data);
            assertTrue(codes,codes.endsWith("P0133  C1234  B210B  U0222"));
        }
        assertThrows(IOException.class,()->ObdDecoder.decode("00A\r0:430401335234\r2:A10BC222","03",null));
        assertThrows(IOException.class,()->ObdDecoder.decode("7E8 10 0A 43 04 01 33 52 34","03",null));
        assertThrows(IOException.class,()->ObdDecoder.troubleCodes(new byte[]{3,1,2}));
        assertThrows(IOException.class,()->ObdDecoder.troubleCodes(new byte[]{1,0,0}));
        assertTrue(ObdDecoder.troubleCodes(new byte[]{0}).contains("0 件"));
        assertThrows(IOException.class,()->ObdDecoder.decode("NO DATA","03",null));
    }

    @Test public void anonymousEcusCombineOnlyCapabilitiesOrIdenticalReplies() throws Exception {
        var a=ObdDecoder.available("0100\rSEARCHING...\r41 00 00 10 00 00\r41 00 00 08 00 00\r");
        assertTrue(ObdDecoder.supports(a.data,12));
        assertTrue(ObdDecoder.supports(a.data,13));
        assertFalse(ObdDecoder.supports(a.data,17));
        assertEquals(80,ObdDecoder.decode("410D50\r410D50","010D","").data[0]);
        assertThrows(IOException.class,()->ObdDecoder.decode("410D50\r410D51","010D",""));
        assertThrows(IOException.class,()->ObdDecoder.available("410000\r410030000000"));
    }

    private static final class Peer extends Socket {
        final ByteArrayInputStream in;
        final ByteArrayOutputStream out=new ByteArrayOutputStream();
        Peer(String reply){ in=new ByteArrayInputStream(reply.getBytes(StandardCharsets.US_ASCII)); }
        @Override public InputStream getInputStream(){ return in; }
        @Override public OutputStream getOutputStream(){ return out; }
        @Override public void setSoTimeout(int timeout) {}
        String requests(){ return out.toString(StandardCharsets.US_ASCII); }
    }

    @Test public void fixedQueriesHonorSupportBitmap() throws Exception {
        String id="ATI\rELM327 v1.5\r>ATRV\r12.3V\r>";
        Peer device=new Peer(id);
        String report=ElmSession.scan(device,false,p->{});
        assertTrue(report.contains("12.3V"));
        assertEquals("ATI\rATRV\r",device.requests());
        Peer ecu=new Peer(id+"41 00 00 18 00 00\r>A6\r>41 0D 00\r>41 0C 0C 80\r>NO DATA\r>");
        String read=ElmSession.scan(ecu,true,p->{});
        assertTrue(read.contains("800 rpm"));
        assertTrue(read.contains("車速　0 km/h"));
        assertTrue(read.contains("03　取得不可"));
        assertEquals("ATI\rATRV\r0100\rATDPN\r010D\r010C\r03\r",ecu.requests());
        String sample=ElmSession.example();
        for (String s:new String[]{"点灯","P0133","79 °C","25.1 %","800 rpm"}) assertTrue(sample,sample.contains(s));
    }

    @Test public void boundedInputStopsOnNonElmOrFramingErrors() {
        for (String first:new String[]{"ELM327\r","x".repeat(4097)+">","unknown>","ELM327\0>","ELM327\u0003>"}) {
            Peer peer=new Peer(first);
            assertThrows(IOException.class,()->ElmSession.scan(peer,true,p->{}));
            assertEquals("ATI\r",peer.requests());
        }
    }
}
