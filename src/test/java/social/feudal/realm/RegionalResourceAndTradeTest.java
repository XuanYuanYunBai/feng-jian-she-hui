package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RegionalResourceAndTradeTest {
    @TempDir Path tmp;
    private static final String EMPEROR = "00000000-0000-0000-0000-000000000101";
    private static final String MOUNTAIN_DUKE = "00000000-0000-0000-0000-000000000102";
    private static final String PLAINS_COUNT = "00000000-0000-0000-0000-000000000103";

    @Test void geologicalExclusivityForcesCrossBiomeMineralTrade() {
        int mountainIron = 0, plainsIron = 0, aridIron = 0;
        int aridGold = 0, plainsGold = 0;
        int mountainCoal = 0, coastCoal = 0;

        for (int roll = 0; roll < 100; roll++) {
            mountainIron += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.HIGHLAND_MOUNTAIN, RegionalResourceOverhaul.OreCategory.IRON, true, 16, roll);
            plainsIron += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.RIVER_PLAINS, RegionalResourceOverhaul.OreCategory.IRON, false, 16, roll);
            aridIron += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.ARID_STEPPE, RegionalResourceOverhaul.OreCategory.IRON, false, 16, roll);

            aridGold += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.ARID_STEPPE, RegionalResourceOverhaul.OreCategory.GOLD, true, 16, roll);
            plainsGold += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.RIVER_PLAINS, RegionalResourceOverhaul.OreCategory.GOLD, false, 16, roll);

            mountainCoal += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.HIGHLAND_MOUNTAIN, RegionalResourceOverhaul.OreCategory.COAL, true, 32, roll);
            coastCoal += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.COAST_MARSH, RegionalResourceOverhaul.OreCategory.COAL, false, 32, roll);
        }

        // Highland Mountain produces >25x more iron than wild River Plains / Arid Steppe
        assertTrue(mountainIron >= 140);
        assertTrue(plainsIron <= 10);
        assertTrue(aridIron <= 10);

        // Arid Steppe monopolizes rich gold veins while wild River Plains yields zero gold
        assertTrue(aridGold >= 140);
        assertEquals(0, plainsGold);

        // Highland Mountain coking-coal veins vastly outproduce Coast Marsh shale
        assertTrue(mountainCoal >= 145);
        assertTrue(coastCoal <= 10);

        // Deep precious gems fail >90% outside deep chartered pits
        int wildShallowGem = 0, deepMountainPitGem = 0;
        for (int roll = 0; roll < 100; roll++) {
            wildShallowGem += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.RIVER_PLAINS, RegionalResourceOverhaul.OreCategory.PRECIOUS_GEM, false, 5, roll);
            deepMountainPitGem += RegionalResourceOverhaul.computeGeologicalYield(
                    ProximityControl.Zone.HIGHLAND_MOUNTAIN, RegionalResourceOverhaul.OreCategory.PRECIOUS_GEM, true, -32, roll);
        }
        assertTrue(wildShallowGem <= 10);
        assertTrue(deepMountainPitGem >= 70);
    }

    @Test void aridOasisIrrigationForestryAndWarhorseBreedingEnforceBiomeConstraints() {
        // Abolishes vanilla 1-water-block desert farming: Arid Steppe requires >= 12 water blocks (true oasis/river)
        assertFalse(RegionalResourceOverhaul.isAridCropIrrigated(ProximityControl.Zone.ARID_STEPPE, 1));
        assertFalse(RegionalResourceOverhaul.isAridCropIrrigated(ProximityControl.Zone.ARID_STEPPE, 8));
        assertTrue(RegionalResourceOverhaul.isAridCropIrrigated(ProximityControl.Zone.ARID_STEPPE, 12));
        assertTrue(RegionalResourceOverhaul.isAridCropIrrigated(ProximityControl.Zone.RIVER_PLAINS, 1));

        // Harsh stony/arid soil causes frequent grain failure compared to fertile River Plains
        int plainsSuccess = 0, aridSuccess = 0, mountainSuccess = 0;
        for (int r = 0; r < 100; r++) {
            if (AgrarianClimate.survivesHarshSoilHarvest(ProximityControl.Zone.RIVER_PLAINS, r)) plainsSuccess++;
            if (AgrarianClimate.survivesHarshSoilHarvest(ProximityControl.Zone.ARID_STEPPE, r)) aridSuccess++;
            if (AgrarianClimate.survivesHarshSoilHarvest(ProximityControl.Zone.HIGHLAND_MOUNTAIN, r)) mountainSuccess++;
        }
        assertEquals(100, plainsSuccess);
        assertTrue(aridSuccess <= 25);
        assertTrue(mountainSuccess <= 40);

        // Woodland always yields structural logs while Arid scrub trees yield sticks 85% of the time
        int woodlandLogs = 0, aridLogs = 0;
        int steppeHorses = 0, marshHorses = 0;
        for (int r = 0; r < 100; r++) {
            if (RegionalResourceOverhaul.yieldsStructuralLogOnFell(ProximityControl.Zone.WOODLAND, r)) woodlandLogs++;
            if (RegionalResourceOverhaul.yieldsStructuralLogOnFell(ProximityControl.Zone.ARID_STEPPE, r)) aridLogs++;
            if (RegionalResourceOverhaul.canBreedWarhorseInZone(ProximityControl.Zone.ARID_STEPPE, r)) steppeHorses++;
            if (RegionalResourceOverhaul.canBreedWarhorseInZone(ProximityControl.Zone.COAST_MARSH, r)) marshHorses++;
        }
        assertEquals(100, woodlandLogs);
        assertEquals(15, aridLogs);
        assertEquals(100, steppeHorses);
        assertEquals(15, marshHorses);
    }

    @Test void interRealmTradeChartersBoostMarketAccessWhileEmbargoesBlockTradeAndCreatePremiums() throws Exception {
        try (var s = new RealmStore(tmp.resolve("trade.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            s.update("UPDATE title SET lawful=?,seal=? WHERE id='march'", MOUNTAIN_DUKE, MOUNTAIN_DUKE);
            s.update("UPDATE title SET lawful=?,seal=? WHERE id='abbey'", PLAINS_COUNT, PLAINS_COUNT);

            var res = new RegionalResourceOverhaul(s, null);
            var prox = new ProximityControl(s, null);
            prox.resources = res;

            // Cross-biome scarcity premiums reward moving Highland Coking Coal to Plains and Plains Flax to Mountains
            prox.setZoneForChunk(10, 10, ProximityControl.Zone.RIVER_PLAINS);
            prox.setZoneForChunk(20, 20, ProximityControl.Zone.HIGHLAND_MOUNTAIN);
            assertTrue(prox.recommendedPricePercent("冶金焦煤", 10, 10) >= 170);
            assertTrue(prox.recommendedPricePercent("海贝灰浆", 20, 20) >= 180);
            assertTrue(prox.recommendedPricePercent("小麦", 20, 20) >= 170);

            // Propose & ratify an Inter-Realm Trade Charter (Highland Coking Coal <-> River Plains Wheat)
            int baseAccess = prox.marketAccess(1, 0);
            int cid = res.proposeTradeCharter("march", "abbey", MOUNTAIN_DUKE, "冶金焦煤", 16, "小麦", 32, 1);
            assertEquals(0, res.activeTradeCharterCount("march"));
            res.ratifyTradeCharter(cid, PLAINS_COUNT);
            assertEquals(1, res.activeTradeCharterCount("march"));
            assertEquals(6, res.tradeCharterMarketBonus("march"));
            assertTrue(prox.marketAccess(1, 0) >= baseAccess);

            // Declaring a Trade Embargo suspends active charters and marks target actors embargoed
            res.declareEmbargo("march", "abbey", MOUNTAIN_DUKE, "禁运高地精铁与焦煤", 2);
            assertTrue(res.isEmbargoed("march", "abbey"));
            assertTrue(res.isEmbargoed("march", PLAINS_COUNT));
            assertEquals(0, res.activeTradeCharterCount("march"));
            assertThrows(IllegalArgumentException.class,
                    () -> res.proposeTradeCharter("abbey", "march", PLAINS_COUNT, "亚麻弦索", 16, "铁锭", 16, 2));
        }
    }
}
