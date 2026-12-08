package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WarfareAndSiegeTest {
    @TempDir Path tmp;
    private static final String DUKE = "00000000-0000-0000-0000-000000000044";
    private static final String VASSAL = "00000000-0000-0000-0000-000000000055";

    @Test void mountAndBladeUnitCountersCouchedLanceAndWarhammerPhysicsHold() {
        // Couched Lance on galloping horse vs clumsy foot use
        double footLance = MedievalArmory.computeLanceDamage(6.0, false, 0.0);
        double gallopLance = MedievalArmory.computeLanceDamage(6.0, true, 0.35);
        assertTrue(footLance < 4.0);
        assertTrue(gallopLance >= 20.0);

        // Warhammer armor-bypassing blunt trauma scales against heavy plate (20 armor) vs unarmored (0 armor)
        assertEquals(7.0, MedievalArmory.computeWarhammerDamage(7.0, 0.0), 0.01);
        assertEquals(16.0, MedievalArmory.computeWarhammerDamage(7.0, 20.0), 0.01);

        // Tactical Retinue Rock-Paper-Scissors:
        // 1. Charging Mounted Knight crushes Crossbowman, but gets blunted & counter-impaled by braced Spearman!
        double knightVsCrossbow = RetinueWarfare.computeTacticalDamage(
                RetinueWarfare.UnitClass.MOUNTED_KNIGHT, RetinueWarfare.UnitClass.CROSSBOWMAN,
                false, false, true, false);
        double knightVsBracedPike = RetinueWarfare.computeTacticalDamage(
                RetinueWarfare.UnitClass.MOUNTED_KNIGHT, RetinueWarfare.UnitClass.SPEARMAN,
                false, true, true, false);
        double bracedPikeVsKnight = RetinueWarfare.computeTacticalDamage(
                RetinueWarfare.UnitClass.SPEARMAN, RetinueWarfare.UnitClass.MOUNTED_KNIGHT,
                true, true, false, false);
        assertTrue(knightVsCrossbow >= 17.0);
        assertTrue(knightVsBracedPike < 4.5);
        assertTrue(bracedPikeVsKnight >= 10.5);

        // 2. Landsknecht greatsword/halberd breaks Spearman line
        double landsknechtVsPike = RetinueWarfare.computeTacticalDamage(
                RetinueWarfare.UnitClass.LANDSKNECHT, RetinueWarfare.UnitClass.SPEARMAN,
                false, true, false, true);
        assertTrue(landsknechtVsPike >= 12.5);
    }

    @Test void retinueCapsFortificationRegaliaAndRoadDangerRespondToContractsAndPatrols() throws Exception {
        try (var s = new RealmStore(tmp.resolve("warfare.sqlite"))) {
            s.initialize("world", 0, 0, DUKE);
            s.update("UPDATE title SET lawful=?,seal=? WHERE id='abbey'", VASSAL, VASSAL);
            s.update("UPDATE title SET lawful=?,seal=? WHERE id='march'", VASSAL, VASSAL);

            var fc = new FeudalContracts(s, null);
            var rw = new RetinueWarfare(s, null);
            var siege = new SiegeFortifications(s, null);
            var logistics = new BulkLogistics(s, null);

            // Emperor cap (16) > March Margrave cap (8 + 4 March bonus = 12)
            assertEquals(16, rw.maxRetinueCap(DUKE));
            fc.contract("march"); // initialize March contract
            assertEquals(12, rw.maxRetinueCap(VASSAL));

            // Befestigungsregal (Fortification Right): Sovereign & March hold it; Abbey without FORTIFICATION does not!
            fc.contract("abbey");
            assertTrue(siege.hasFortificationRegal("crown"));
            assertTrue(siege.hasFortificationRegal("march"));
            assertFalse(siege.hasFortificationRegal("abbey"));

            fc.modifyContract("abbey", DUKE, 2, 1,
                    FeudalContracts.Right.COUNCIL.mask | FeudalContracts.Right.FORTIFICATION.mask, false);
            assertTrue(siege.hasFortificationRegal("abbey"));

            // Battering ram crew synergy
            assertTrue(SiegeFortifications.ramImpactDamage(3, true) > SiegeFortifications.ramImpactDamage(1, true) * 2);

            // Road Travel Danger drops sharply on Masonry highways vs wild frontier
            int wildDanger = logistics.chunkDanger(40, 40, null);
            int capitalHighwayDanger = logistics.chunkDanger(0, 0, social.feudal.transport.RoadSurface.MASONRY);
            assertTrue(wildDanger >= 50);
            assertTrue(capitalHighwayDanger <= 20);
        }
    }
}
