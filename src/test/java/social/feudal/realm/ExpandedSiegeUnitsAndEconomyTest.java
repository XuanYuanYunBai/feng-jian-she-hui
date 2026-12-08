package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ExpandedSiegeUnitsAndEconomyTest {
    @TempDir Path tmp;
    private static final String EMPEROR = "00000000-0000-0000-0000-000000000601";
    private static final String HIGHLAND_DUKE = "00000000-0000-0000-0000-000000000602";
    private static final String STEPPE_COUNT = "00000000-0000-0000-0000-000000000603";
    private static final String MERCHANT = "00000000-0000-0000-0000-000000000604";

    @Test void nineUnitClassesHaveDistinctTacticalCountersRegionalSustainmentAndGridHealing() throws Exception {
        assertEquals(9, RetinueWarfare.UnitClass.values().length);

        // 1. Handgonner punches through braced Shieldwall & heavy armor, while Pavise Halberdier resists missiles!
        double handgonneVsKnight = RetinueWarfare.computeTacticalDamage(
                RetinueWarfare.UnitClass.HANDGONNER, RetinueWarfare.UnitClass.MOUNTED_KNIGHT,
                true, true, false, false);
        double crossbowVsPavise = RetinueWarfare.computeTacticalDamage(
                RetinueWarfare.UnitClass.CROSSBOWMAN, RetinueWarfare.UnitClass.PAVISE_HALBERDIER,
                false, true, false, false);
        double crossbowVsSpear = RetinueWarfare.computeTacticalDamage(
                RetinueWarfare.UnitClass.CROSSBOWMAN, RetinueWarfare.UnitClass.SPEARMAN,
                false, true, false, false);
        assertTrue(handgonneVsKnight >= 14.0, "Handgonner armor-piercing volley must devastate heavy knights");
        assertTrue(crossbowVsPavise < crossbowVsSpear * 0.5, "Pavise Halberdier must block 55% of crossbow bolt damage");

        // 2. O(1) SpatialBattleGrid wounded-ally triage lookup for Field Medics
        var grid = new RetinueWarfare.SpatialBattleGrid<Integer>(); // payload = current HP
        grid.insert(1, EMPEROR, 100.0, 64.0, 100.0, 26); // Medic itself (full HP)
        grid.insert(2, EMPEROR, 103.0, 64.0, 101.0, 28); // Healthy ally (28 HP)
        grid.insert(3, EMPEROR, 105.0, 64.0, 102.0, 12); // Wounded ally (12 HP)
        grid.insert(4, STEPPE_COUNT, 101.0, 64.0, 100.0, 5); // Wounded enemy (must NOT heal!)

        var patient = grid.findNearestWoundedAlly(100.0, 64.0, 100.0, 1, EMPEROR, 8.5, hp -> hp < 20);
        assertNotNull(patient);
        assertEquals(3, patient.id());

        // 3. Cross-regional sustainment for Handgonner (needs BOTH Steel + Saltpeter) & Field Medic (needs Infirmary/Salve)
        try (var s = new RealmStore(tmp.resolve("nine_units.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='march'", HIGHLAND_DUKE, HIGHLAND_DUKE);
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='abbey'", STEPPE_COUNT, STEPPE_COUNT);

            var prox = new ProximityControl(s, null);
            var res = new RegionalResourceOverhaul(s, null);
            var fs = new FlexibleStructures(s, null);

            prox.setZoneForChunk(64, 0, ProximityControl.Zone.HIGHLAND_MOUNTAIN); // Has Steel, lacks Saltpeter!
            prox.setZoneForChunk(128, 0, ProximityControl.Zone.ARID_STEPPE);      // Has Saltpeter & Horses, lacks Steel & Flax!

            assertFalse(fs.evaluateUnitSustainment(HIGHLAND_DUKE, null, RetinueWarfare.UnitClass.HANDGONNER).canRecruit(),
                    "Highland lord without Saltpeter import or Tier-II Foundry cannot sustain Handgonners");
            assertFalse(fs.evaluateUnitSustainment(HIGHLAND_DUKE, null, RetinueWarfare.UnitClass.FIELD_MEDIC).canRecruit(),
                    "Secular march without Monastic Infirmary cannot sustain Field Medics");

            // Highland lord ratifies Saltpeter trade charter from Arid Steppe & builds a Monastic Infirmary!
            int cid = res.proposeTradeCharter("abbey", "march", STEPPE_COUNT, "助熔硝石", 10, "精锻钢锭", 6, 1);
            res.ratifyTradeCharter(cid, HIGHLAND_DUKE);
            var infirmaryScan = new FlexibleStructures.FeatureScan(true, 12, 4, 0, 1, 0, 0, 0, 2, 0, 0, 4, 1, 2, 2, 1, 8);
            fs.registerStructure(HIGHLAND_DUKE, FlexibleStructures.StructureKind.MONASTIC_INFIRMARY,
                    null, "march", 64 * 16 + 2, 65, 2, infirmaryScan);

            assertTrue(fs.evaluateUnitSustainment(HIGHLAND_DUKE, null, RetinueWarfare.UnitClass.HANDGONNER).canRecruit());
            assertTrue(fs.evaluateUnitSustainment(HIGHLAND_DUKE, null, RetinueWarfare.UnitClass.FIELD_MEDIC).canRecruit());
        }
    }

    @Test void sevenSiegeEnginesTieredWorkshopsDevelopmentAndBillsOfExchangeOperateCleanly() throws Exception {
        // 1. Siege Bombard, Torsion Ballista, Sapping Petard & Handgonne damage math
        assertEquals(185, SiegeFortifications.bombardGateDamage(true, true));
        assertEquals(145, SiegeFortifications.bombardGateDamage(false, true));
        assertEquals(22, SiegeFortifications.ballistaBoltDamage(true));
        assertEquals(160, SiegeFortifications.petardGateDamage(true));
        assertTrue(MedievalArmory.computeHandgonneDamage(16.0) > 20.0);

        // 2. Tier I -> Tier II -> Tier III Flexible Workshop Evaluation
        var tier1Foundry = new FlexibleStructures.FeatureScan(true, 10, 0, 0, 1, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 1, 8);
        var tier2Foundry = new FlexibleStructures.FeatureScan(true, 16, 4, 0, 1, 2, 1, 0, 0, 1, 1, 0, 0, 0, 0, 2, 18);
        var tier3Foundry = new FlexibleStructures.FeatureScan(true, 22, 6, 0, 2, 3, 2, 0, 2, 2, 1, 4, 0, 0, 3, 3, 32);

        assertEquals(FlexibleStructures.WorkshopTier.TIER_1_ARTISAN,
                FlexibleStructures.evaluateWorkshopTier(FlexibleStructures.StructureKind.STEEL_FOUNDRY, tier1Foundry, false));
        assertEquals(FlexibleStructures.WorkshopTier.TIER_2_GUILD,
                FlexibleStructures.evaluateWorkshopTier(FlexibleStructures.StructureKind.STEEL_FOUNDRY, tier2Foundry, false));
        assertEquals(FlexibleStructures.WorkshopTier.TIER_2_GUILD,
                FlexibleStructures.evaluateWorkshopTier(FlexibleStructures.StructureKind.STEEL_FOUNDRY, tier3Foundry, false),
                "Without Guildhall or high Chunk Development, Tier-III architecture caps at Tier-II");
        assertEquals(FlexibleStructures.WorkshopTier.TIER_3_ROYAL_CHARTER,
                FlexibleStructures.evaluateWorkshopTier(FlexibleStructures.StructureKind.STEEL_FOUNDRY, tier3Foundry, true),
                "With Municipal Guildhall charter, monumental workshop reaches Tier-III Royal Manufactory!");

        // 3. Chunk Development (1-30), Civic Public Works & 100%-Reserve-Backed Bills of Exchange (Wechselbrief)
        try (var s = new RealmStore(tmp.resolve("deep_economy.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            var econ = new EconomicInfrastructure(s, null);
            var prox = new ProximityControl(s, null);
            prox.economy = econ;
            var ledger = new FiscalLedger(s, 1);
            ledger.economy = econ;

            // Civic Work Audit
            var validGuildhall = new EconomicInfrastructure.CivicScan(16, 4, 0, 4, 2, 6, 0, 2, 16, 1, 5, 0, 1);
            assertNull(EconomicInfrastructure.auditCivicWork(EconomicInfrastructure.CivicWorkKind.MUNICIPAL_GUILDHALL, validGuildhall));

            // Raise capital chunk (0, 0) development to base 11 + Municipal Guildhall (+2) = Effective Dev 13 -> +36% tax yield!
            s.update("INSERT INTO chunk_development VALUES(0,0,11,1)");
            s.update("INSERT INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES('MUNICIPAL_GUILDHALL','crown',?,4,65,4,0,0)", EMPEROR);
            assertEquals(13, econ.effectiveDevelopmentAt(0, 0));
            assertEquals(136, EconomicInfrastructure.taxYieldMultiplierPercent(13));

            ledger.begin(1);
            // Town depot at (0, 0) has base yield 16 -> 16 * 136 / 100 = 21!
            assertEquals(21, ledger.account("town", 1).due());

            // Postal Relay reduces proximity step loss to 1 across frontier highway
            int wildProx = prox.chunkProximity("crown", 4, 0);
            s.update("INSERT INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES('POSTAL_RELAY','crown',?,20,65,4,1,0)", EMPEROR);
            s.update("INSERT INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES('POSTAL_RELAY','crown',?,36,65,4,2,0)", EMPEROR);
            s.update("INSERT INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES('POSTAL_RELAY','crown',?,52,65,4,3,0)", EMPEROR);
            int relayProx = prox.chunkProximity("crown", 4, 0);
            assertTrue(relayProx > wildProx + 25, "Postal Relay stations must dramatically extend capital proximity");

            // Zero-Inflation Physical Bill of Exchange (Wechselbrief): 100% escrowed backing & strict single redemption
            int billId = econ.createBackedBillRecord(MERCHANT, 240, 1);
            int redeemedSilver = econ.settleBackedBillRecord(billId, EMPEROR);
            assertEquals(240, redeemedSilver);
            assertThrows(IllegalArgumentException.class, () -> econ.settleBackedBillRecord(billId, EMPEROR),
                    "Double-redemption of a settled Bill of Exchange must be strictly rejected!");
        }
    }
}
