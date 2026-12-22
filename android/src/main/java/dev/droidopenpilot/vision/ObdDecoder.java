package dev.droidopenpilot.vision;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Adapted from pires/obd-java-api 74c688fe (Apache 2.0, assets/obd-java-LICENSE.txt).
 * SpeedCommand, RPMCommand, TemperatureCommand, PercentageObdCommand, DtcNumberCommand
 * and TroubleCodesCommand. Changes: strict length checks, prompt framing, fixed requests,
 * no reset/clear, CAN replies only, one responder for the lifetime of the scan.
 */
final class ObdDecoder {
    private ObdDecoder() {}

    static String value(int pid, byte[] data) throws IOException {
        int n=switch(pid) {
            case 1 -> 4;
            case 12 -> 2;
            case 4,5,13,17 -> 1;
            default -> throw new IOException("対象外 PID");
        };
        if (data.length!=n) throw new IOException("PID 応答長が不正です");
        int a=data[0]&255;
        return switch(pid) {
            case 1 -> "警告灯 "+((a&128)!=0 ? "点灯" : "消灯")+"　故障コード数 "+(a&127);
            case 4 -> String.format(Locale.US,"エンジン負荷　%.1f %%",a*100./255);
            case 5 -> "冷却水温　"+(a-40)+" °C";
            case 12 -> String.format(Locale.US,"エンジン回転数　%.0f rpm",(a*256+(data[1]&255))/4.);
            case 13 -> "車速　"+a+" km/h";
            case 17 -> String.format(Locale.US,"スロットル開度　%.1f %%",a*100./255);
            default -> throw new AssertionError();
        };
    }

    static String troubleCodes(byte[] data) throws IOException {
        if (data.length==0 || 1+2*(data[0]&255)!=data.length) throw new IOException("故障コードの件数と応答長が不一致");
        if (data[0]==0) return "保存済み排出ガス関連 DTC　0 件";
        StringBuilder result=new StringBuilder("保存済み排出ガス関連 DTC");
        for (int i=1;i<data.length;i+=2) {
            int high=data[i]&255, low=data[i+1]&255;
            if ((high|low)==0) throw new IOException("故障コードが不正です");
            result.append(String.format(Locale.US,"  %c%04X","PCBU".charAt(high>>>6),((high&63)<<8)|low));
        }
        return result.toString();
    }

    static boolean supports(byte[] bitmap,int pid) throws IOException {
        if (bitmap.length!=4 || pid<1 || pid>32) throw new IOException("対応 PID 応答が不正です");
        return (bitmap[(pid-1)/8] & (0x80>>>((pid-1)%8)))!=0;
    }

    static final class Reply {
        // "" is an adapter with headers off. Never attribute such a reading to a specific ECU.
        final String ecu;
        final byte[] data;
        Reply(String ecu,byte[] data) { this.ecu=ecu; this.data=data; }
    }

    // Some adapters suppress CAN IDs and return a supported-PID bitmap from more than
    // one ECU. Combine availability only. Conflicting measurements remain ambiguous.
    static Reply available(String text) throws IOException {
        byte[] union=null;
        for (String row:text.toUpperCase(Locale.ROOT).split("[\\r\\n]+")) {
            String line=row.replace(" ","").replace("\t","").replace("SEARCHING...","");
            if (line.isEmpty() || line.equals("0100")) continue;
            if (!line.matches("4100[0-9A-F]{8}")) return decode(text,"0100",null);
            byte[] data=decode(line,"0100","").data;
            if (union==null) union=data;
            else for (int j=0;j<4;j++) union[j]|=data[j];
        }
        if (union==null) throw new IOException("対応 PID の応答がありません");
        return new Reply("",union);
    }

    private static int number(String text) throws IOException {
        try { return Integer.parseInt(text,16); }
        catch (NumberFormatException e) { throw new IOException("16進応答が不正です"); }
    }

    private static final class Parts {
        final StringBuilder hex=new StringBuilder();
        int size=-1, next;
        void add(String fragment,int index) throws IOException {
            if (index!=next || fragment.length()==0 || (fragment.length()&1)!=0 || hex.length()>=size*2)
                throw new IOException("分割応答の順序または長さが不正です");
            hex.append(fragment);
            next++;
        }
        String finish() throws IOException {
            if (size<1 || size>512 || hex.length()<size*2 || hex.length()>size*2+12)
                throw new IOException("分割応答が未完了です");
            return hex.substring(0,size*2);
        }
    }

    /** ELM autoformatted replies and ISO-TP with 11/29 bit headers. No raw CAN output. */
    static Reply decode(String text, String request,String expectedEcu) throws IOException {
        String prefix=request.equals("03") ? "43" : "41"+request.substring(2);
        Map<String,Parts> responses=new LinkedHashMap<>();
        for (String raw:text.toUpperCase(Locale.ROOT).split("[\\r\\n]+")) {
            String line=raw.replace(" ","").replace("\t","").replace("SEARCHING...","");
            if (line.isEmpty() || line.equals(request)) continue;
            if (line.equals("NODATA") || line.equals("UNABLETOCONNECT") || line.contains("ERROR") || line.equals("STOPPED")
                    || line.equals("?") || line.equals("CANBUSY") || line.equals("BUFFERFULL"))
                throw new IOException("OBD 応答 "+line);
            if (!line.matches("[0-9A-F:]+")) throw new IOException("ELM 応答形式が不明です");
            String ecu="";
            int header=line.matches("7E[89A-F][0-9A-F]{4,}") ? 3 :
                    line.matches("18DAF1[0-9A-F]{6,}") ? 8 : 0;
            if (header!=0) {
                ecu=line.substring(0,header);
                if (expectedEcu!=null && !expectedEcu.equals(ecu)) continue;
                line=line.substring(header);
            }
            Parts part=responses.get(ecu);
            if (part==null) {
                part=new Parts();
                responses.put(ecu,part);
            }
            if (header!=0) {
                if ((line.length()&1)!=0 || line.length()>16) throw new IOException("CAN 応答長が不正です");
                int pci=number(line.substring(0,2));
                if ((pci&0xf0)==0x20) {
                    if (part.next<1 || (part.next&15)!=(pci&15)) throw new IOException("ISO-TP 連番エラー");
                    part.add(line.substring(2),part.next);
                } else {
                    if (part.size>=0) throw new IOException("ECU の応答が重複しています");
                    if (pci>=1 && pci<=7) {
                        part.size=pci;
                        part.add(line.substring(2),0);
                    } else if ((pci&0xf0)==0x10 && line.length()==16) {
                        part.size=number(line.substring(1,4));
                        if (part.size<=7) throw new IOException("ISO-TP 長さエラー");
                        part.add(line.substring(4),0);
                    } else throw new IOException("ISO-TP ヘッダーが不正です");
                }
            } else if (line.length()==3 && line.indexOf(':')<0 && part.size<0) {
                part.size=number(line);  // ELM length line before 0:, 1: ...
            } else if (line.matches("[0-9A-F]:[0-9A-F]+")) {
                if (number(line.substring(0,1))!=(part.next&15)) throw new IOException("分割行が欠落しています");
                part.add(line.substring(2),part.next);
            } else {
                if (part.size>=0) {
                    if (line.contentEquals(part.hex) && part.size*2==line.length()) continue;
                    throw new IOException("複数応答を区別できません");
                }
                if (line.indexOf(':')>=0) throw new IOException("形式エラー");
                part.size=line.length()/2;
                part.add(line,0);
            }
        }

        // A header-visible ECU must stay the same across PIDs. Never silently combine responders.
        String key=expectedEcu;
        if (key==null) {
            if (responses.size()==1) key=responses.keySet().iterator().next();
            else if (responses.containsKey("7E8")) key="7E8";
            else if (responses.containsKey("18DAF110")) key="18DAF110";
        }
        if (key==null || !responses.containsKey(key)) throw new IOException("ECU を特定できません");
        String payload=responses.get(key).finish();
        if (!payload.startsWith(prefix)) throw new IOException("要求したモード・PID と応答が不一致");
        byte[] data=new byte[(payload.length()-prefix.length())/2];
        for(int i=0;i<data.length;i++) {
            int j=prefix.length()+2*i;
            data[i]=(byte)number(payload.substring(j,j+2));
        }
        return new Reply(key,data);
    }
}
