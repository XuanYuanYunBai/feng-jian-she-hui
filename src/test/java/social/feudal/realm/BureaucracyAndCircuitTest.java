package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BureaucracyAndCircuitTest {
    @TempDir Path tmp;
    static final String RULER = "00000000-0000-0000-0000-000000000020";
    static final String BAILIFF = "00000000-0000-0000-0000-000000000021";
    static final String MINISTER = "00000000-0000-0000-0000-000000000022";

    @Test void courtOfficersBoostControlMarketAccessRetinuesAndRoadSafety() throws Exception {
        try (var s = new RealmStore(tmp.resolve("hof.sqlite"))) {
            s.initialize("world", 0, 0, RULER);
            var bur = new ImperialBureaucracy(s, null);
            var prox = new ProximityControl(s, null);
            prox.bureaucracy = bur;
            var retinues = new RetinueWarfare(s, null);
            var logistics = new BulkLogistics(s, null);
            var fiscal = new FiscalLedger(s);
            fiscal.bureaucracy = bur;
            fiscal.proximity = prox;

            int baseCtrl = prox.chunkControl("crown", 4, 0);
            int baseCap = retinues.maxRetinueCap(RULER);
            int baseDanger = logistics.chunkDanger(4, 0, social.feudal.transport.RoadSurface.GRAVEL);

            bur.appointCourtOfficer(RULER, "crown", ImperialBureaucracy.CourtRole.SENESCHAL, MINISTER, 2);
            bur.appointCourtOfficer(RULER, "crown", ImperialBureaucracy.CourtRole.MARSHAL, BAILIFF, 2);
            bur.appointCourtOfficer(RULER, "crown", ImperialBureaucracy.CourtRole.CHAMBERLAIN, MINISTER, 2);

            assertEquals(baseCtrl + 12, prox.chunkControl("crown", 4, 0));
            assertEquals(baseCap + 2, retinues.maxRetinueCap(RULER));
            assertTrue(logistics.chunkDanger(4, 0, social.feudal.transport.RoadSurface.GRAVEL) < baseDanger);

            // Chamberlain enjoys delegated fiscal collection right on Crown depots
            assertEquals("crown", fiscal.collectRight(fiscal.depot("ford"), MINISTER));
        }
    }

    @Test void localBailiwickProjectsControlSuffersNeglectCorruptionPurgesOnKoenigsumrittAndFeudalizesAt100() throws Exception {
        try (var s = new RealmStore(tmp.resolve("vogtei.sqlite"))) {
            s.initialize("world", 0, 0, RULER);
            s.update("INSERT OR REPLACE INTO setting VALUES('season','1')");
            var bur = new ImperialBureaucracy(s, null);
            var prox = new ProximityControl(s, null);
            prox.bureaucracy = bur;
            var fiscal = new FiscalLedger(s);
            fiscal.proximity = prox;
            fiscal.bureaucracy = bur;

            // Without road or bailiwick, distant depot 'ford' at (7,0) has low wild control (16%)
            assertEquals(20, prox.chunkControl("crown", 7, 0));

            // Establish a Bailiwick at (6,0) -> projects secondary Control + fresh Royal Presence aura (>= 85%)!
            bur.establishBailiwick(RULER, "crown", "ostamt", "东渡管署", BAILIFF, 6, 0, 6, 4);
            assertTrue(prox.chunkControl("crown", 7, 0) >= 85);
            fiscal.begin(1);
            assertTrue(fiscal.quota("ford", 1) >= 13);

            // Neglecting stipends & Royal Circuits for 3 seasons causes corruption & entrenchment
            for (int season = 2; season <= 4; season++) {
                s.update("INSERT OR REPLACE INTO setting VALUES('season',?)", String.valueOf(season));
                bur.onSeasonAdvance(season);
            }
            var neglected = bur.bailiwick("ostamt");
            assertTrue(neglected.corruptionPct() >= 30);
            assertTrue(neglected.entrenchment() >= 75);

            // Königsumritt (Royal Circuit): Ruler must physically stand at (6,0); remote attempt from (0,0) fails!
            assertThrows(IllegalArgumentException.class, () -> bur.performRoyalCircuit(RULER, "ostamt", 0, 0));
            bur.performRoyalCircuit(RULER, "ostamt", 6, 0);
            var audited = bur.bailiwick("ostamt");
            assertEquals(0, audited.corruptionPct());
            assertTrue(audited.entrenchment() < neglected.entrenchment());

            // If ruler neglects again until Entrenchment reaches 100, Ministerialis bailiff converts it to a hereditary Knight Fief!
            for (int season = 5; season <= 8; season++) {
                s.update("INSERT OR REPLACE INTO setting VALUES('season',?)", String.valueOf(season));
                bur.onSeasonAdvance(season);
            }
            assertEquals(100, bur.bailiwick("ostamt").entrenchment());
            String fiefId = bur.claimMinisterialFief(BAILIFF, "ostamt");
            assertEquals("采邑骑士", s.title(fiefId).rank());
            assertEquals(BAILIFF, s.title(fiefId).seal());
            assertEquals(fiefId, s.owner(6, 0));
        }
    }
}
