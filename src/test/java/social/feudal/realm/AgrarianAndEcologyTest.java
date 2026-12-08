package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AgrarianAndEcologyTest {
    @TempDir Path tmp;
    private static final String LORD = "00000000-0000-0000-0000-000000000033";

    @Test void sealedGranaryPreventsYearRoundSpoilageWhileOpenStorageHalvesOverdueGrain() {
        // Unsealed open barrel: survives 1 season transition (age=1 -> 0 spoiled), then loses 50% per overdue season!
        assertEquals(0, AgrarianClimate.computeSpoiledAmount(64, 1, 2, false));
        assertEquals(32, AgrarianClimate.computeSpoiledAmount(64, 1, 3, false));
        assertEquals(48, AgrarianClimate.computeSpoiledAmount(64, 1, 4, false));

        // Sealed underground granary: 0% spoilage across 4 full seasons (1 complete year)!
        assertEquals(0, AgrarianClimate.computeSpoiledAmount(64, 1, 5, true));
        // Only gentle 15% loss in year 2
        assertEquals(10, AgrarianClimate.computeSpoiledAmount(64, 1, 6, true));
    }

    @Test void threeFieldSoilFertilityDepletesUnderMonocultureAndRecoversViaFallowOrCompost() throws Exception {
        try (var s = new RealmStore(tmp.resolve("ecology.sqlite"))) {
            s.initialize("world", 0, 0, LORD);
            var eco = new FiniteEcology(s, null);

            assertEquals(100, eco.fertility(2, 2));
            for (int i = 0; i < 48; i++) eco.recordCropHarvest(2, 2, 1);
            int depleted = eco.fertility(2, 2);
            assertTrue(depleted < 92);

            // Bran compost manuring restores +15% immediately
            int manured = eco.applyCompost(2, 2, 1);
            assertEquals(Math.min(100, depleted + 15), manured);

            // Leaving another depleted chunk fallow across season advance restores +25%
            for (int i = 0; i < 64; i++) eco.recordCropHarvest(3, 3, 1);
            int low = eco.fertility(3, 3);
            assertTrue(low <= 84);
            // Season 1 closes (had harvests -> resets counter to 0), Season 2 closes fallow -> +25%
            eco.onSeasonAdvance(2);
            eco.onSeasonAdvance(3);
            assertEquals(Math.min(100, low + 25), eco.fertility(3, 3));
        }
    }

    @Test void biomeRgoCropHarvestAndManorialBanalitePoliciesEnforceMedievalConstraints() throws Exception {
        // River Plains Autumn harvest at 100% fertility doubles yield vs Mountain rocky soil
        int plainsAutumn = AgrarianClimate.cropHarvestCount(1, ProximityControl.Zone.RIVER_PLAINS,
                AgrarianClimate.SeasonPhase.AUTUMN, 100);
        int mountainSpring = AgrarianClimate.cropHarvestCount(1, ProximityControl.Zone.HIGHLAND_MOUNTAIN,
                AgrarianClimate.SeasonPhase.SPRING, 100);
        assertTrue(plainsAutumn >= 2);
        assertEquals(1, mountainSpring);

        // Wild smelting slag loss occurs deterministically ~30% of the time
        int losses = 0;
        for (int i = 1; i <= 100; i++) {
            if (ManorialBanalite.wildSmeltSlagLoss(10, 64, -20, i)) losses++;
        }
        assertTrue(losses >= 20 && losses <= 40);

        try (var s = new RealmStore(tmp.resolve("banalite.sqlite"))) {
            s.initialize("world", 0, 0, LORD);
            var reg = new SettlementRegister(s);
            reg.estate(new SettlementRegister.Manor("oak", "橡庄", LORD, 4, 64, 4,
                    FirstHolding.yard(4, 4), 100, 0, true), 100);
            var mb = new ManorialBanalite(s, null, 25);
            mb.setPolicy("oak", LORD, 15, true);
            assertEquals(15, mb.policy("oak").tollPercent());
            assertThrows(IllegalArgumentException.class, () -> mb.setPolicy("oak", LORD, 35, true));
        }
    }
}
