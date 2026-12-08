package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FlexibleStructuresMapAndChancelleryTest {
    @TempDir Path tmp;
    private static final String EMPEROR = "00000000-0000-0000-0000-000000000401";
    private static final String MOUNTAIN_LORD = "00000000-0000-0000-0000-000000000402";
    private static final String STEPPE_LORD = "00000000-0000-0000-0000-000000000403";
    private static final String SUB_BARON = "00000000-0000-0000-0000-000000000404";

    @Test void flexibleStructuresValidateEnvelopeFeaturesAndGovernRegionalMilitarySustainment() throws Exception {
        // 1. Flexible 7x7x5 Feature-Envelope Validation (zero rigid coordinate requirements)
        var incompleteStable = new FlexibleStructures.FeatureScan(true, 4, 8, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        var failAudit = FlexibleStructures.auditFeatures(FlexibleStructures.StructureKind.CAVALRY_STABLE, incompleteStable);
        assertFalse(failAudit.valid());
        assertTrue(failAudit.diagnostic().contains("干草块"));

        var validStable = new FlexibleStructures.FeatureScan(true, 6, 8, 4, 1, 0, 0, 0, 0, 0, 0, 4, 0, 0, 0, 0, 0);
        assertTrue(FlexibleStructures.auditFeatures(FlexibleStructures.StructureKind.CAVALRY_STABLE, validStable).valid());

        var validFoundry = new FlexibleStructures.FeatureScan(true, 12, 0, 0, 1, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 1, 10);
        assertTrue(FlexibleStructures.auditFeatures(FlexibleStructures.StructureKind.STEEL_FOUNDRY, validFoundry).valid());

        // 2. Differentiated Regional Military Sustainment ("有马的地方才能有骑兵")
        try (var s = new RealmStore(tmp.resolve("sustainment.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='march'", MOUNTAIN_LORD, MOUNTAIN_LORD);
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='abbey'", STEPPE_LORD, STEPPE_LORD);

            var prox = new ProximityControl(s, null);
            var res = new RegionalResourceOverhaul(s, null);
            var rw = new RetinueWarfare(s, null);
            var fs = new FlexibleStructures(s, null);

            // Assign 'march' seat (64, 0) to HIGHLAND_MOUNTAIN (no horses, rich steel!)
            // Assign 'abbey' seat (128, 0) to ARID_STEPPE (native warhorses, no steel or flax!)
            prox.setZoneForChunk(64, 0, ProximityControl.Zone.HIGHLAND_MOUNTAIN);
            prox.setZoneForChunk(128, 0, ProximityControl.Zone.ARID_STEPPE);

            // Highland Mountain Lord CANNOT recruit Mounted Knights initially, while Steppe Lord CAN!
            var mountainCav = fs.evaluateUnitSustainment(MOUNTAIN_LORD, null, RetinueWarfare.UnitClass.MOUNTED_KNIGHT);
            var steppeCav = fs.evaluateUnitSustainment(STEPPE_LORD, null, RetinueWarfare.UnitClass.MOUNTED_KNIGHT);
            assertFalse(mountainCav.canRecruit());
            assertEquals(0.60, mountainCav.combatMultiplier(), 0.01);
            assertTrue(steppeCav.canRecruit());
            assertTrue(steppeCav.combatMultiplier() >= 1.0);

            // Conversely, Highland Mountain Lord naturally sustains heavy Steel Landsknechts!
            assertTrue(fs.evaluateUnitSustainment(MOUNTAIN_LORD, null, RetinueWarfare.UnitClass.LANDSKNECHT).canRecruit());

            // Highland Lord builds a flexible Cavalry Stable AND ratifies a Trade Charter importing Warhorse Tack from Steppe Lord!
            fs.registerStructure(MOUNTAIN_LORD, FlexibleStructures.StructureKind.CAVALRY_STABLE,
                    null, "march", 64 * 16 + 4, 65, 4, validStable);
            int charterId = res.proposeTradeCharter("abbey", "march", STEPPE_LORD, "披甲鞍辔", 8, "精锻钢锭", 8, 1);
            res.ratifyTradeCharter(charterId, MOUNTAIN_LORD);

            // Now Highland Lord CAN field and sustain Mounted Knights via Stable + Horse-Gear Trade!
            var unlockedCav = fs.evaluateUnitSustainment(MOUNTAIN_LORD, null, RetinueWarfare.UnitClass.MOUNTED_KNIGHT);
            assertTrue(unlockedCav.canRecruit());
            assertTrue(unlockedCav.combatMultiplier() >= 1.05);
        }
    }

    @Test void nestedFeudalMapDistinguishesOuterRealmsInnerSubFiefsManorsAndZocWhileChancelleryAvoidsMicro() throws Exception {
        // Verify all PoliticalMap canvas headers strictly comply with MapLegend.FONT bitmap glyph table!
        for (var layer : PoliticalMap.MapLayer.values()) {
            assertTrue(MapLegend.FONT.isValid(layer.canvasHeader), "Invalid bitmap glyph in " + layer.canvasHeader);
        }
        for (String zoomCaption : java.util.List.of("65 x 65 区块", "25 x 25 区块", "13 x 13 区块")) {
            assertTrue(MapLegend.FONT.isValid(zoomCaption), "Invalid bitmap glyph in " + zoomCaption);
        }

        try (var s = new RealmStore(tmp.resolve("nested_map.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            // Create a nested sub-fief barony ('eastbaron') inside 'riverhome' Duchy (which itself is under 'crown'!)
            // 'riverhome' occupies (-50..-47, -2..1)
            s.update("INSERT INTO title VALUES('eastbaron','东谷男爵领','男爵','riverhome','采邑',?,?,-49,0)", SUB_BARON, SUB_BARON);
            s.update("INSERT INTO affiliation VALUES('eastbaron','riverhome')");
            s.update("UPDATE land SET title='eastbaron' WHERE x=-49 AND z=0");

            // Place a private manor ('ironyard') & ZOC fortification inside (-49, 0)
            var reg = new SettlementRegister(s);
            int bx = -49 * 16 + 8, bz = 8;
            reg.estate(new SettlementRegister.Manor("ironyard", "铁壁庄", SUB_BARON, bx, 64, bz,
                    FirstHolding.yard(bx, bz), 120, 1, true), 150);

            var cw = new CampaignWarfare(s, null);
            cw.upgradeChunkFortification(-49, 0, 3, true); // 30 + 12 = 42 >= 40 -> Projects 3x3 ZOC!

            var map = new PoliticalMap(s, null);
            assertEquals(0, map.computeFeudalDepth("crown"));
            assertEquals(1, map.computeFeudalDepth("riverhome"));
            assertEquals(2, map.computeFeudalDepth("eastbaron"));

            String chain = map.describeNestedChainAt(-49, 0);
            assertTrue(chain.contains("河湾公国"));
            assertTrue(chain.contains("东谷男爵领"));
            assertTrue(chain.contains("私庄·铁壁庄"));

            var sampleSubFief = map.sampleChunk(-49, 0);
            assertEquals("eastbaron", sampleSubFief.titleId());
            assertEquals("riverhome", sampleSubFief.rootPolity());
            // East neighbor (-48, 0) belongs to parent duchy 'riverhome' -> SUBFIEF_NESTED inner dashed border!
            assertEquals(PoliticalMap.BorderKind.SUBFIEF_NESTED, sampleSubFief.eastBorder());
            assertTrue(sampleSubFief.hasManor());
            assertTrue(sampleSubFief.zocFort());

            // Neighboring chunk (-48, 0) sits inside (-49, 0)'s 3x3 ZOC halo, and its east border (-47, 0 -> -46, 0 wilderness) is SOVEREIGN_OUTER!
            var sampleParent = map.sampleChunk(-48, 0);
            assertTrue(sampleParent.inZocHalo());
            var sampleOuterEdge = map.sampleChunk(-47, 0);
            assertEquals(PoliticalMap.BorderKind.SOVEREIGN_OUTER, sampleOuterEdge.eastBorder());

            // 3. Domain Chancellery: Macro Edict Focus + Automated Stewardship + Contextual Court Petition
            var prox = new ProximityControl(s, null);
            var estates = new EstatesLedger(s, null);
            var bureau = new ImperialBureaucracy(s, null);
            var chancellery = new DomainChancellery(s, null);

            int baseAccess = prox.marketAccess(-48, 0);
            chancellery.enactFocus("riverhome", EMPEROR, DomainChancellery.EdictFocus.HANDELSBLUTE, 1);
            assertTrue(prox.marketAccess(-48, 0) >= baseAccess + 10);

            // Heeresreform focus adds +10 Fortification Score to domain chunks
            int fortBefore = cw.evaluateSectorDefense(-48, 0).totalScore();
            chancellery.enactFocus("riverhome", EMPEROR, DomainChancellery.EdictFocus.HEERESREFORM, 1);
            assertEquals(fortBefore + 10, cw.evaluateSectorDefense(-48, 0).totalScore());

            // Automated Stewardship cleans up post-war devastation under Landesausbau without per-chunk clicking
            cw.inflictDevastation(-48, 0, 20);
            chancellery.enactFocus("riverhome", EMPEROR, DomainChancellery.EdictFocus.LANDESAUSBAU, 2);
            var digest = chancellery.runAutomatedStewardshipAudit("riverhome", 2);
            assertEquals(1, digest.subFiefCount());
            assertTrue(cw.chunkDevastation(-48, 0) < 20);

            // Contextual Seasonal Petition & Constitutional Verdict
            var pet = chancellery.ensureSeasonalPetition("riverhome", 2);
            assertEquals("待裁断", pet.status());
            String verdict = chancellery.ruleOnPetition(pet.id(), EMPEROR, true);
            assertNotNull(verdict);
            assertEquals("已裁断", chancellery.ensureSeasonalPetition("riverhome", 2).status());
        }
    }
}
