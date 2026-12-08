package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FeudalContractsTest {
    @TempDir Path tmp;
    private static final String EMPEROR = "00000000-0000-0000-0000-000000000010";
    private static final String MARGRAVE = "00000000-0000-0000-0000-000000000020";

    @Test void unilateralTaxHikesIncurTyrannyAndGrievancesEnablingLawfulDiffidatio() throws Exception {
        try (var s = new RealmStore(tmp.resolve("contracts.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            s.update("UPDATE title SET lawful=?,seal=? WHERE id='march'", MARGRAVE, MARGRAVE);
            var fc = new FeudalContracts(s, null);

            // March begins with MARCH right (50% effective tax reduction on Normal 100% -> 50%)
            var initial = fc.contract("march");
            assertEquals(FeudalContracts.TaxTier.NORMAL, initial.tax());
            assertTrue(initial.has(FeudalContracts.Right.MARCH));
            assertEquals(50, initial.effectiveTaxPercent());

            // Emperor hikes tax to EXTORTIONATE (4) without spending a Hook -> +40 Tyranny, +60 Grievance
            fc.modifyContract("march", EMPEROR, 4, initial.levy().ordinal(), initial.rights(), false);
            assertEquals(40, fc.tyranny("crown"));
            assertEquals(60, fc.contract("march").grievance());

            // Cannot modify twice in the same season
            assertThrows(IllegalArgumentException.class,
                    () -> fc.modifyContract("march", EMPEROR, 3, 2, initial.rights(), false));

            // Advance season; liege fails famine protection (+50 Grievance -> 110 >= 100) -> Vassal executes lawful Diffidatio!
            s.update("INSERT OR REPLACE INTO setting VALUES('season','1')");
            fc.recordGrievance("march", 50, "灾年拒不减征");
            assertTrue(fc.contract("march").grievance() >= 100);

            fc.diffidatio("march", MARGRAVE);
            assertNull(s.title("march").parent());
            assertNotEquals("叛乱", s.value("SELECT state FROM fief_term WHERE title='march'"));
        }
    }

    @Test void hooksCompelContractConcessionsAndEwigerLandfriedeBlocksUnlicensedInternalWars() throws Exception {
        try (var s = new RealmStore(tmp.resolve("hooks.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            s.update("UPDATE title SET lawful=?,seal=? WHERE id='march'", MARGRAVE, MARGRAVE);
            s.titleRow("west", "西境伯领", "伯爵", "crown", "直属特许", EMPEROR, -32, 0);
            s.politics.newNation("west", true, false);
            s.update("INSERT INTO land VALUES(-32,0,'west')");

            var fc = new FeudalContracts(s, null);
            var court = new BorderCourt(s);
            court.contracts = fc;
            court.bridge(EMPEROR, "westbridge", "西津桥", "west", -32 * 16, 64, 0, 2);

            // Vassal cannot lower their own tax without a Hook on the Emperor
            assertThrows(IllegalArgumentException.class,
                    () -> fc.modifyContract("march", MARGRAVE, 1, 2, FeudalContracts.Right.MARCH.mask, true));

            // Grant Margrave a Weak Hook (e.g. Famine Relief) -> compels lowering tax to LOW (50% * 50% March = 25%) and consumes Weak Hook!
            fc.grantHook(MARGRAVE, EMPEROR, false, "跨领赈粮恩义");
            var updated = fc.modifyContract("march", MARGRAVE, 1, 2, FeudalContracts.Right.MARCH.mask, true);
            assertEquals(FeudalContracts.TaxTier.LOW, updated.tax());
            assertEquals(25, updated.effectiveTaxPercent());
            assertTrue(fc.activeHooks(MARGRAVE, EMPEROR).isEmpty());

            // Emperor enacts Ewiger Landfriede (High Crown Authority = Level 3)
            fc.setCrownAuthority("crown", EMPEROR, 3);
            assertEquals(FeudalContracts.CrownLevel.HIGH, fc.crownAuthority("crown"));

            // Internal imperial war by unlicensed vassal is blocked by Ewiger Landfriede!
            assertThrows(IllegalArgumentException.class,
                    () -> court.declare(MARGRAVE, "march", "westbridge", "争夺关津", BorderCourt.DAY * 2, 0));

            // Strong Hook on attacker also blocks war declaration even if War Right is granted
            s.update("INSERT OR REPLACE INTO setting VALUES('season','2')");
            fc.modifyContract("march", EMPEROR, 1, 2,
                    FeudalContracts.Right.MARCH.mask | FeudalContracts.Right.WAR_RIGHT.mask, false);
            fc.grantHook(EMPEROR, MARGRAVE, true, "逾期债务违约把柄");
            assertThrows(IllegalArgumentException.class,
                    () -> court.declare(MARGRAVE, "march", "westbridge", "违约兴兵", BorderCourt.DAY * 2, 0));
        }
    }
}
