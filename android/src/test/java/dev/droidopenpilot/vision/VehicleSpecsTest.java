package dev.droidopenpilot.vision;

import org.junit.Test;
import java.io.*;
import java.nio.file.*;
import static org.junit.Assert.*;

public class VehicleSpecsTest {
    @Test public void packagedCatalogMapsOnlyExactVersions() throws Exception {
        int count=0, formats=0;
        try (var in=Files.newBufferedReader(Path.of("src/main/assets/platforms.tsv"))) {
            var specs=new VehicleSpecs(in);
            var rows=Files.readAllLines(Path.of("src/main/assets/vehicles.tsv"));
            assertEquals(683,rows.size());
            assertEquals(137,rows.stream().filter(s->s.contains("AlexandreSato")).count());
            for (String row:rows) {
                String selection=row.replace('\t','\n');
                var spec=specs.suggest(selection);
                if (spec==null) continue;
                assertTrue(spec.wheelbase()>=1.5 && spec.wheelbase()<=5);
                count++;
                if (spec.profile()!=Signals.Profile.NONE) formats++;
            }
            assertEquals(336,count);
            assertEquals(205,formats);
            String latest="Volkswagen ID.4 2024-25\nACC\nsunny, openpilot";
            assertEquals(Signals.Profile.MEB24,specs.suggest(latest).profile());
            assertEquals(Signals.Profile.MEB,specs.suggest(latest.replace("2024-25","2021-23")).profile());
            assertNull(specs.suggest(latest.replace("openpilot","fork")));
            assertNull(specs.suggest(latest.replace("2024-25","2026")));
            var bmw=specs.suggest("BMW E90 2005-11\nCruise\nBMW-E8x-E9x");
            assertEquals(2.76,bmw.wheelbase(),.0001);
            assertEquals(Signals.Profile.BMW_FORK,bmw.profile());
            String key=VehicleSpecs.searchKey(latest);
            for (String query:new String[]{"VW ID4 2025","VW　ID.4 2024", "フォルクスワーゲン sunnyPilot"}) {
                assertTrue(VehicleSpecs.matches(key,VehicleSpecs.query(query)));
            }
            assertFalse(VehicleSpecs.matches(key,VehicleSpecs.query("VW 2023 ID4")));
        }
    }

    @Test public void rejectUntrustedDimensionsAndDuplicates() {
        String one="name\tid\t2.7\tMQB\n";
        for (String item:new String[]{"NaN","6","x","0.1"}) {
            assertThrows(IOException.class,()-> new VehicleSpecs(new StringReader(one.replace("2.7",item))));
        }
        assertThrows(IOException.class,()-> new VehicleSpecs(new StringReader(one+one)));
    }
}
