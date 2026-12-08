package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TerritorializationAndHeerschildTest {
    @TempDir Path tmp;
    static final String EMPEROR = "00000000-0000-0000-0000-000000000010";
    static final String SETTLER = "00000000-0000-0000-0000-000000000011";
    static final String VASSAL_A = "00000000-0000-0000-0000-000000000012";
    static final String VASSAL_B = "00000000-0000-0000-0000-000000000013";

    @Test void twoLayerLandTenureAllowsColonizationManorsAndCreditsCustomaryGroundRent() throws Exception {
        try (var s = new RealmStore(tmp.resolve("tenure.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            var reg = new SettlementRegister(s);
            var terr = new ManorialTerritorialization(s, null);
            var fiscal = new FiscalLedger(s);
            fiscal.territorial = terr;

            // Chunk (2, 2) belongs to 'crown' (blocks 32..47). Closed by default -> settler blocked.
            var yard = FirstHolding.yard(36, 36);
            assertThrows(IllegalArgumentException.class, () -> reg.available(SETTLER, yard));

            // Sovereign opens Ostsiedlung / Colonization with 15% customary ground rent -> settler welcomed!
            terr.setColonizationPolicy(EMPEROR, "crown", true, 15);
            assertDoesNotThrow(() -> reg.available(SETTLER, yard));
            reg.estate(new SettlementRegister.Manor("settler_hof", "拓垦庄", SETTLER, 36, 64, 36, yard, 100, 0, true), 200);
            s.update("UPDATE manor SET residents=200 WHERE id='settler_hof'");
            assertEquals(SETTLER, reg.manor("settler_hof").owner());
            assertEquals("crown", s.owner(36 >> 4, 36 >> 4));
            assertEquals(15, terr.customaryGroundRentPercent("settler_hof"));

            // Tenant manor adds +6 wheat ground rent (200 pop @ 15% -> 2 * 15 / 5 = 6) to crown depot assessment!
            assertEquals(6, terr.tenantManorGroundRentYield("crown"));
            fiscal.begin(1);
            assertEquals(22, fiscal.account("town", 1).due());
        }
    }

    @Test void pioneerCoreCourtPillarRadianceAndFeudumOblatumFormProgressiveTerritorialization() throws Exception {
        try (var s = new RealmStore(tmp.resolve("progressive.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            var reg = new SettlementRegister(s);
            var terr = new ManorialTerritorialization(s, null);
            var prox = new ProximityControl(s, null);
            prox.territorial = terr;
            var contracts = new FeudalContracts(s, null);

            // Found an Allodial manor in wilderness chunk (20, 20) -> blocks 320..335
            var yard = FirstHolding.yard(328, 328);
            reg.estate(new SettlementRegister.Manor("wald", "林间自主庄", SETTLER, 328, 64, 328, yard, 100, 0, true), 200);
            s.update("UPDATE manor SET residents=200 WHERE id='wald'");

            // Stage 1: Immediate Pioneer Core (no 24h idle wait) + road on (21, 20) absorbed together!
            prox.recordRoadGrade(21, 20, ProximityControl.RoadGrade.PAVED);
            int claimed = terr.foundPioneerAllod(SETTLER, "wald", true);
            assertEquals(2, claimed);
            assertEquals("wald", s.owner(20, 20));
            assertEquals("wald", s.owner(21, 20));
            assertEquals("男爵", s.title("wald").rank());

            // Stage 2: Low-radiance wilderness chunk (22, 20) rejected until Court Pillar + Road project Landeshoheit!
            assertThrows(IllegalArgumentException.class, () -> terr.expandByRadiance(SETTLER, "wald", 22, 20));
            terr.registerCourtPillar(SETTLER, "wald", 21 * 16 + 4, 65, 20 * 16 + 4);
            assertTrue(terr.chunkRadiance("wald", 22, 20) >= 3);
            terr.expandByRadiance(SETTLER, "wald", 22, 20);
            assertEquals("wald", s.owner(22, 20));
            // Court Pillar grants +10% Control to neighboring chunk (21, 20)
            assertTrue(prox.chunkControl("wald", 21, 20) >= 95);

            // Stage 3: Feudum Oblatum — Allodial Baron offers domain to Emperor and receives Light Tax (50%) protection!
            terr.offerFeudumOblatum(SETTLER, "wald", "crown");
            assertEquals("crown", s.title("wald").parent());
            assertEquals(FeudalContracts.TaxTier.LOW, contracts.contract("wald").tax());
        }
    }

    @Test void sevenTierHeerschildSubinfeudationGesamthandAndLeihezwangEnforceHreFeudalLaw() throws Exception {
        try (var s = new RealmStore(tmp.resolve("heerschild.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            var fiscal = new FiscalLedger(s);
            var charters = new Charters(s);
            var succ = new Succession(s, charters, fiscal);
            var terr = new ManorialTerritorialization(s, null);
            var contracts = new FeudalContracts(s, null);

            // Full 6-depth Heerschild chain: Emperor (1) -> Margrave (3) -> Count (4) -> Baron (5) -> Knight (6)
            charters.grant(EMPEROR, "crown", "边侯", "nordmark", "北境边侯领", VASSAL_A, new Charters.Bounds(2, 0, 7, 5), false);
            charters.grant(VASSAL_A, "nordmark", "伯爵", "altmark", "老马克伯领", VASSAL_B, new Charters.Bounds(4, 0, 7, 5), false);
            charters.grant(VASSAL_B, "altmark", "男爵", "tangermuende", "唐格明德男爵领", SETTLER, new Charters.Bounds(5, 0, 7, 3), false);
            charters.grant(SETTLER, "tangermuende", "采邑骑士", "burgstall", "堡寨骑士采邑", "knight1", new Charters.Bounds(6, 0, 7, 1), false);
            assertEquals(6, Charters.heerschild(s.title("burgstall").rank()));
            // Terminal 6th shield knight cannot sub-enfeoff further; 7th shield Free City cannot grant knightly fiefs
            assertThrows(IllegalArgumentException.class, () ->
                    charters.grant("knight1", "burgstall", "采邑骑士", "sub", "越级", "k2", new Charters.Bounds(7, 0, 7, 0), false));
            charters.patent(EMPEROR, "crown", "自由市", "luebeck", "吕贝克自由市", "mayor", new Charters.Bounds(-7, -7, -6, -6), "汉萨自由特许");
            assertEquals(7, Charters.heerschild(s.title("luebeck").rank()));
            assertTrue(Charters.grantableRanksFor(s.title("luebeck")).isEmpty());

            // Gesamthand Co-Investiture: two Margraviates under Emperor pledge mutual succession backup
            charters.grant(EMPEROR, "crown", "方伯", "thueringen", "图林根方伯领", VASSAL_B, new Charters.Bounds(2, -5, 5, -2), false);
            succ.sync();
            terr.registerGesamthand(EMPEROR, "nordmark", "thueringen");
            // VASSAL_A vacates 'nordmark' with zero nominated family heir -> co-invested partner VASSAL_B inherits!
            succ.vacate("nordmark", VASSAL_A, false);
            assertEquals(VASSAL_B, s.title("nordmark").seal());

            // Leihezwang: Emperor holds onto a reverted Banner Fief for > 4 seasons -> incurs Tyranny!
            s.update("INSERT OR REPLACE INTO setting VALUES('season','1')");
            terr.recordBannerFiefEscheat("萨克森公国", "公爵");
            assertEquals(0, terr.enforceLeihezwang(4));
            assertEquals(1, terr.enforceLeihezwang(6));
            assertTrue(contracts.tyranny("crown") >= 5);
            // Regranting a Banner Fief resolves the Leihezwang obligation
            charters.grant(EMPEROR, "crown", "公爵", "sachsen", "新萨克森公国", SETTLER, new Charters.Bounds(-5, 2, -3, 4), false);
            assertEquals(0, terr.enforceLeihezwang(7));
        }
    }
}
