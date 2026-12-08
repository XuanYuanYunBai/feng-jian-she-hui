package social.feudal.realm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-End Verification & 3D Voxel Scene Exporter for the 5 Newly Completed Flagship Systems:
 * 1. Sovereign Minting House (Münzstätte), Seigniorage, Kipperzeit Inflation & Piglin Gold-Farm Block
 * 2. 3x3 ZOC Anti-Cheese Shield (Elytra/Pearl/Piston/TNT) & Prime-Time Offline Siege Protection Window
 * 3. Battlefield Noble Captivity, Physical Iron-Bar Castle Dungeon, Strong-Hook Ransom & Cohort Morale Routing
 * 4. 1356 Golden Bull Seven Prince-Electors (Kurfürstenkollegium) & Dynastic Marriage Claim War (DYNASTIC_CLAIM)
 * 5. Native TextDisplay Floating Plaques & Black Death Plague / Monastic Salve Cure / Refugee Migration
 */
class P0P1FlagshipCompletionTest {
    @TempDir Path tmp;

    private static final String DUKE_RIVER = "00000000-0000-0000-0000-000000000801";
    private static final String MARGRAVE_EAST = "00000000-0000-0000-0000-000000000802";
    private static final String ABBOT_MAINZ = "00000000-0000-0000-0000-000000000803";
    private static final String BURGHER_HANSA = "00000000-0000-0000-0000-000000000804";
    private static final String BARON_VASSAL = "00000000-0000-0000-0000-000000000805";

    @Test
    void verifyAllFiveNewFlagshipSubsystemsAndExport3DScenes() throws Exception {
        String captureEnv = System.getenv("FEUDAL_CAPTURE_DIR");
        Path outDir = (captureEnv == null || captureEnv.isBlank()) ? tmp : Path.of(captureEnv);
        Files.createDirectories(outDir);
        Path dbPath = outDir.resolve("flagship_complete.sqlite");
        Files.deleteIfExists(dbPath);

        try (var s = new RealmStore(dbPath)) {
            s.initialize("world-hre-complete", 0, 0, "npc-皇廷摄政");
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='march'", MARGRAVE_EAST, MARGRAVE_EAST);
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='abbey'", ABBOT_MAINZ, ABBOT_MAINZ);

            s.update("INSERT INTO title VALUES('riverhome','河湾公国','公爵','crown','帝国直属',?,?,-12,0)", DUKE_RIVER, DUKE_RIVER);
            s.politics.attach(s.title("riverhome"));
            for (int x = -16; x <= -9; x++) for (int z = -4; z <= 4; z++) s.update("INSERT OR IGNORE INTO land VALUES(?,?,'riverhome')", x, z);

            s.update("INSERT INTO title VALUES('hansaburg','汉萨自由市','自由市','crown','自由市宪章',?,?,-12,10)", BURGHER_HANSA, BURGHER_HANSA);
            s.politics.attach(s.title("hansaburg"));
            for (int x = -16; x <= -9; x++) for (int z = 6; z <= 12; z++) s.update("INSERT OR IGNORE INTO land VALUES(?,?,'hansaburg')", x, z);

            s.update("INSERT INTO title VALUES('unminted_baron','林谷男爵领','男爵','riverhome','军盾采邑',?,?,-14,-2)", BARON_VASSAL, BARON_VASSAL);
            s.politics.attach(s.title("unminted_baron"));

            var prox = new ProximityControl(s, null);
            var geo = new GeologicalWorldGen(s, null);
            var econ = new EconomicInfrastructure(s, null);
            var ecol = new ImperialEcologies(s, null);
            var res = new RegionalResourceOverhaul(s, null);
            var flex = new FlexibleStructures(s, null);
            var cw = new CampaignWarfare(s, null);
            var fc = new FeudalContracts(s, null);
            var reg = new SettlementRegister(s);
            new MarketBids(s);

            var mint = new ImperialMinting(s, null);
            var guard = new SiegeExploitGuard(s, null, 11, 16); // 11:00-16:00 UTC = 19:00-24:00 Beijing Prime Window
            var cap = new NobleCaptivityAndMorale(s, null);
            var bull = new GoldenBullElectors(s, null);
            var sign = new DiegeticSignageAndCrises(s, null);

            ecol.adoptEcology(BURGHER_HANSA, "hansaburg", ImperialEcologies.Ecology.FREE_IMPERIAL_CITY);

            // =====================================================================
            // 1. GOLDEN BULL 7 PRINCE-ELECTORS & ESCROWED CORONATION VOTE
            // =====================================================================
            bull.assignElectorSeat(GoldenBullElectors.ElectorSeat.ARCHCHANCELLOR_GERMANY, "abbey");
            bull.assignElectorSeat(GoldenBullElectors.ElectorSeat.COUNT_PALATINE, "riverhome");
            bull.assignElectorSeat(GoldenBullElectors.ElectorSeat.MARGRAVE_BRANDENBURG, "march");
            bull.assignElectorSeat(GoldenBullElectors.ElectorSeat.ARCHMARSHAL_DUKE, "hansaburg");
            bull.assignElectorSeat(GoldenBullElectors.ElectorSeat.CUPBEARER_REALM, "crown");

            assertEquals(23, s.number("SELECT count(*) FROM market_bootstrap_quote"));
            bull.pledgeElectoralEscrow("riverhome", DUKE_RIVER, GoldenBullElectors.ElectorSeat.ARCHCHANCELLOR_GERMANY, 90);
            bull.pledgeElectoralEscrow("riverhome", DUKE_RIVER, GoldenBullElectors.ElectorSeat.ARCHMARSHAL_DUKE, 90);

            assertFalse(bull.castGoldenBullVote(DUKE_RIVER, GoldenBullElectors.ElectorSeat.COUNT_PALATINE, "riverhome").emperorCrowned());
            assertFalse(bull.castGoldenBullVote(ABBOT_MAINZ, GoldenBullElectors.ElectorSeat.ARCHCHANCELLOR_GERMANY, "riverhome").emperorCrowned());
            var win = bull.castGoldenBullVote(BURGHER_HANSA, GoldenBullElectors.ElectorSeat.ARCHMARSHAL_DUKE, "riverhome");
            assertTrue(win.emperorCrowned());
            assertEquals(180, win.disbursedBribeSilver());
            assertEquals(DUKE_RIVER, s.title("crown").seal());
            assertEquals(0, s.number("SELECT count(*) FROM market_bootstrap_quote"));

            // =====================================================================
            // 2. SOVEREIGN MINTING HOUSE, SEIGNIORAGE & KIPPERZEIT INFLATION
            // =====================================================================
            assertFalse(mint.hasCoinageRegalia("unminted_baron"));
            assertThrows(IllegalArgumentException.class, () -> mint.executeMintBatch("unminted_baron", BARON_VASSAL, 1, false));
            assertTrue(mint.hasCoinageRegalia("riverhome")); // Prince-Elector holds Münzrecht!
            assertTrue(mint.hasCoinageRegalia("hansaburg")); // Free Imperial City holds Münzrecht!

            var mintGrid = new FullServerPlaytestWalkthroughTest.VoxelGrid();
            World mintWorld = mintGrid.asWorld();
            for (int x = -12; x <= 14; x++) {
                for (int z = -10; z <= 12; z++) {
                    mintGrid.set(x, 62, z, Material.STONE);
                    mintGrid.set(x, 63, z, Material.COBBLESTONE);
                }
            }
            // Build 3D 7x5x7 Sovereign Minting House on Left (-6..0, 64..68, -4..2)
            for (int dx = -6; dx <= 0; dx++) {
                for (int dz = -4; dz <= 2; dz++) {
                    mintGrid.set(dx, 63, dz, Material.STONE_BRICKS);
                    mintGrid.set(dx, 68, dz, Material.DEEPSLATE_BRICKS);
                    boolean wall = dx == -6 || dx == 0 || dz == -4 || dz == 2;
                    if (wall && !(dz == 2 && dx >= -4 && dx <= -2)) {
                        for (int dy = 64; dy <= 67; dy++) {
                            mintGrid.set(dx, dy, dz, dy == 65 ? Material.IRON_BARS : Material.STONE_BRICKS);
                        }
                    }
                }
            }
            mintGrid.set(-3, 64, -1, Material.BARREL);
            mintGrid.set(-5, 64, -3, Material.BLAST_FURNACE);
            mintGrid.set(-4, 64, -3, Material.BLAST_FURNACE);
            mintGrid.set(-1, 64, -3, Material.GOLD_BLOCK);
            mintGrid.set(-1, 65, -3, Material.GOLD_BLOCK);
            mintGrid.set(-5, 64, 0, Material.ANVIL);
            mintGrid.set(-1, 64, 0, Material.SMITHING_TABLE);
            mintGrid.set(-3, 67, -1, Material.LANTERN);

            var mintAudit = ImperialMinting.auditMintEnvelope(mintWorld.getBlockAt(-3, 64, -1));
            assertTrue(mintAudit.valid(), mintAudit.diagnostic());
            mint.registerMintHouse(DUKE_RIVER, "riverhome", -3, 64, -1);

            var fullOut = mint.executeMintBatch("riverhome", DUKE_RIVER, 2, false);
            assertEquals(24, fullOut.totalMintedSilver());
            assertEquals(20, fullOut.minterReceived());
            assertEquals(4, fullOut.treasurySeigniorage());
            assertEquals(0, fullOut.newInflationPct());

            var debOut = mint.executeMintBatch("march", MARGRAVE_EAST, 2, true);
            assertEquals(36, debOut.totalMintedSilver());
            assertEquals(16, debOut.newInflationPct());
            assertEquals(116, mint.effectiveCostWithInflation("march", 100));

            // =====================================================================
            // 3. 3x3 ZOC ANTI-CHEESE & PRIME-TIME OFFLINE SIEGE PROTECTION WINDOW
            // =====================================================================
            cw.upgradeChunkFortification(-10, 0, 4, true); // Riverhome ZOC fortress at (-10, 0)
            assertTrue(guard.isInHostileOrForeignZoc(-10, 0, MARGRAVE_EAST));
            assertTrue(guard.isInHostileOrForeignZoc(-9, 1, MARGRAVE_EAST)); // 3x3 halo!
            assertFalse(guard.isInHostileOrForeignZoc(-10, 0, DUKE_RIVER));  // Owner moves freely!

            long utc3AmOffline = 20L * 3600L; // 20:00 UTC = 04:00 AM Beijing (outside 11..16 UTC)
            long utcPrimeEvening = 13L * 3600L; // 13:00 UTC = 21:00 PM Beijing (inside 11..16 UTC)
            assertFalse(guard.canExecuteHeavySiegeAt("riverhome", utc3AmOffline, false));
            assertTrue(guard.canExecuteHeavySiegeAt("riverhome", utc3AmOffline, true)); // Online defender override!
            assertTrue(guard.canExecuteHeavySiegeAt("riverhome", utcPrimeEvening, false));

            // =====================================================================
            // 4. DYNASTIC CLAIM WAR, CASTLE DUNGEON CAPTURE, STRONG HOOK & MORALE
            // =====================================================================
            s.update("INSERT INTO title VALUES('vacant_duchy','绝嗣东马克领','伯爵','crown','采邑','npc-摄政','npc-摄政',6,6)");
            s.politics.attach(s.title("vacant_duchy"));
            int claimId = bull.claimDynasticSuccession("riverhome", "vacant_duchy", DUKE_RIVER, 1);
            assertTrue(claimId > 0 && bull.hasActiveDynasticClaim("riverhome", "vacant_duchy"));
            int claimWarId = cw.declareCampaign("riverhome", "vacant_duchy", DUKE_RIVER, CampaignWarfare.CasusBelli.DYNASTIC_CLAIM, 1);
            assertTrue(claimWarId > 0);

            // Build 3D Iron-Bar Castle Dungeon on Right of Courtyard (3..10, 64..68, -4..2) with captive noble inside!
            for (int dx = 3; dx <= 10; dx++) {
                for (int dz = -4; dz <= 2; dz++) {
                    mintGrid.set(dx, 63, dz, Material.DEEPSLATE_BRICKS);
                    mintGrid.set(dx, 68, dz, Material.DEEPSLATE_BRICKS);
                    boolean outer = dx == 3 || dx == 10 || dz == -4 || dz == 2;
                    if (outer) {
                        for (int dy = 64; dy <= 67; dy++) {
                            if (dz == 2 && dx >= 5 && dx <= 8 && dy <= 66) {
                                mintGrid.set(dx, dy, dz, Material.IRON_BARS); // Front iron-bar prison grate!
                            } else {
                                mintGrid.set(dx, dy, dz, Material.STONE_BRICKS);
                            }
                        }
                    }
                }
            }
            mintGrid.set(4, 64, 2, Material.IRON_DOOR);
            mintGrid.set(4, 65, 2, Material.IRON_DOOR);
            mintGrid.set(9, 66, 1, Material.TORCH);
            // Captive enemy margrave standing behind the iron bars at (6, 64..65, -1)!
            mintGrid.set(6, 64, -1, Material.RED_WOOL);

            var dAudit = NobleCaptivityAndMorale.auditDungeonCell(mintWorld.getBlockAt(6, 64, -1));
            assertTrue(dAudit.valid(), dAudit.diagnostic());
            cap.registerDungeon(DUKE_RIVER, "riverhome", 6, 64, -1);

            res.declareEmbargo("march", "riverhome", MARGRAVE_EAST, "劣币贸易摩擦", 1);
            int war2 = cw.declareCampaign("riverhome", "march", DUKE_RIVER, CampaignWarfare.CasusBelli.TRADE_UNLOCK, 1);

            // Capture enemy sovereign Margrave in battle -> +35 Warscore & -35 Cohort Morale -> ROUTING!
            cap.resetCohortMorale(MARGRAVE_EAST, false); // starts 82
            cap.applyMoraleShock(MARGRAVE_EAST, NobleCaptivityAndMorale.MoraleShock.BLACK_POWDER_VOLLEY); // 68
            cap.applyMoraleShock(MARGRAVE_EAST, NobleCaptivityAndMorale.MoraleShock.CAVALRY_LANCE_CHARGE); // 56
            int capId = cap.captureNobleInBattle(war2, "riverhome", DUKE_RIVER, MARGRAVE_EAST, "march", 180, 1000L);
            assertEquals(21, cap.cohortMorale(MARGRAVE_EAST));
            assertTrue(cap.isCohortRouting(MARGRAVE_EAST));
            assertEquals(35, s.number("SELECT warscore FROM campaign_war WHERE id=?", war2));

            // Blow Command Warhorn -> rallies cohort out of routing (+24 -> 45)!
            assertEquals(45, cap.applyMoraleShock(MARGRAVE_EAST, NobleCaptivityAndMorale.MoraleShock.WARHORN_RALLY));
            assertFalse(cap.isCohortRouting(MARGRAVE_EAST));

            // Release captive Margrave in exchange for a real Strong Hook!
            int hookId = cap.releaseForStrongHook(capId, DUKE_RIVER, fc);
            assertTrue(hookId > 0);
            assertNull(cap.activeCaptivityOf(MARGRAVE_EAST, 1050L));
            assertEquals(1, fc.activeHooks(DUKE_RIVER, MARGRAVE_EAST).size());

            // Re-capture vassal baron to test 15-minute auto-parole safeguard & active dungeon plaque!
            int capId2 = cap.captureNobleInBattle(war2, "riverhome", DUKE_RIVER, BARON_VASSAL, "unminted_baron", 60, 2000L);
            assertNotNull(cap.activeCaptivityOf(BARON_VASSAL, 2500L));

            // =====================================================================
            // 5. DIEGETIC TEXTDISPLAY PLAQUES & BLACK DEATH PLAGUE -> SALVE CURE
            // =====================================================================
            reg.estate(new SettlementRegister.Manor("hansahof", "汉萨自由港庄", BURGHER_HANSA,
                    -12 * 16 + 8, 64, 10 * 16 + 8, FirstHolding.yard(-12 * 16 + 8, 10 * 16 + 8), 110, 2, true), 180);

            sign.triggerCrisis("march", DiegeticSignageAndCrises.CrisisKind.BLACK_DEATH_PLAGUE, 35, 2);
            assertTrue(sign.hasActivePlague("march"));
            assertEquals(0.65, sign.crisisOutputMultiplier("march"), 0.01);

            int refugees = sign.processRefugeeMigration("march", "hansaburg");
            assertEquals(15, refugees);
            assertEquals(115, s.number("SELECT residents FROM manor WHERE id='hansahof'"));

            sign.curePlagueWithSalve("march", 2);
            assertFalse(sign.hasActivePlague("march"));
            assertEquals(1.0, sign.crisisOutputMultiplier("march"), 0.01);

            int syncedPlaques = sign.syncAllWorldPlaques();
            assertTrue(syncedPlaques >= 2);

            if (captureEnv != null && !captureEnv.isBlank()) {
                String voxJson = "{\n  \"mint_and_dungeon\": " + mintGrid.toJsonVoxelList(-12, 62, -10, 14, 72, 12) + "\n}\n";
                Files.writeString(outDir.resolve("p0p1_mint_dungeon_scene.json"), voxJson, StandardCharsets.UTF_8);
            }

            // Auto-parole check after 901 seconds
            assertNull(cap.activeCaptivityOf(BARON_VASSAL, 2000L + NobleCaptivityAndMorale.MAX_CAPTIVITY_SECONDS + 1L));
        }
    }
}
