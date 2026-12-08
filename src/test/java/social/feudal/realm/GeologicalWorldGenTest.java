package social.feudal.realm;

import java.nio.file.Path;
import java.util.EnumSet;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class GeologicalWorldGenTest {
    @TempDir Path tmp;
    private static final String EMPEROR = "00000000-0000-0000-0000-000000000501";

    @Test void multiOctaveGeologySpansBarrenToMotherlodeAndStripsNonNativeVanillaOres() {
        long seed = 987654321L;
        var seenMineralTiers = EnumSet.noneOf(GeologicalWorldGen.RichnessTier.class);
        var seenSoilTiers = EnumSet.noneOf(GeologicalWorldGen.RichnessTier.class);

        int highlandRichCount = 0;
        int plainsRichMetalCount = 0;
        int plainsFertileCount = 0;
        int aridFertileCount = 0;

        for (int cx = -40; cx <= 40; cx += 2) {
            for (int cz = -40; cz <= 40; cz += 2) {
                var hMin = GeologicalWorldGen.computeMineralTier(seed, cx, cz, ProximityControl.Zone.HIGHLAND_MOUNTAIN);
                var pMin = GeologicalWorldGen.computeMineralTier(seed, cx, cz, ProximityControl.Zone.RIVER_PLAINS);
                var pSoil = GeologicalWorldGen.computeSoilTier(seed, cx, cz, ProximityControl.Zone.RIVER_PLAINS);
                var aSoil = GeologicalWorldGen.computeSoilTier(seed, cx, cz, ProximityControl.Zone.ARID_STEPPE);

                seenMineralTiers.add(hMin);
                seenMineralTiers.add(pMin);
                seenSoilTiers.add(pSoil);
                seenSoilTiers.add(aSoil);

                if (hMin.ordinal() >= GeologicalWorldGen.RichnessTier.ABUNDANT.ordinal()) highlandRichCount++;
                if (pMin.ordinal() >= GeologicalWorldGen.RichnessTier.ABUNDANT.ordinal()) plainsRichMetalCount++;
                if (pSoil.ordinal() >= GeologicalWorldGen.RichnessTier.ABUNDANT.ordinal()) plainsFertileCount++;
                if (aSoil.ordinal() >= GeologicalWorldGen.RichnessTier.ABUNDANT.ordinal()) aridFertileCount++;
            }
        }

        // All 5 tiers from BARREN to MOTHERLODE must naturally emerge across the world!
        assertEquals(5, seenMineralTiers.size(), "All 5 mineral richness tiers must occur");
        assertEquals(5, seenSoilTiers.size(), "All 5 soil richness tiers must occur");
        assertTrue(highlandRichCount > plainsRichMetalCount * 2,
                "Highland Mountains must generate substantially more rich mineral lodes than alluvial River Plains");
        assertTrue(plainsFertileCount > aridFertileCount * 3,
                "River Plains must generate substantially more fertile soil basins than Arid Steppe");

        // Physical Vanilla Ore Stripping rules:
        // 1. Non-native River Plains iron/gold is stripped ~90%-98% into host rock
        int strippedPlainsIron = 0;
        int strippedHighlandMotherlodeIron = 0;
        int strippedHighlandBarrenIron = 0;
        for (int roll = 0; roll < 100; roll++) {
            if (GeologicalWorldGen.shouldStripVanillaOre(
                    ProximityControl.Zone.RIVER_PLAINS, GeologicalWorldGen.RichnessTier.STANDARD, Material.IRON_ORE, roll)) {
                strippedPlainsIron++;
            }
            if (GeologicalWorldGen.shouldStripVanillaOre(
                    ProximityControl.Zone.HIGHLAND_MOUNTAIN, GeologicalWorldGen.RichnessTier.MOTHERLODE, Material.DEEPSLATE_IRON_ORE, roll)) {
                strippedHighlandMotherlodeIron++;
            }
            if (GeologicalWorldGen.shouldStripVanillaOre(
                    ProximityControl.Zone.HIGHLAND_MOUNTAIN, GeologicalWorldGen.RichnessTier.BARREN, Material.IRON_ORE, roll)) {
                strippedHighlandBarrenIron++;
            }
        }
        assertEquals(90, strippedPlainsIron);
        assertEquals(0, strippedHighlandMotherlodeIron);
        assertEquals(78, strippedHighlandBarrenIron);

        // Richness scaling on mined yield: Motherlode yields 3-4x on 2x base, Barren yields 0-1x
        assertEquals(4, GeologicalWorldGen.scaleMinedYield(2, GeologicalWorldGen.RichnessTier.MOTHERLODE, 10));
        assertEquals(0, GeologicalWorldGen.scaleMinedYield(2, GeologicalWorldGen.RichnessTier.BARREN, 10));
    }

    @Test void prospectingPersistsGeologyAndSoilRichnessBoundsFertilityWithAqueductUpgrade() throws Exception {
        try (var s = new RealmStore(tmp.resolve("geology_fertility.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            var geo = new GeologicalWorldGen(s, null);
            var eco = new FiniteEcology(s, null);
            var econ = new EconomicInfrastructure(s, null);

            // Initially unprospected
            var initial = geo.profileAt(5, 5);
            assertFalse(initial.prospected());
            var prospected = geo.prospectChunk(EMPEROR, 5, 5);
            assertTrue(prospected.prospected());

            // Verify BARREN chunk caps soil fertility at 50%, while MOTHERLODE chunk reaches 130%!
            geo.setOverrideTiersForChunk(10, 10, ProximityControl.Zone.ARID_STEPPE,
                    GeologicalWorldGen.RichnessTier.ABUNDANT, GeologicalWorldGen.RichnessTier.BARREN);
            geo.setOverrideTiersForChunk(20, 20, ProximityControl.Zone.RIVER_PLAINS,
                    GeologicalWorldGen.RichnessTier.SPARSE, GeologicalWorldGen.RichnessTier.MOTHERLODE);

            assertEquals(50, eco.maxFertilityCap(10, 10));
            assertEquals(50, eco.fertility(10, 10));
            assertEquals(50, eco.applyCompost(10, 10, 1), "Barren soil without aqueduct cannot exceed 50% fertility");

            assertEquals(130, eco.maxFertilityCap(20, 20));
            assertEquals(115, eco.applyCompost(20, 20, 1));
            assertEquals(130, eco.applyCompost(20, 20, 1), "Motherlode chernozem soil reaches 130% fertility!");

            // Construct a Stone Irrigation Aqueduct at (10, 10) -> boosts (10, 10) AND neighbor (11, 10) fertility cap +15%!
            assertTrue(EconomicInfrastructure.isValidAqueductSegment(4, 10, true));
            s.update("INSERT INTO chunk_aqueduct VALUES(10,10,160,64,160,?,1)", EMPEROR);
            assertTrue(econ.isChunkAqueductIrrigated(10, 10));
            assertTrue(econ.isChunkAqueductIrrigated(11, 10));
            assertFalse(econ.isChunkAqueductIrrigated(13, 10));

            assertEquals(65, eco.maxFertilityCap(10, 10), "Stone Aqueduct raises Barren desert soil ceiling from 50% to 65%!");
            assertTrue(AgrarianClimate.survivesHarshSoilHarvest(ProximityControl.Zone.ARID_STEPPE, 65, true));
            assertFalse(AgrarianClimate.survivesHarshSoilHarvest(ProximityControl.Zone.ARID_STEPPE, 65, false));
        }
    }
}
