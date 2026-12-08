package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CampaignAndMassBattleTest {
    @TempDir Path tmp;
    private static final String EMPEROR = "00000000-0000-0000-0000-000000000201";
    private static final String ATTACKER = "00000000-0000-0000-0000-000000000202";
    private static final String DEFENDER = "00000000-0000-0000-0000-000000000203";

    @Test void fortificationZocBlocksBypassAndFieldSiegeCampsGovernSupplyLinesAndPeaceTreaties() throws Exception {
        try (var s = new RealmStore(tmp.resolve("campaign.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            // Set up two sovereign/autonomous warring polities: 'att' at (10..11, 10) and 'def' at (12..14, 10)
            s.update("INSERT INTO title VALUES('att','北境边侯国','边侯',NULL,'采邑',?,?,10,10)", ATTACKER, ATTACKER);
            s.update("INSERT INTO title VALUES('def','东谷伯爵领','伯爵',NULL,'采邑',?,?,14,10)", DEFENDER, DEFENDER);
            for (int x = 10; x <= 11; x++) s.update("INSERT OR REPLACE INTO land VALUES(?,10,'att')", x);
            for (int x = 12; x <= 14; x++) s.update("INSERT OR REPLACE INTO land VALUES(?,10,'def')", x);

            var res = new RegionalResourceOverhaul(s, null);
            var siege = new SiegeFortifications(s, null);
            var climate = new AgrarianClimate(s, null);
            var retinues = new RetinueWarfare(s, null);
            var prox = new ProximityControl(s, null);
            var cw = new CampaignWarfare(s, null);
            prox.campaigns = cw;

            // Defender embargoes Attacker -> grants lawful TRADE_UNLOCK (Handelsfehde) Casus Belli!
            res.declareEmbargo("def", "att", DEFENDER, "封锁商路", 1);
            int warId = cw.declareCampaign("att", "def", ATTACKER, CampaignWarfare.CasusBelli.TRADE_UNLOCK, 1);
            assertTrue(warId > 0);
            assertTrue(retinues.areAtActiveWar(ATTACKER, DEFENDER));

            // Defender builds a Fortified Border Stronghold at border chunk (12, 10):
            // Intact Iron Portcullis Gate (+35) + Tier-2 Shell-Lime-Mortar Curtain Wall (+32) = 67 (>= 40 ZOC!)
            s.update("""
                INSERT INTO fort_gate(polity,wx,wy,wz,min_c,max_c,bottom,top,fixed_coord,along_x,iron_grade,hp,max_hp,lowered)
                VALUES('def', 196, 65, 164, 194, 197, 65, 67, 164, 1, 1, 240, 240, 1)""");
            cw.upgradeChunkFortification(12, 10, 2, true);
            var fortDef = cw.evaluateSectorDefense(12, 10);
            assertTrue(fortDef.totalScore() >= 60);
            assertTrue(fortDef.projectsZoc());

            // 1. ZOC Rule: Attacker CANNOT bypass border fortress (12, 10) to snipe unfortified interior chunk (13, 10)!
            assertTrue(cw.isProtectedByAdjacentZocFort(warId, "def", 13, 10));
            assertThrows(IllegalArgumentException.class, () -> cw.occupySector(warId, "att", 13, 10, 1));

            // 2. Gate Rule: Attacker CANNOT occupy (12, 10) while its portcullis gate stands intact (hp > 0)!
            assertThrows(IllegalArgumentException.class, () -> cw.occupySector(warId, "att", 12, 10, 1));

            // 3. Siege engines breach the gate at (12, 10) -> hp = 0 -> attacker captures (12, 10) (adjacent to homeland 11,10)!
            s.update("UPDATE fort_gate SET hp=0, lowered=0 WHERE polity='def'");
            cw.recordGateBreach("def", 12, 10);
            cw.occupySector(warId, "att", 12, 10, 1);
            assertTrue(cw.isChunkOccupiedInWar(warId, 12, 10));
            assertTrue(cw.chunkDevastation(12, 10) >= 30);

            // 4. Supply Line Rule: Deep isolated enemy chunk (25, 25) has NO supply line without a Field Siege Camp (Wagenburg)!
            s.update("INSERT OR REPLACE INTO land VALUES(25,25,'def')");
            assertFalse(cw.hasActiveSupplyLine(warId, "att", 25, 25));
            assertThrows(IllegalArgumentException.class, () -> cw.occupySector(warId, "att", 25, 25, 1));

            // Attacker erects a stocked Field Siege Camp (Wagenburg) at (24, 25) -> supply restored -> occupation succeeds!
            int campId = cw.establishSiegeCamp(warId, "att", 24 * 16 + 8, 65, 25 * 16 + 8, 36);
            assertTrue(cw.hasActiveSupplyLine(warId, "att", 25, 25));
            cw.occupySector(warId, "att", 25, 25, 1);

            // Defender raids & burns the Field Siege Camp -> supply severed & Defender recovers +12 Warscore!
            int scoreBeforeRaid = cw.getWar(warId).warscore();
            cw.destroySiegeCamp(campId, "def");
            assertFalse(cw.hasActiveSupplyLine(warId, "att", 25, 25));
            assertEquals(scoreBeforeRaid - 12, cw.getWar(warId).warscore());

            // 5. Post-war composite reconstruction restores devastated land
            int beforeRebuild = cw.chunkDevastation(12, 10);
            int afterRebuild = cw.reconstructDevastation(12, 10, 25);
            assertEquals(Math.max(0, beforeRebuild - 25), afterRebuild);

            // 6. Peace Treaty: ANNEX_BORDER transfers occupied non-capital border chunks & establishes 2-season truce!
            cw.adjustWarscore(warId, 50);
            res.liftAllEmbargoesBetween("att", "def"); // verify embargo clear API
            String outcome = cw.settlePeace(warId, CampaignWarfare.PeaceTerms.ANNEX_BORDER, ATTACKER, 1);
            assertTrue(outcome.contains("北境边侯国"));
            assertEquals("att", s.owner(12, 10));
            assertEquals("def", s.owner(14, 10)); // Defender's capital chunk is protected from border annexation
            assertTrue(cw.hasActiveTruce("att", "def", 2));
        }
    }

    @Test void spatialBattleGridHandlesFourHundredClashingEntitiesAndFormationsScaleWithConstruction() throws Exception {
        // 1. 400-Entity (200 vs 200) Spatial Hash Grid Pitched Battle Benchmark & Accuracy Verification
        var grid = new RetinueWarfare.SpatialBattleGrid<String>();
        for (int i = 0; i < 200; i++) {
            double ax = (i % 20) * 1.5;
            double az = (i / 20) * 1.6;
            grid.insert(i + 1, ATTACKER, ax, 64.0, az, "A#" + i);

            double dx = ax + 8.0; // Enemy line 8 blocks east
            double dz = az;
            grid.insert(1000 + i, DEFENDER, dx, 64.0, dz, "D#" + i);
        }

        long t0 = System.nanoTime();
        int matched = 0;
        for (int i = 0; i < 200; i++) {
            double ax = (i % 20) * 1.5;
            double az = (i / 20) * 1.6;
            var target = grid.findNearestHostile(ax, 64.0, az, i + 1, ATTACKER, 24.0,
                    (c1, c2) -> !c1.equals(c2));
            if (target != null && DEFENDER.equals(target.commanderId())) matched++;
        }
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertEquals(200, matched);
        assertTrue(elapsedMs < 80, "400-entity spatial hash targeting took only " + elapsedMs + "ms");

        // 2. Multi-Rank Geometric Formation Verification (Yaw = 0 -> facing +Z)
        // Front rank Spearmen stand ahead (+Z) of Rear rank Crossbowmen (-Z), while Mounted Knights guard the wide flanks (±X)!
        double[] pikeFront = RetinueWarfare.computeFormationOffset(
                RetinueWarfare.Order.HOLD_SHIELDWALL, RetinueWarfare.UnitClass.SPEARMAN, 0, 0.0);
        double[] crossbowRear = RetinueWarfare.computeFormationOffset(
                RetinueWarfare.Order.HOLD_SHIELDWALL, RetinueWarfare.UnitClass.CROSSBOWMAN, 0, 0.0);
        double[] cavalryWing = RetinueWarfare.computeFormationOffset(
                RetinueWarfare.Order.HOLD_SHIELDWALL, RetinueWarfare.UnitClass.MOUNTED_KNIGHT, 0, 0.0);

        assertTrue(pikeFront[1] > crossbowRear[1] + 3.0);
        assertTrue(Math.abs(cavalryWing[0]) >= 6.5);

        // 3. Construction-Coupled Wartime Manor Levy Quota (`Landsturm` & `maxFieldArmyCap`)
        assertEquals(0, RetinueWarfare.computeManorMilitiaQuota(200, false, 2, 90)); // No barracks -> 0 militia
        int modestManor = RetinueWarfare.computeManorMilitiaQuota(120, true, 0, 60);
        int fortifiedGranaryManor = RetinueWarfare.computeManorMilitiaQuota(320, true, 2, 95);
        assertTrue(fortifiedGranaryManor >= modestManor + 6);

        try (var s = new RealmStore(tmp.resolve("fieldcap.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            var reg = new SettlementRegister(s);
            reg.estate(new SettlementRegister.Manor("fortmanor", "铁壁庄", EMPEROR, 8, 64, 8,
                    FirstHolding.yard(8, 8), 280, 2, false), 300);
            var climate = new AgrarianClimate(s, null);
            var rw = new RetinueWarfare(s, null);
            int baseField = rw.maxFieldArmyCap(EMPEROR);
            s.update("UPDATE manor SET residents=280 WHERE id='fortmanor'");
            s.update("INSERT INTO barracks VALUES('fortmanor', 8, 64, 8)");
            s.update("INSERT INTO granary_cellar(manor,x,y,z,mortar_sealed) VALUES('fortmanor', 9, 58, 9, 1)");
            s.update("INSERT INTO granary_cellar(manor,x,y,z,mortar_sealed) VALUES('fortmanor', 10, 58, 9, 1)");
            int builtField = rw.maxFieldArmyCap(EMPEROR);
            assertTrue(builtField >= baseField + 8);
        }
    }
}
