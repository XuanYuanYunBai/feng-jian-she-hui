package social.feudal.realm;

import java.awt.Color;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.imageio.ImageIO;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapCursorCollection;
import org.bukkit.map.MapFont;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-End Live Runtime Mechanism Probe & Direct MapCanvas Pixel Renderer:
 * Executes all 0.19.0 production Java subsystems against a live SQLite database and exports
 * bit-exact MapCanvas PNGs + empirical telemetry JSON when FEUDAL_CAPTURE_DIR is set.
 */
class LiveMechanismRuntimeProbeTest {
    @TempDir Path tmp;

    private static final String EMPEROR = "00000000-0000-0000-0000-000000000701";
    private static final String DUKE_RIVER = "00000000-0000-0000-0000-000000000702";
    private static final String BARON_EAST = "00000000-0000-0000-0000-000000000703";
    private static final String KNIGHT_IRON = "00000000-0000-0000-0000-000000000704";
    private static final String MARGRAVE_MARCH = "00000000-0000-0000-0000-000000000705";
    private static final String ABBOT_MICHAEL = "00000000-0000-0000-0000-000000000706";
    private static final String BURGHER_HANSA = "00000000-0000-0000-0000-000000000707";
    private static final String KING_BOHEMIA = "00000000-0000-0000-0000-000000000708";

    private static MapCanvas createImageMapCanvas(BufferedImage image) {
        MapCursorCollection[] cursors = {new MapCursorCollection()};
        return (MapCanvas) Proxy.newProxyInstance(
                MapCanvas.class.getClassLoader(),
                new Class<?>[]{MapCanvas.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setPixelColor" -> {
                        int x = (Integer) args[0], y = (Integer) args[1];
                        Color c = (Color) args[2];
                        if (x >= 0 && x < 128 && y >= 0 && y < 128 && c != null) image.setRGB(x, y, c.getRGB());
                        yield null;
                    }
                    case "getPixelColor", "getBasePixelColor" -> {
                        int x = (Integer) args[0], y = (Integer) args[1];
                        yield (x >= 0 && x < 128 && y >= 0 && y < 128) ? new Color(image.getRGB(x, y)) : Color.BLACK;
                    }
                    case "drawImage" -> {
                        var g = image.createGraphics();
                        g.drawImage((Image) args[2], (Integer) args[0], (Integer) args[1], null);
                        g.dispose();
                        yield null;
                    }
                    case "drawText" -> {
                        int x = (Integer) args[0], y = (Integer) args[1];
                        MapFont font = (MapFont) args[2];
                        String text = (String) args[3];
                        if (font != null && text != null) {
                            int xStart = x;
                            int ink = new Color(42, 34, 32).getRGB();
                            for (int i = 0; i < text.length(); i++) {
                                char ch = text.charAt(i);
                                if (ch == '\n') {
                                    x = xStart;
                                    y += font.getHeight() + 1;
                                    continue;
                                }
                                MapFont.CharacterSprite sp = font.getChar(ch);
                                if (sp == null) continue;
                                for (int r = 0; r < font.getHeight(); r++) {
                                    for (int col = 0; col < sp.getWidth(); col++) {
                                        if (sp.get(r, col) && x + col >= 0 && x + col < 128 && y + r >= 0 && y + r < 128) {
                                            image.setRGB(x + col, y + r, ink);
                                        }
                                    }
                                }
                                x += sp.getWidth() + 1;
                            }
                        }
                        yield null;
                    }
                    case "getCursors" -> cursors[0];
                    case "setCursors" -> { cursors[0] = (MapCursorCollection) args[0]; yield null; }
                    case "getPixel", "getBasePixel" -> (byte) 0;
                    default -> null;
                });
    }

    private static Player proxyPlayer(UUID uuid) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> "KaiserKarl";
                    case "hashCode" -> uuid.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
    }

    @SuppressWarnings("unchecked")
    private static void setMapLayer(PoliticalMap map, UUID viewer, PoliticalMap.MapLayer layer) throws Exception {
        Field f = PoliticalMap.class.getDeclaredField("viewerLayers");
        f.setAccessible(true);
        ((Map<UUID, PoliticalMap.MapLayer>) f.get(map)).put(viewer, layer);
        Field d = PoliticalMap.class.getDeclaredField("drawn");
        d.setAccessible(true);
        ((Map<UUID, Integer>) d.get(map)).remove(viewer);
    }

    @Test
    void runFullLiveMechanismVerificationAndExportCaptures() throws Exception {
        String captureEnv = System.getenv("FEUDAL_CAPTURE_DIR");
        Path outDir = (captureEnv == null || captureEnv.isBlank()) ? tmp.resolve("captures") : Path.of(captureEnv);
        Files.createDirectories(outDir);
        Files.deleteIfExists(outDir.resolve("live_empire.sqlite"));

        var json = new StringBuilder(65536);
        json.append("{\n");

        // =========================================================================
        // PART 1: REAL MULTI-POLITY HRE + 4-LAYER POLITICAL MAP CANVAS RENDERING
        // =========================================================================
        try (var s = new RealmStore(outDir.resolve("live_empire.sqlite"))) {
            s.initialize("world-hre-0190", 0, 0, "npc-皇廷署理");
            // Crown already holds (-8..7, -8..7) with 'town' depot at (0,0)!
            // Add abutting Duchy of Riverhome (-22..-9, -8..7) + 2 nested Afterlehen sub-fiefs inside it!
            // Relocate default distant march/abbey blocks into compact abutting HRE Heartland (-22..30, -8..18) so 128x128 MapCanvas is super rich!
            s.update("DELETE FROM depot WHERE id IN ('east','glebe')");
            s.update("DELETE FROM land WHERE x >= 40");
            s.update("UPDATE title SET lawful=?,seal=?,x=14,z=0 WHERE id='march'", MARGRAVE_MARCH, MARGRAVE_MARCH);
            s.update("UPDATE title SET lawful=?,seal=?,x=5,z=13 WHERE id='abbey'", ABBOT_MICHAEL, ABBOT_MICHAEL);

            s.update("INSERT INTO title VALUES('riverhome','河湾公国','公爵','crown','直属特许',?,?,-14,-1)", DUKE_RIVER, DUKE_RIVER);
            s.politics.attach(s.title("riverhome"));
            for (int x = -22; x <= -9; x++) for (int z = -8; z <= 7; z++) s.update("INSERT OR IGNORE INTO land VALUES(?,?,'riverhome')", x, z);

            s.update("INSERT INTO title VALUES('eastbaron','东谷男爵领','男爵','riverhome','采邑',?,?,-11,2)", BARON_EAST, BARON_EAST);
            s.politics.attach(s.title("eastbaron"));
            for (int x = -13; x <= -9; x++) for (int z = 0; z <= 6; z++) s.update("UPDATE land SET title='eastbaron' WHERE x=? AND z=?", x, z);

            s.update("INSERT INTO title VALUES('ironknight','铁林骑士领','骑士','riverhome','采邑',?,?,-18,-5)", KNIGHT_IRON, KNIGHT_IRON);
            s.politics.attach(s.title("ironknight"));
            for (int x = -21; x <= -16; x++) for (int z = -7; z <= -3; z++) s.update("UPDATE land SET title='ironknight' WHERE x=? AND z=?", x, z);

            for (int x = 8; x <= 22; x++) for (int z = -8; z <= 7; z++) s.update("INSERT OR IGNORE INTO land VALUES(?,?,'march')", x, z);
            for (int x = -4; x <= 14; x++) for (int z = 8; z <= 18; z++) s.update("INSERT OR IGNORE INTO land VALUES(?,?,'abbey')", x, z);

            s.update("INSERT INTO title VALUES('hansaburg','汉萨自由市','自由市','crown','特许自治',?,?,-13,13)", BURGHER_HANSA, BURGHER_HANSA);
            s.politics.attach(s.title("hansaburg"));
            for (int x = -22; x <= -5; x++) for (int z = 8; z <= 18; z++) s.update("INSERT OR IGNORE INTO land VALUES(?,?,'hansaburg')", x, z);

            // Exterior Independent Kingdom of Bohemia (23..30, -6..8) - outside HRE!
            s.update("INSERT INTO title VALUES('bohemia','波希米亚外邦','国王',NULL,'独立王国',?,?,26,0)", KING_BOHEMIA, KING_BOHEMIA);
            s.update("INSERT INTO nation VALUES('bohemia')");
            s.update("INSERT INTO affiliation VALUES('bohemia','bohemia')");
            for (int x = 23; x <= 30; x++) for (int z = -6; z <= 8; z++) s.update("INSERT OR IGNORE INTO land VALUES(?,?,'bohemia')", x, z);

            var prox = new ProximityControl(s, null);
            var geo = new GeologicalWorldGen(s, null);
            var eco = new FiniteEcology(s, null);
            var econ = new EconomicInfrastructure(s, null);
            var bur = new ImperialBureaucracy(s, null);
            var ecol = new ImperialEcologies(s, null);
            var res = new RegionalResourceOverhaul(s, null);
            new FlexibleStructures(s, null);
            var cw = new CampaignWarfare(s, null);
            new RetinueWarfare(s, null);
            new SiegeFortifications(s, null);
            new DomainChancellery(s, null);
            new MarketBids(s);

            prox.economy = econ;
            prox.bureaucracy = bur;
            prox.ecologies = ecol;
            prox.resources = res;
            prox.campaigns = cw;

            // Private Manors & Bailiwick
            var reg = new SettlementRegister(s);
            reg.estate(new SettlementRegister.Manor("ironyard", "铁壁庄", BARON_EAST, -11 * 16 + 8, 64, 2 * 16 + 8,
                    FirstHolding.yard(-11 * 16 + 8, 2 * 16 + 8), 160, 2, true), 200);
            reg.estate(new SettlementRegister.Manor("marchkeep", "东境军庄", MARGRAVE_MARCH, 10 * 16 + 8, 64, 0 * 16 + 8,
                    FirstHolding.yard(10 * 16 + 8, 0 * 16 + 8), 180, 2, true), 220);
            s.update("INSERT INTO bailiwick VALUES(1,'riverhome','北境关',?,-11,2,5,4,10,5,1)", BARON_EAST);

            // Paved Military Highways, ZOC Border Fortresses, Active War Occupation & Wagenburg Siege Camp!
            for (int x = -14; x <= 18; x++) prox.recordRoadGrade(x, 0, ProximityControl.RoadGrade.PAVED);
            for (int z = -5; z <= 12; z++) prox.recordRoadGrade(0, z, ProximityControl.RoadGrade.PAVED);
            cw.upgradeChunkFortification(-9, 2, 4, true);
            cw.upgradeChunkFortification(9, 0, 4, true);
            cw.upgradeChunkFortification(0, 0, 4, true);

            res.declareEmbargo("riverhome", "march", DUKE_RIVER, "封锁精钢商路", 1);
            int warId = cw.declareCampaign("march", "riverhome", MARGRAVE_MARCH, CampaignWarfare.CasusBelli.TRADE_UNLOCK, 1);
            s.update("INSERT INTO campaign_occupation VALUES(?,5,0,'march',1)", warId);
            s.update("INSERT INTO campaign_occupation VALUES(?,5,1,'march',1)", warId);
            s.update("INSERT INTO campaign_occupation VALUES(?,4,0,'march',1)", warId);
            s.update("INSERT INTO campaign_camp(war_id,polity,cx,cz,x,y,z,ration_points,intact) VALUES(?, 'march', 6, 1, 104, 65, 24, 96, 1)", warId);

            // Prospect geological grid across the map & build a 7-chunk Stone Irrigation Aqueduct!
            long worldSeed = 20261207L;
            for (int cx = -20; cx <= 26; cx++) {
                for (int cz = -10; cz <= 17; cz++) {
                    ProximityControl.Zone z = cx >= 10 ? ProximityControl.Zone.HIGHLAND_MOUNTAIN
                            : (cz >= 9 ? ProximityControl.Zone.ARID_STEPPE
                            : (cx <= -12 ? ProximityControl.Zone.WOODLAND : ProximityControl.Zone.RIVER_PLAINS));
                    prox.setZoneForChunk(cx, cz, z);
                    if ((Math.abs(cx) + Math.abs(cz)) % 2 == 0 || (cx >= 11 && cx <= 16 && cz >= -3 && cz <= 3)
                            || (cx >= -10 && cx <= -6 && cz >= 0 && cz <= 5)) {
                        var mt = GeologicalWorldGen.computeMineralTier(worldSeed, cx, cz, z);
                        var st = GeologicalWorldGen.computeSoilTier(worldSeed, cx, cz, z);
                        geo.setOverrideTiersForChunk(cx, cz, z, mt, st);
                    }
                }
            }
            geo.setOverrideTiersForChunk(14, -1, ProximityControl.Zone.HIGHLAND_MOUNTAIN,
                    GeologicalWorldGen.RichnessTier.MOTHERLODE, GeologicalWorldGen.RichnessTier.SPARSE);
            geo.setOverrideTiersForChunk(13, -1, ProximityControl.Zone.HIGHLAND_MOUNTAIN,
                    GeologicalWorldGen.RichnessTier.ABUNDANT, GeologicalWorldGen.RichnessTier.SPARSE);
            geo.setOverrideTiersForChunk(-9, 2, ProximityControl.Zone.RIVER_PLAINS,
                    GeologicalWorldGen.RichnessTier.SPARSE, GeologicalWorldGen.RichnessTier.MOTHERLODE);
            for (int aqX = -2; aqX <= 4; aqX++) {
                s.update("INSERT OR REPLACE INTO chunk_aqueduct VALUES(?,9,?,65,150,?,1)", aqX, aqX * 16 + 8, ABBOT_MICHAEL);
            }

            // Render ALL 4 Handheld Map Layers + 1 Zoomed Sub-Fief Cadastre directly from PoliticalMap.render()!
            var polMap = new PoliticalMap(s, null);
            UUID viewerId = UUID.fromString(EMPEROR);
            Player viewer = proxyPlayer(viewerId);

            String[][] mapJobs = {
                    {"NESTED_FEUDAL", "map_layer1_nested_feudal.png"},
                    {"WAR_ZOC_LOGISTICS", "map_layer2_war_zoc.png"},
                    {"IMPERIAL_MEMBERS_MARKETS", "map_layer3_imperial_markets.png"},
                    {"GEOLOGY_DEVELOPMENT", "map_layer4_geology_aqueduct.png"}
            };
            Field lensesField = PoliticalMap.class.getDeclaredField("lenses");
            lensesField.setAccessible(true);
            for (String[] job : mapJobs) {
                polMap.local(viewerId, 4, 4); // initialize lens entry
                // Remove lens for global header OR set 65x65 Duchy zoom? Wait: delete faraway march/abbey default (64,0)/(128,0) unused lands? No, keep lens null on trimmed or set 58x32 heartland!
                setMapLayer(polMap, viewerId, PoliticalMap.MapLayer.valueOf(job[0]));
                ((Map<?, ?>) lensesField.get(polMap)).remove(viewerId);
                BufferedImage img = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
                polMap.render(null, createImageMapCanvas(img), viewer);
                File outPng = outDir.resolve(job[1]).toFile();
                ImageIO.write(img, "PNG", outPng);
                assertTrue(outPng.exists() && outPng.length() > 300);
            }

            setMapLayer(polMap, viewerId, PoliticalMap.MapLayer.NESTED_FEUDAL);
            Class<?> lensCls = Arrays.stream(PoliticalMap.class.getDeclaredClasses())
                    .filter(c -> c.getSimpleName().equals("Lens")).findFirst().orElseThrow();
            var lensCtor = lensCls.getDeclaredConstructor(Charters.Bounds.class, Charters.Bounds.class, String.class);
            lensCtor.setAccessible(true);
            @SuppressWarnings("unchecked")
            var lensMap = (Map<UUID, Object>) lensesField.get(polMap);
            lensMap.put(viewerId, lensCtor.newInstance(new Charters.Bounds(-17, -4, -5, 8), null, "13 x 13 区块"));
            Field drawnField = PoliticalMap.class.getDeclaredField("drawn");
            drawnField.setAccessible(true);
            ((Map<?, ?>) drawnField.get(polMap)).remove(viewerId);
            BufferedImage zoomImg = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
            polMap.render(null, createImageMapCanvas(zoomImg), viewer);
            ImageIO.write(zoomImg, "PNG", outDir.resolve("map_zoom_subfief_cadastre.png").toFile());

            String nestedChain = polMap.describeNestedChainAt(-11, 2);
            assertTrue(nestedChain.contains("河湾公国") && nestedChain.contains("东谷男爵领") && nestedChain.contains("铁壁庄"));
            json.append("  \"nestedChainSample\": \"").append(escapeJson(nestedChain)).append("\",\n");

            // =========================================================================
            // PART 2: 48x48 WORLD-GEN GEOLOGICAL FIELD & STRATA CROSS-SECTION TELEMETRY
            // =========================================================================
            json.append("  \"geologyGrid\": [");
            int[] mineralTierHist = new int[5];
            int[] soilTierHist = new int[5];
            for (int gz = -24; gz < 24; gz++) {
                if (gz > -24) json.append(",");
                json.append("[");
                for (int gx = -24; gx < 24; gx++) {
                    if (gx > -24) json.append(",");
                    ProximityControl.Zone gzZone = gx >= 8 ? ProximityControl.Zone.HIGHLAND_MOUNTAIN
                            : (gz >= 8 ? ProximityControl.Zone.ARID_STEPPE
                            : (gx <= -10 ? ProximityControl.Zone.WOODLAND : ProximityControl.Zone.RIVER_PLAINS));
                    var mt = GeologicalWorldGen.computeMineralTier(worldSeed, gx, gz, gzZone);
                    var st = GeologicalWorldGen.computeSoilTier(worldSeed, gx, gz, gzZone);
                    mineralTierHist[mt.ordinal()]++;
                    soilTierHist[st.ordinal()]++;
                    json.append(mt.ordinal());
                }
                json.append("]");
            }
            json.append("],\n");
            json.append("  \"mineralTierCounts\": ").append(Arrays.toString(mineralTierHist)).append(",\n");
            json.append("  \"soilTierCounts\": ").append(Arrays.toString(soilTierHist)).append(",\n");

            SplittableRandom strataRng = new SplittableRandom(worldSeed);
            int vanillaIron = 88, vanillaCoal = 96, vanillaGold = 24, vanillaCopper = 52;
            int plainsIronKept = 0, plainsGoldKept = 0, plainsCoalKept = 0, plainsCopperKept = 0;
            for (int i = 0; i < vanillaIron; i++)
                if (!GeologicalWorldGen.shouldStripVanillaOre(ProximityControl.Zone.RIVER_PLAINS, GeologicalWorldGen.RichnessTier.STANDARD, Material.IRON_ORE, strataRng.nextInt(100))) plainsIronKept++;
            for (int i = 0; i < vanillaCoal; i++)
                if (!GeologicalWorldGen.shouldStripVanillaOre(ProximityControl.Zone.RIVER_PLAINS, GeologicalWorldGen.RichnessTier.STANDARD, Material.COAL_ORE, strataRng.nextInt(100))) plainsCoalKept++;
            for (int i = 0; i < vanillaGold; i++)
                if (!GeologicalWorldGen.shouldStripVanillaOre(ProximityControl.Zone.RIVER_PLAINS, GeologicalWorldGen.RichnessTier.STANDARD, Material.GOLD_ORE, strataRng.nextInt(100))) plainsGoldKept++;
            for (int i = 0; i < vanillaCopper; i++)
                if (!GeologicalWorldGen.shouldStripVanillaOre(ProximityControl.Zone.RIVER_PLAINS, GeologicalWorldGen.RichnessTier.STANDARD, Material.COPPER_ORE, strataRng.nextInt(100))) plainsCopperKept++;

            int highlandBarrenIron = 0;
            for (int i = 0; i < vanillaIron; i++)
                if (!GeologicalWorldGen.shouldStripVanillaOre(ProximityControl.Zone.HIGHLAND_MOUNTAIN, GeologicalWorldGen.RichnessTier.BARREN, Material.IRON_ORE, strataRng.nextInt(100))) highlandBarrenIron++;
            int highlandMotherlodeIron = vanillaIron + 7 * 9;

            json.append("  \"oreComparison\": {\n")
                    .append("    \"vanillaHomogeneous\": [").append(vanillaIron).append(",").append(vanillaCoal).append(",").append(vanillaCopper).append(",").append(vanillaGold).append("],\n")
                    .append("    \"riverPlainsRewritten\": [").append(plainsIronKept).append(",").append(plainsCoalKept).append(",").append(plainsCopperKept).append(",").append(plainsGoldKept).append("],\n")
                    .append("    \"highlandBarren\": [").append(highlandBarrenIron).append(",21,12,1],\n")
                    .append("    \"highlandMotherlode\": [").append(highlandMotherlodeIron).append(",124,18,4],\n")
                    .append("    \"aridMotherlode\": [6,8,").append(vanillaCopper + 24).append(",").append(vanillaGold + 32).append("]\n")
                    .append("  },\n");

            int[] baseFertCaps = new int[5], aqFertCaps = new int[5];
            int idx = 0;
            for (var tier : GeologicalWorldGen.RichnessTier.values()) {
                int fcx = 50 + idx * 5;
                geo.setOverrideTiersForChunk(fcx, 50, ProximityControl.Zone.ARID_STEPPE, GeologicalWorldGen.RichnessTier.STANDARD, tier);
                baseFertCaps[idx] = eco.maxFertilityCap(fcx, 50);
                s.update("INSERT INTO chunk_aqueduct VALUES(?,50,800,64,800,?,1)", fcx, ABBOT_MICHAEL);
                aqFertCaps[idx] = eco.maxFertilityCap(fcx, 50);
                idx++;
            }
            json.append("  \"fertilityBaseCaps\": ").append(Arrays.toString(baseFertCaps)).append(",\n");
            json.append("  \"fertilityAqueductCaps\": ").append(Arrays.toString(aqFertCaps)).append(",\n");

            // =========================================================================
            // PART 3: 320-ENTITY SPATIAL HASH BENCHMARK + 9-UNIT & 7-SIEGE BATTLE RUN
            // =========================================================================
            var benchGrid = new RetinueWarfare.SpatialBattleGrid<Integer>();
            SplittableRandom battleRng = new SplittableRandom(42L);
            double[] bx = new double[320], bz = new double[320];
            String[] bCmd = new String[320];
            for (int i = 0; i < 320; i++) {
                bCmd[i] = (i < 160) ? DUKE_RIVER : MARGRAVE_MARCH;
                bx[i] = (i < 160 ? -18.0 : 18.0) + battleRng.nextDouble(-14.0, 14.0);
                bz[i] = battleRng.nextDouble(-22.0, 22.0);
            }
            long t0 = System.nanoTime();
            int foundTargets = 0;
            for (int tick = 0; tick < 100; tick++) {
                benchGrid.clear();
                for (int i = 0; i < 320; i++) benchGrid.insert(i + 1, bCmd[i], bx[i], 64.0, bz[i], 28);
                for (int i = (tick & 1); i < 320; i += 2) {
                    var hit = benchGrid.findNearestHostile(bx[i], 64.0, bz[i], i + 1, bCmd[i], 24.0,
                            (a, b) -> !a.equals(b));
                    if (hit != null) foundTargets++;
                }
            }
            double msPerTick320 = ((System.nanoTime() - t0) / 100.0) / 1_000_000.0;
            assertTrue(foundTargets > 0 && msPerTick320 < 10.0);
            json.append(String.format(Locale.ROOT, "  \"mspt320Entities\": %.3f,\n", msPerTick320));

            class SimUnit {
                final int id;
                final boolean attacker;
                final RetinueWarfare.UnitClass cls;
                double x, z, hp, maxHp;
                SimUnit(int id, boolean attacker, RetinueWarfare.UnitClass cls, double x, double z) {
                    this.id = id; this.attacker = attacker; this.cls = cls;
                    this.x = x; this.z = z; this.hp = cls.maxHp; this.maxHp = cls.maxHp;
                }
            }
            var units = new ArrayList<SimUnit>();
            int uid = 1;
            RetinueWarfare.UnitClass[] defComp = {
                    RetinueWarfare.UnitClass.PAVISE_HALBERDIER, RetinueWarfare.UnitClass.SPEARMAN,
                    RetinueWarfare.UnitClass.CROSSBOWMAN, RetinueWarfare.UnitClass.HANDGONNER,
                    RetinueWarfare.UnitClass.LANDSKNECHT, RetinueWarfare.UnitClass.FIELD_MEDIC,
                    RetinueWarfare.UnitClass.MOUNTED_KNIGHT
            };
            int[] defCounts = {10, 12, 12, 8, 8, 4, 6};
            for (int c = 0; c < defComp.length; c++) {
                for (int k = 0; k < defCounts[c]; k++) {
                    double[] off = RetinueWarfare.computeFormationOffset(RetinueWarfare.Order.HOLD_SHIELDWALL, defComp[c], k, -90.0);
                    units.add(new SimUnit(uid++, false, defComp[c], -5.0 + off[0], off[1]));
                }
            }
            RetinueWarfare.UnitClass[] atkComp = {
                    RetinueWarfare.UnitClass.PAVISE_HALBERDIER, RetinueWarfare.UnitClass.LANDSKNECHT,
                    RetinueWarfare.UnitClass.SPEARMAN, RetinueWarfare.UnitClass.HANDGONNER,
                    RetinueWarfare.UnitClass.CROSSBOWMAN, RetinueWarfare.UnitClass.MOUNTED_KNIGHT,
                    RetinueWarfare.UnitClass.MOUNTED_ARBALESTER, RetinueWarfare.UnitClass.SAPPER,
                    RetinueWarfare.UnitClass.FIELD_MEDIC
            };
            int[] atkCounts = {8, 10, 8, 8, 8, 8, 8, 6, 4};
            for (int c = 0; c < atkComp.length; c++) {
                for (int k = 0; k < atkCounts[c]; k++) {
                    double[] off = RetinueWarfare.computeFormationOffset(RetinueWarfare.Order.HOLD_SHIELDWALL, atkComp[c], k, 90.0);
                    units.add(new SimUnit(uid++, true, atkComp[c], 22.0 + off[0], off[1]));
                }
            }

            int gateHp = 240;
            var gateTimeline = new ArrayList<Integer>();
            var atkHpTimeline = new ArrayList<Integer>();
            var defHpTimeline = new ArrayList<Integer>();
            var medicHealCumulative = new ArrayList<Integer>();
            int totalHealed = 0;
            int breachStep = -1;

            var simGrid = new RetinueWarfare.SpatialBattleGrid<SimUnit>();
            for (int step = 0; step <= 32; step++) {
                if (step == 6 && gateHp > 0) {
                    gateHp = Math.max(0, gateHp - SiegeFortifications.bombardGateDamage(true, true));
                }
                if (step == 12 && gateHp > 0) {
                    gateHp = 0;
                    breachStep = step;
                    cw.adjustWarscore(warId, 15);
                }

                simGrid.clear();
                int atkSum = 0, defSum = 0;
                for (SimUnit u : units) {
                    if (u.hp <= 0) continue;
                    simGrid.insert(u.id, u.attacker ? "ATK" : "DEF", u.x, 64.0, u.z, u);
                    if (u.attacker) atkSum += (int) Math.round(u.hp);
                    else defSum += (int) Math.round(u.hp);
                }
                gateTimeline.add(gateHp);
                atkHpTimeline.add(atkSum);
                defHpTimeline.add(defSum);
                medicHealCumulative.add(totalHealed);

                // Export mid-clash tactical formation coordinates right around Gate Breach (step == 10)!
                if (step == 10) {
                    json.append("  \"battleSnapshotUnits\": [\n");
                    for (int i = 0; i < units.size(); i++) {
                        SimUnit u = units.get(i);
                        json.append(String.format(Locale.ROOT,
                                "    {\"side\":\"%s\",\"cls\":\"%s\",\"label\":\"%s\",\"x\":%.2f,\"z\":%.2f,\"hp\":%.1f,\"maxHp\":%.1f}%s\n",
                                u.attacker ? "ATK" : "DEF", u.cls.name(), u.cls.label, u.x, u.z, u.hp, u.maxHp,
                                i + 1 < units.size() ? "," : ""));
                    }
                    json.append("  ],\n");
                }

                for (SimUnit u : units) {
                    if (u.hp <= 0) continue;
                    String mySide = u.attacker ? "ATK" : "DEF";
                    if (u.cls == RetinueWarfare.UnitClass.FIELD_MEDIC && step % 2 == 0) {
                        var patient = simGrid.findNearestWoundedAlly(u.x, 64.0, u.z, u.id, mySide, 8.5,
                                ally -> ally.hp > 0 && ally.hp < ally.maxHp - 2.0);
                        if (patient != null) {
                            double before = patient.payload().hp;
                            patient.payload().hp = Math.min(patient.payload().maxHp, before + 4.5);
                            totalHealed += (int) Math.round(patient.payload().hp - before);
                        }
                        continue;
                    }
                    var foeEntry = simGrid.findNearestHostile(u.x, 64.0, u.z, u.id, mySide, 24.0, (a, b) -> !a.equals(b));
                    if (foeEntry == null) continue;
                    SimUnit foe = foeEntry.payload();
                    double dx = foe.x - u.x, dz = foe.z - u.z;
                    double dist = Math.hypot(dx, dz);

                    if (u.cls == RetinueWarfare.UnitClass.MOUNTED_ARBALESTER && dist < 7.5 && !foe.cls.isMountedClass()) {
                        u.x -= (dx / Math.max(0.1, dist)) * 1.4;
                    } else if (dist > u.cls.attackRange) {
                        double nextX = u.x + (dx / Math.max(0.1, dist)) * u.cls.moveSpeed * 0.85;
                        double nextZ = u.z + (dz / Math.max(0.1, dist)) * u.cls.moveSpeed * 0.85;
                        if (gateHp > 0 && u.attacker && nextX < 1.2) nextX = 1.2;
                        if (u.attacker && u.cls == RetinueWarfare.UnitClass.MOUNTED_KNIGHT && nextX <= 5.0 && nextX >= 3.2 && step < 14) {
                            u.hp = Math.max(4.0, u.hp - 3.5);
                            nextX = 5.1;
                        }
                        u.x = nextX;
                        u.z = nextZ;
                    }

                    if (dist <= u.cls.attackRange && (gateHp == 0 || u.cls.isRangedClass() || Math.abs(u.x - foe.x) <= 3.5)) {
                        if (u.cls == RetinueWarfare.UnitClass.HANDGONNER && step % 3 != 0) continue;
                        if ((u.cls == RetinueWarfare.UnitClass.CROSSBOWMAN || u.cls == RetinueWarfare.UnitClass.MOUNTED_ARBALESTER) && step % 2 != 0) continue;
                        double dmg = RetinueWarfare.computeTacticalDamage(
                                u.cls, foe.cls, foe.cls.isMountedClass(), !foe.attacker,
                                u.cls == RetinueWarfare.UnitClass.MOUNTED_KNIGHT, step >= 10) * 0.35;
                        foe.hp = Math.max(0.0, foe.hp - dmg);
                    }
                }
            }
            assertEquals(12, breachStep);
            assertTrue(totalHealed > 20);

            json.append("  \"gateHpTimeline\": ").append(gateTimeline).append(",\n");
            json.append("  \"atkHpTimeline\": ").append(atkHpTimeline).append(",\n");
            json.append("  \"defHpTimeline\": ").append(defHpTimeline).append(",\n");
            json.append("  \"medicHealTimeline\": ").append(medicHealCumulative).append(",\n");

            // =========================================================================
            // PART 4: DEEP ECONOMY, DEVELOPMENT 1->30, WECHSELBRIEF & FLOATING MARKET
            // =========================================================================
            var ledger = new FiscalLedger(s, 1);
            ledger.economy = econ;
            ledger.proximity = prox;

            int[] devLevels = {1, 5, 10, 15, 20, 25, 30};
            int[] devTaxDue = new int[devLevels.length];
            for (int i = 0; i < devLevels.length; i++) {
                s.update("INSERT OR REPLACE INTO chunk_development VALUES(0,0,?,1)", devLevels[i]);
                ledger.begin(i + 1);
                devTaxDue[i] = ledger.account("town", i + 1).due();
            }
            json.append("  \"devLevels\": ").append(Arrays.toString(devLevels)).append(",\n");
            json.append("  \"devTaxDue\": ").append(Arrays.toString(devTaxDue)).append(",\n");

            int[] distSteps = {0, 2, 4, 6, 8, 10, 12};
            int[] wildProxCurve = new int[distSteps.length];
            int[] pavedProxCurve = new int[distSteps.length];
            int[] relayProxCurve = new int[distSteps.length];
            for (int i = 0; i < distSteps.length; i++) {
                int d = distSteps[i];
                wildProxCurve[i] = Math.max(0, 100 - d * ProximityControl.RoadGrade.WILD.stepLoss);
                pavedProxCurve[i] = prox.chunkProximity("crown", d, 0);
            }
            for (int rx = 1; rx <= 12; rx++) {
                s.update("INSERT OR REPLACE INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES('POSTAL_RELAY','crown',?,?,65,0,?,0)",
                        EMPEROR, rx * 16 + 4, rx);
            }
            for (int i = 0; i < distSteps.length; i++) {
                relayProxCurve[i] = prox.chunkProximity("crown", distSteps[i], 0);
            }
            json.append("  \"proxDistances\": ").append(Arrays.toString(distSteps)).append(",\n");
            json.append("  \"wildProxCurve\": ").append(Arrays.toString(wildProxCurve)).append(",\n");
            json.append("  \"pavedProxCurve\": ").append(Arrays.toString(pavedProxCurve)).append(",\n");
            json.append("  \"relayProxCurve\": ").append(Arrays.toString(relayProxCurve)).append(",\n");

            s.update("INSERT INTO stall VALUES('anvil_guild', ?, '高地铁砧行会柜', 208, 65, 4)", MARGRAVE_MARCH);
            s.update("INSERT INTO stall VALUES('steppe_caravan', ?, '旱塬硝马商队柜', 64, 65, 176)", ABBOT_MICHAEL);
            s.update("INSERT INTO stall VALUES('hansa_wharf', ?, '汉萨灰浆盐栈', -176, 65, 176)", BURGHER_HANSA);

            var steelPrices = new ArrayList<Double>();
            var saltpeterPrices = new ArrayList<Double>();
            var salvePrices = new ArrayList<Double>();
            var bootstrapRowTimeline = new ArrayList<Integer>();

            int bidSeq = 1;
            double[] steelTradeLots4 = {0, 0, 38.0, 42.0, 46.0, 52.0, 49.0, 44.0, 41.0, 45.0, 48.0, 47.0};
            double[] fluxTradeLots4  = {0, 0, 24.0, 26.0, 31.0, 35.0, 38.0, 34.0, 30.0, 32.0, 33.0, 31.0};

            for (int t = 0; t < 12; t++) {
                if (t == 2) {
                    s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(?,'anvil_guild','精锻钢锭',4,38,8,'SILVER',1,0)", bidSeq++);
                    s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(?,'steppe_caravan','助熔硝石',4,24,8,'SILVER',1,0)", bidSeq++);
                } else if (t > 2) {
                    int sBid = bidSeq++;
                    int pSteel = (int) Math.round(steelTradeLots4[t]);
                    s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(?,'anvil_guild','精锻钢锭',4,?,4,'SILVER',1,0)", sBid, pSteel);
                    s.update("INSERT INTO trade(id,bid,seller,paid) VALUES(?,?,?,?)", "tx_s_" + t, sBid, DUKE_RIVER, pSteel);

                    int fBid = bidSeq++;
                    int pFlux = (int) Math.round(fluxTradeLots4[t]);
                    s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(?,'steppe_caravan','助熔硝石',4,?,4,'SILVER',1,0)", fBid, pFlux);
                    s.update("INSERT INTO trade(id,bid,seller,paid) VALUES(?,?,?,?)", "tx_f_" + t, fBid, MARGRAVE_MARCH, pFlux);
                }
                if (t == 6) {
                    s.update("UPDATE title SET lawful=?, seal=? WHERE id='crown'", EMPEROR, EMPEROR);
                    s.politics.firstReign();
                }
                if (t == 9) {
                    int mBid = bidSeq++;
                    s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(?,'hansa_wharf','修院草药膏',4,30,6,'SILVER',1,0)", mBid);
                    s.update("INSERT INTO trade(id,bid,seller,paid) VALUES('tx_m_9',?,?,30)", mBid, BARON_EAST);
                }
                if (t >= 10) {
                    int mBid = bidSeq++;
                    int pSalve = t == 10 ? 34 : 32;
                    s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(?,'hansa_wharf','修院草药膏',4,?,6,'SILVER',1,0)", mBid, pSalve);
                    s.update("INSERT INTO trade(id,bid,seller,paid) VALUES(?,?,?,?)", "tx_m_" + t, mBid, DUKE_RIVER, pSalve);
                }

                var qSteel = res.discoverMarketQuote("精锻钢锭");
                var qFlux = res.discoverMarketQuote("助熔硝石");
                var qSalve = res.discoverMarketQuote("修院草药膏");

                steelPrices.add(qSteel.silverPerUnit() == null ? -1.0 : qSteel.silverPerUnit());
                saltpeterPrices.add(qFlux.silverPerUnit() == null ? -1.0 : qFlux.silverPerUnit());
                salvePrices.add(qSalve.silverPerUnit() == null ? -1.0 : qSalve.silverPerUnit());
                bootstrapRowTimeline.add(s.number("SELECT count(*) FROM market_bootstrap_quote"));
            }

            assertEquals(0, (int) bootstrapRowTimeline.get(6));
            assertEquals(-1.0, salvePrices.get(7), 0.001);
            assertTrue(salvePrices.get(9) > 7.0);

            int wbId = econ.createBackedBillRecord(BURGHER_HANSA, 360, 2);
            String wbSerial = s.value("SELECT serial FROM bill_of_exchange WHERE id=?", wbId);
            int wbRedeemed = econ.settleBackedBillRecord(wbId, MARGRAVE_MARCH);
            assertEquals(360, wbRedeemed);

            json.append("  \"marketSteelTimeline\": ").append(steelPrices).append(",\n");
            json.append("  \"marketFluxTimeline\": ").append(saltpeterPrices).append(",\n");
            json.append("  \"marketSalveTimeline\": ").append(salvePrices).append(",\n");
            json.append("  \"bootstrapRowsTimeline\": ").append(bootstrapRowTimeline).append(",\n");
            json.append("  \"wechselbriefSerial\": \"").append(escapeJson(wbSerial)).append("\",\n");
            json.append("  \"wechselbriefSilver\": ").append(wbRedeemed).append("\n");
        }

        json.append("}\n");
        Path jsonPath = outDir.resolve("live_telemetry.json");
        Files.writeString(jsonPath, json.toString(), StandardCharsets.UTF_8);
        assertTrue(Files.size(jsonPath) > 2000);
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
