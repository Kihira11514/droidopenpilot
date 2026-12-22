package dev.droidopenpilot.vision;

import java.io.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only exactly matched year ranges from the pinned platform tables may propose settings. */
final class VehicleSpecs {
    record Spec(String platform, float wheelbase, Signals.Profile profile) {}
    private final Map<String,Spec> byName=new HashMap<>();
    private static final Pattern RANGE=Pattern.compile("\\b((?:19|20)\\d\\d)-(\\d\\d)\\b");
    private static final Pattern PUNCTUATION=Pattern.compile("[\\s.\\-/]+");

    VehicleSpecs(Reader input) throws IOException {
        BufferedReader reader=new BufferedReader(input);
        String line;
        while ((line=reader.readLine())!=null) {
            String[] row=line.split("\t",-1);
            if (row.length!=4 || row[0].isEmpty() || row[1].isEmpty()) throw new IOException("車両定義の形式");
            float base;
            try {
                base=row[2].isEmpty() ? 0 : Float.parseFloat(row[2]);
            } catch (NumberFormatException e) { throw new IOException("ホイールベース",e); }
            if (base==0) continue;
            if (!(base>=1.5 && base<=5)) throw new IOException("ホイールベースの範囲");
            Spec spec=new Spec(row[1],base,Signals.Profile.parse(row[3]));
            if (byName.put(row[0],spec)!=null) throw new IOException("車両定義の重複");
        }
    }

    Spec suggest(String selection) {
        String[] fields=selection.split("\n",-1);
        if (fields.length!=3) return null;
        Spec spec=byName.get(fields[0]);
        if (spec==null) return null;
        String source=switch(spec.profile()) {
            case BMW_FORK -> "BMW-E8x-E9x";
            case GOLF85 -> "Droidpilot";
            default -> "openpilot";
        };
        return Arrays.asList(fields[2].split(", ")).contains(source) ? spec : null;
    }

    private static String normalize(String s) {
        return PUNCTUATION.matcher(s.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    // Search uses aliases. Suggestions above deliberately do not.
    static String searchKey(String row) {
        String name=row.split("\n",2)[0];
        StringBuilder key=new StringBuilder(normalize(row));
        Matcher m=RANGE.matcher(name);
        while (m.find()) {
            int first=Integer.parseInt(m.group(1)), last=first/100*100+Integer.parseInt(m.group(2));
            if (last<first) last+=100;
            if (last-first<40) for (int y=first+1;y<=last;y++) key.append(' ').append(y);
        }
        return key.toString();
    }

    static String[] query(String text) {
        String[] words=text.trim().split("[\\s　]+");
        for (int i=0;i<words.length;i++) {
            words[i]=switch (normalize(words[i])) {
                case "vw", "フォルクスワーゲン", "ワーゲン" -> "volkswagen";
                case "sunnypilot" -> "sunny";
                case "satopilot" -> "alexandresato";
                case "dragonpilot" -> "dragon";
                case "イチローパイロット" -> "ichiropilot";
                default -> normalize(words[i]);
            };
        }
        return words;
    }

    static boolean matches(String key,String[] query) {
        for (String word:query) if (!key.contains(word)) return false;
        return true;
    }
}
