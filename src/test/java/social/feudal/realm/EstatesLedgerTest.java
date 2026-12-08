package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class EstatesLedgerTest {
    @TempDir Path tmp;
    private static final String RULER = "00000000-0000-0000-0000-000000000011";
    private static final String REGENT = "00000000-0000-0000-0000-000000000022";

    @Test void estatePrivilegesShiftEquilibriumModifiersAndRevocationPenalizesSatisfaction() throws Exception {
        try (var s = new RealmStore(tmp.resolve("estates.sqlite"))) {
            s.initialize("world", 0, 0, RULER);
            var el = new EstatesLedger(s, null);

            assertEquals(100, el.taxYieldMultiplierPercent("crown"));
            assertEquals(0, el.laborBonusHours("crown"));

            el.grantPrivilege("crown", RULER, EstatesLedger.Privilege.CHURCH_TITHE);
            el.grantPrivilege("crown", RULER, EstatesLedger.Privilege.COMMUNE_ROADWAYS);
            el.grantPrivilege("crown", RULER, EstatesLedger.Privilege.MONASTIC_RELIEF);

            assertTrue(el.standing("crown", EstatesLedger.Estate.CLERGY).satisfaction() >= 75);
            assertEquals(130, el.birthBonusPercent("crown"));
            assertTrue(el.halvesFamineDeaths("crown"));
            assertTrue(el.laborBonusHours("crown") >= 8);

            // Revoking privilege drops satisfaction by 25
            int before = el.standing("crown", EstatesLedger.Estate.BURGHERS).satisfaction();
            el.revokePrivilege("crown", RULER, EstatesLedger.Privilege.COMMUNE_ROADWAYS);
            assertEquals(before - 25, el.standing("crown", EstatesLedger.Estate.BURGHERS).satisfaction());
        }
    }

    @Test void regencyScalesBlockDismissalAboveSixtyAndReturnToCrownWhenSwungToZero() throws Exception {
        try (var s = new RealmStore(tmp.resolve("regency.sqlite"))) {
            s.initialize("world", 0, 0, RULER);
            var el = new EstatesLedger(s, null);

            el.appointRegent("crown", RULER, REGENT, "幼主辅政");
            assertEquals(25, el.regency("crown").scales());

            // Regent swings scales upward across seasons above 60 -> blocks unilateral dismissal!
            s.update("INSERT OR REPLACE INTO setting VALUES('season','1')");
            el.swingRegencyScales("crown", REGENT, 20);
            s.update("INSERT OR REPLACE INTO setting VALUES('season','2')");
            el.swingRegencyScales("crown", REGENT, 20);
            assertEquals(65, el.regency("crown").scales());
            assertThrows(IllegalArgumentException.class, () -> el.endRegency("crown", RULER));

            // Ruler swings scales back below 60 next season and resumes personal rule
            s.update("INSERT OR REPLACE INTO setting VALUES('season','3')");
            el.swingRegencyScales("crown", RULER, 15);
            assertEquals(50, el.regency("crown").scales());
            el.endRegency("crown", RULER);
            assertNull(el.regency("crown"));
        }
    }
}
