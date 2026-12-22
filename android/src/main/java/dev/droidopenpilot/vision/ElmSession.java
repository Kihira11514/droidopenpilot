package dev.droidopenpilot.vision;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.Consumer;

/** One foreground scan. No terminal, custom headers, clear DTC or persistent ELM setup. */
final class ElmSession {
    private ElmSession() {}

    // Only these fixed strings can reach the socket. No input from the screen is sent as text.
    private enum Query {
        ID("ATI"), VOLTS("ATRV"), PROTOCOL("ATDPN"), SUPPORTED("0100"),
        STATUS("0101"), SPEED("010D"), RPM("010C"), TEMP("0105"), LOAD("0104"), THROTTLE("0111"), CODES("03");
        final String command;
        Query(String s) { command=s; }
    }
    private interface Exchange { String ask(Query q) throws IOException; }

    static boolean onLink(InetAddress local,int prefix,InetAddress target) {
        if (!(local instanceof Inet4Address) || !(target instanceof Inet4Address) ||
                prefix<1 || prefix>31 || target.equals(local) || !target.isSiteLocalAddress()) return false;
        int mask=-1 << (32-prefix);
        int source=java.nio.ByteBuffer.wrap(local.getAddress()).getInt();
        int dest=java.nio.ByteBuffer.wrap(target.getAddress()).getInt();
        return (source&mask)==(dest&mask) && (prefix==31 || ((dest&~mask)!=0 && (dest&~mask)!=~mask));
    }

    static InetSocketAddress endpoint(String host,String port) throws IOException {
        String[] parts=host.trim().split("\\.",-1);
        byte[] ip=new byte[4];
        if (parts.length!=4) throw new IOException("IPv4 アドレスを指定してください");
        for (int i=0;i<4;i++) {
            String s=parts[i];
            if (!s.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(s)>255)
                throw new IOException("IPv4 の各数値は 0〜255 です");
            ip[i]=(byte)Integer.parseInt(s);
        }
        InetAddress address=InetAddress.getByAddress(ip);
        if (!address.isSiteLocalAddress()) throw new IOException("アダプターのプライベート IPv4 を指定してください");
        if (!port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port)>65535)
            throw new IOException("TCP ポートは 1〜65535 です");
        return new InetSocketAddress(address,Integer.parseInt(port));
    }

    static String scan(Socket socket,boolean vehicle,Consumer<String> progress) throws IOException {
        InputStream in=new BufferedInputStream(socket.getInputStream());
        OutputStream out=socket.getOutputStream();
        long deadline=System.nanoTime()+35_000_000_000L;
        return run(q -> {
            check(deadline);
            out.write((q.command+"\r").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            long end=Math.min(deadline,System.nanoTime()+(q==Query.SUPPORTED ? 14_000_000_000L : 4_000_000_000L));
            StringBuilder text=new StringBuilder();
            while(text.length()<4096) {
                check(end);
                if (in.available()==0) socket.setSoTimeout((int)Math.max(1,(end-System.nanoTime())/1_000_000L));
                int b=in.read();
                if (b<0) throw new EOFException("応答途中で切断されました");
                if (b=='>') return text.toString();
                if ((b<32 && b!='\r' && b!='\n' && b!='\t') || b>126)
                    throw new IOException("ELM327 のテキスト応答ではありません");
                text.append((char)b);
            }
            throw new IOException("応答上限を超えました");
        },vehicle,progress);
    }

    private static void check(long until) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (System.nanoTime()>=until) throw new SocketTimeoutException();
    }

    private static String info(Exchange link,Query q) throws IOException {
        StringBuilder result=new StringBuilder();
        for (String row:link.ask(q).split("[\\r\\n]+")) {
            if (row.trim().replace(" ","").equalsIgnoreCase(q.command)) continue;
            if (result.length()>0) result.append(' ');
            result.append(row.trim());
        }
        if (result.length()>96) throw new IOException("機器の応答が長すぎます");
        return result.toString().trim();
    }

    private static String run(Exchange link,boolean vehicle,Consumer<String> progress) throws IOException {
        String id=info(link,Query.ID);
        if (!id.toUpperCase(Locale.ROOT).matches("(ELM327|STN[0-9]+|OBDLINK|V-LINK|VLINK).*"))
            throw new IOException("ELM327 互換機として識別できません。車両照会を中止しました");
        StringBuilder report=new StringBuilder("機器　").append(id);
        progress.accept(report.toString());
        String volts=info(link,Query.VOLTS);
        report.append("\n電源電圧　").append(volts.matches("[0-9]{1,2}(\\.[0-9]{1,2})? ?[Vv]") ? volts : "取得不可");
        if (!vehicle) return report.append("\n機器応答あり。車両への照会は行っていません。").toString();

        progress.accept(report+"\n標準 OBD の対応項目を確認中…");
        String response=link.ask(Query.SUPPORTED);
        ObdDecoder.Reply reply=ObdDecoder.available(response);
        if (reply.data.length!=4) throw new IOException("対応 PID の応答長が不正です");
        String protocol=info(link,Query.PROTOCOL).toUpperCase(Locale.ROOT);
        if (!protocol.matches("A?[6789]")) throw new IOException("ISO 15765-4 CAN を確認できません");
        report.append("\nISO 15765-4  /  ").append(protocol);
        if (!reply.ecu.isEmpty()) report.append("　ECU ").append(reply.ecu);
        else report.append("　ECU 識別なし");
        report.append(String.format(Locale.US,"\n対応 PID 01–20　%02X%02X%02X%02X",
                        reply.data[0],reply.data[1],reply.data[2],reply.data[3]));
        int received=0, requested=0;
        for (Query q:new Query[]{Query.STATUS,Query.SPEED,Query.RPM,Query.TEMP,Query.LOAD,Query.THROTTLE,Query.CODES}) {
            int pid=q==Query.CODES ? -1 : Integer.parseInt(q.command.substring(2),16);
            if (pid!=-1 && !ObdDecoder.supports(reply.data,pid)) continue;
            requested++;
            progress.accept(report+"\n"+q.command+"  読み取り中…");
            String raw=link.ask(q);
            try {
                byte[] data=ObdDecoder.decode(raw,q.command,reply.ecu).data;
                String item=pid<0 ? ObdDecoder.troubleCodes(data) : ObdDecoder.value(pid,data);
                report.append("\n").append(item);
                received++;
            } catch (IOException e) {
                report.append("\n").append(q.command).append("　取得不可（").append(e.getMessage()).append("）");
            }
        }
        if (received==0) {
            progress.accept(report.toString());
            throw new IOException("有効な測定値・故障コードの応答がありません");
        }
        return report.append("\n取得　").append(received).append(" / ").append(requested).append(" 項目").toString();
    }

    // No external connection. The same parser processes both test and device replies.
    static String example() throws IOException {
        return run(q -> switch(q) {
            case ID -> "ATI\rELM327 v1.5\r";
            case VOLTS -> "12.5V\r";
            case PROTOCOL -> "A6\r";
            case SUPPORTED -> "SEARCHING...\r7E8 06 41 00 98 18 80 00";
            case STATUS -> "7E8 06 41 01 81 00 00 00";
            case RPM -> "7E8 04 41 0C 0C 80";
            case SPEED -> "7E8 03 41 0D 00";
            case TEMP -> "7E8 03 41 05 77";
            case LOAD -> "7E8 03 41 04 40";
            case THROTTLE -> "7E8 03 41 11 0A";
            case CODES -> "7E8 04 43 01 01 33";
        },true,s -> {});
    }
}
