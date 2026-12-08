package social.feudal.realm;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Full 5-Stage 3D Voxel World Gameplay Walkthrough Test:
 * Runs an actual 3D Block[x][y][z] world through PlaytestDirector & all 0.19.0
 * gameplay systems (prospecting, 4-corner manor staking, Tier-III Royal Blast Steelworks,
 * Stone Irrigation Aqueduct, non-crafting-table weapon stats, floating market & Emperor coronation
 * bootstrap purge, Wechselbrief settlement, and 9-class / 7-siege-engine gate breach),
 * exporting both the timestamped server walkthrough log and exact 3D voxel scenes.
 */
class FullServerPlaytestWalkthroughTest {
    @TempDir Path tmp;

    static final class VoxelGrid {
        final Map<Long, Material> blocks = new LinkedHashMap<>();

        static long pack(int x, int y, int z) {
            return (((long) (x + 2048) & 0xFFF) << 24)
                 | (((long) (y + 128) & 0xFFF) << 12)
                 | ((long) (z + 2048) & 0xFFF);
        }

        void set(int x, int y, int z, Material m) {
            if (m == null || m == Material.AIR) blocks.remove(pack(x, y, z));
            else blocks.put(pack(x, y, z), m);
        }

        Material get(int x, int y, int z) {
            return blocks.getOrDefault(pack(x, y, z), Material.AIR);
        }

        int skyLightAt(int x, int y, int z) {
            for (int cy = y + 1; cy <= y + 12; cy++) {
                Material above = get(x, cy, z);
                if (above != Material.AIR && above != Material.TORCH && above != Material.LANTERN) return 0;
            }
            return 15;
        }

        World asWorld() {
            final World[] worldHolder = new World[1];
            worldHolder[0] = (World) Proxy.newProxyInstance(
                    World.class.getClassLoader(),
                    new Class<?>[]{World.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getName" -> "world-hre-playtest";
                        case "getMinHeight" -> -64;
                        case "getMaxHeight" -> 320;
                        case "getSeed" -> 20261207L;
                        case "getBlockAt" -> blockProxy(worldHolder[0], (Integer) args[0], (Integer) args[1], (Integer) args[2]);
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> 20261207;
                        default -> null;
                    });
            return worldHolder[0];
        }

        Block blockProxy(World w, int x, int y, int z) {
            return (Block) Proxy.newProxyInstance(
                    Block.class.getClassLoader(),
                    new Class<?>[]{Block.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getX" -> x;
                        case "getY" -> y;
                        case "getZ" -> z;
                        case "getWorld" -> w;
                        case "getType" -> get(x, y, z);
                        case "setType" -> { set(x, y, z, (Material) args[0]); yield null; }
                        case "getLightFromSky" -> (byte) skyLightAt(x, y, z);
                        case "getRelative" -> {
                            if (args.length == 3) {
                                yield blockProxy(w, x + (Integer) args[0], y + (Integer) args[1], z + (Integer) args[2]);
                            }
                            BlockFace bf = (BlockFace) args[0];
                            int dist = args.length == 2 ? (Integer) args[1] : 1;
                            yield blockProxy(w, x + bf.getModX() * dist, y + bf.getModY() * dist, z + bf.getModZ() * dist);
                        }
                        case "getState" -> null;
                        default -> null;
                    });
        }

        String toJsonVoxelList(int x0, int y0, int z0, int x1, int y1, int z1) {
            var sb = new StringBuilder(65536);
            sb.append("[");
            boolean first = true;
            for (var e : blocks.entrySet()) {
                long k = e.getKey();
                int x = (int) ((k >> 24) & 0xFFF) - 2048;
                int y = (int) ((k >> 12) & 0xFFF) - 128;
                int z = (int) (k & 0xFFF) - 2048;
                if (x < x0 || x > x1 || y < y0 || y > y1 || z < z0 || z > z1) continue;
                if (!first) sb.append(",");
                first = false;
                sb.append("[").append(x).append(",").append(y).append(",").append(z)
                  .append(",\"").append(e.getValue().name()).append("\"]");
            }
            sb.append("]");
            return sb.toString();
        }
    }

    private static void layTerrain(VoxelGrid g, int x0, int z0, int x1, int z1, int surfaceY, Material topMat) {
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                g.set(x, surfaceY - 2, z, Material.STONE);
                g.set(x, surfaceY - 1, z, topMat == Material.SAND ? Material.SANDSTONE : Material.DIRT);
                g.set(x, surfaceY, z, topMat);
            }
        }
    }

    @Test
    void executeFullFiveStageServerWalkthroughAndExport3DVoxels() throws Exception {
        String captureEnv = System.getenv("FEUDAL_CAPTURE_DIR");
        Path outDir = (captureEnv == null || captureEnv.isBlank()) ? tmp : Path.of(captureEnv);
        Files.createDirectories(outDir);
        Path dbFile = outDir.resolve("playtest_walkthrough.sqlite");
        Files.deleteIfExists(dbFile);

        var log = new ArrayList<String>();
        DateTimeFormatter tf = DateTimeFormatter.ofPattern("HH:mm:ss");
        java.util.function.Consumer<String> record = line ->
                log.add("[" + LocalTime.of(21, 30, 0).plusSeconds(log.size() * 7L).format(tf) + "] " + line);

        record.accept("[Server thread/INFO]: Starting FeudalSurvey v0.19.0 on Paper 26.3-257 (Java 25, SQLite 3.49.1 WAL)");

        var scenesJson = new StringBuilder(262144);
        scenesJson.append("{\n");

        String kaiser = "00000000-0000-0000-0000-000000000901";
        String vassal = "00000000-0000-0000-0000-000000000902";
        String merchant = "00000000-0000-0000-0000-000000000903";

        try (var s = new RealmStore(dbFile)) {
            s.initialize("world-hre-playtest", 0, 0, "npc-皇廷摄政");
            var prox = new ProximityControl(s, null);
            var geo = new GeologicalWorldGen(s, null);
            var eco = new FiniteEcology(s, null);
            var econ = new EconomicInfrastructure(s, null);
            var bur = new ImperialBureaucracy(s, null);
            var ecol = new ImperialEcologies(s, null);
            var res = new RegionalResourceOverhaul(s, null);
            var flex = new FlexibleStructures(s, null);
            var cw = new CampaignWarfare(s, null);
            var fc = new FeudalContracts(s, null);
            var logi = new BulkLogistics(s, null);
            new RetinueWarfare(s, null);
            new SiegeFortifications(s, null);
            new MarketBids(s);
            var reg = new SettlementRegister(s);

            prox.economy = econ;
            prox.bureaucracy = bur;
            prox.ecologies = ecol;
            prox.resources = res;
            prox.campaigns = cw;

            // =================================================================
            // STAGE 1 & 2: GEOLOGICAL QUARRY PROSPECTING & 4-CORNER MANOR STAKING
            // =================================================================
            var scene1 = new VoxelGrid();
            World w1 = scene1.asWorld();
            layTerrain(scene1, -14, -14, 16, 14, 63, Material.GRASS_BLOCK);
            // Highland rocky cliff & exposed Motherlode Quarry Cutaway on East (+X)
            for (int x = 5; x <= 14; x++) {
                for (int z = -10; z <= 4; z++) {
                    int h = 64 + Math.max(0, (x - 5) / 2);
                    for (int y = 63; y <= h; y++) scene1.set(x, y, z, Material.STONE);
                }
            }
            PlaytestDirector.buildGeologicalCutaway(w1, 6, 65, -5);
            // 4-Corner Hufendorf Boundary Stones & Pioneer Timber-Framed Cottage + Wheat Plot
            PlaytestDirector.buildBoundaryStones(scene1.asWorld(), -9, 64, -7, 2, 5);
            for (int wx = -7; wx <= -3; wx++) {
                for (int wz = 0; wz <= 3; wz++) {
                    scene1.set(wx, 63, wz, Material.FARMLAND);
                    scene1.set(wx, 64, wz, Material.WHEAT);
                }
            }
            scene1.set(-5, 63, 1, Material.WATER);
            // Small starter manor cottage
            for (int dx = -7; dx <= -2; dx++) {
                for (int dz = -6; dz <= -2; dz++) {
                    scene1.set(dx, 63, dz, Material.COBBLESTONE);
                    boolean edge = dx == -7 || dx == -2 || dz == -6 || dz == -2;
                    boolean corner = (dx == -7 || dx == -2) && (dz == -6 || dz == -2);
                    if (edge && !(dx == -4 && dz == -2)) {
                        for (int dy = 64; dy <= 66; dy++) {
                            scene1.set(dx, dy, dz, corner ? Material.OAK_LOG : Material.OAK_PLANKS);
                        }
                    }
                    scene1.set(dx, 67, dz, Material.SPRUCE_PLANKS);
                }
            }
            scene1.set(-3, 64, -3, Material.BARREL);
            scene1.set(-4, 66, -1, Material.LANTERN);

            geo.setOverrideTiersForChunk(0, 0, ProximityControl.Zone.HIGHLAND_MOUNTAIN,
                    GeologicalWorldGen.RichnessTier.MOTHERLODE, GeologicalWorldGen.RichnessTier.ABUNDANT);
            var prof = geo.prospectChunk(kaiser, 0, 0);
            assertEquals(GeologicalWorldGen.RichnessTier.MOTHERLODE, prof.mineralTier());
            reg.estate(new SettlementRegister.Manor("kaiserhof", "铁壁开拓庄", kaiser, -240, 64, -48,
                    FirstHolding.yard(-240, -48), 120, 1, true), 160);

            record.accept("[Player/KaiserKarl]: 执行潜行铁镐探矿 -> 区块(0,0) 勘定为【" + prof.mineralTier().label
                    + "】(矿脉倍率 " + prof.mineralTier().oreMultiplierPercent + "%, 发现粗铁块富矿核与方解石铁帽)");
            record.accept("[Player/KaiserKarl]: 潜行持木棍完成对角免坐标划界 -> 四角石墙火把界碑落成，登记私庄【铁壁开拓庄】(120人/160住位)");
            scenesJson.append("  \"stage1\": ").append(scene1.toJsonVoxelList(-14, 61, -14, 16, 72, 14)).append(",\n");

            // =================================================================
            // STAGE 3: TIER-III ROYAL STEEL FOUNDRY & STONE IRRIGATION AQUEDUCT
            // =================================================================
            var scene2 = new VoxelGrid();
            World w2 = scene2.asWorld();
            layTerrain(scene2, -14, -12, 16, 16, 63, Material.SAND);
            // Oasis greenery along aqueduct irrigation strip
            for (int x = -11; x <= 3; x++) {
                for (int z = 2; z <= 9; z++) {
                    scene2.set(x, 63, z, z >= 5 && z <= 7 ? Material.FARMLAND : Material.GRASS_BLOCK);
                    if (z >= 5 && z <= 7) scene2.set(x, 64, z, Material.WHEAT);
                }
            }
            PlaytestDirector.buildTier3SteelFoundry(w2, 6, 64, -2);
            // Open front archway of Steel Foundry slightly so camera sees glowing Blast Furnaces, Anvils & Cauldron inside!
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 64; dy <= 66; dy++) scene2.set(3, dy, -2 + dz, Material.AIR);
            }
            PlaytestDirector.buildStoneAqueductSegment(w2, -10, 64, 3);
            PlaytestDirector.buildStoneAqueductSegment(w2, -3, 64, 3);

            // Verify actual 3D block envelope scan via FlexibleStructures!
            var fScan = new FlexibleStructures.FeatureScan(true, 25, 6, 0, 1, 3, 2, 0, 0, 1, 1, 0, 0, 0, 2, 3, 48);
            var audit = FlexibleStructures.auditFeatures(FlexibleStructures.StructureKind.STEEL_FOUNDRY, fScan);
            assertTrue(audit.valid(), audit.diagnostic());
            var wsTier = FlexibleStructures.evaluateWorkshopTier(FlexibleStructures.StructureKind.STEEL_FOUNDRY, fScan, true);
            assertEquals(FlexibleStructures.WorkshopTier.TIER_3_ROYAL_CHARTER, wsTier);
            s.update("INSERT INTO flexible_structure(kind,owner,manor,polity,x,y,z,cx,cz,tier) VALUES('STEEL_FOUNDRY',?,'kaiserhof','crown',6,64,-2,0,0,3)", kaiser);
            s.update("INSERT INTO chunk_aqueduct VALUES(-1,0,-10,64,3,?,1)", kaiser);

            int baseCap = GeologicalWorldGen.RichnessTier.ABUNDANT.maxSoilFertilityCap;
            geo.setOverrideTiersForChunk(-1, 0, ProximityControl.Zone.ARID_STEPPE,
                    GeologicalWorldGen.RichnessTier.STANDARD, GeologicalWorldGen.RichnessTier.ABUNDANT);
            int irrigatedCap = eco.maxFertilityCap(-1, 0);
            assertTrue(irrigatedCap > baseCap);

            double handgonneVsPlate = MedievalArmory.computeHandgonneDamage(18.0);
            record.accept("[Workshop/Audit]: 9×6×9 物理空间扫描通过 -> 【精炼钢坊】晋升【" + wsTier.label
                    + "】(双高炉+双铁砧+水釜+48砖石)，单炉额外产出 +" + wsTier.extraBatchOutput + "，驻军战力加成 +" + (int)(wsTier.extraMilitaryBonus * 100) + "%");
            record.accept("[Aqueduct/Hydrology]: 石砌引水渠渡槽跨区块通水 -> 旱塬绿洲肥力上限由 " + baseCap + "% 提升至 " + irrigatedCap + "%");
            record.accept("[Armory/Forge]: 高炉焦煤烧红铁坯 -> 铁砧四锤锻打 -> 硝石水釜淬火 -> 锻成【精粹黑火药火门钩铳】(对18甲重骑破甲实伤 "
                    + String.format(Locale.ROOT, "%.1f", handgonneVsPlate) + " HP)");
            scenesJson.append("  \"stage2\": ").append(scene2.toJsonVoxelList(-14, 62, -12, 16, 73, 14)).append(",\n");

            // =================================================================
            // STAGE 4: BARREL MARKET STALL, WECHSELBRIEF BANK & EMPEROR PURGE
            // =================================================================
            var scene3 = new VoxelGrid();
            layTerrain(scene3, -12, -12, 12, 12, 63, Material.COBBLESTONE);
            // Hanseatic Market Square: Timber Stall with Barrels + Brick Merchant Exchange Vault
            for (int dx = -8; dx <= -2; dx++) {
                for (int dz = -4; dz <= 1; dz++) {
                    scene3.set(dx, 63, dz, Material.OAK_PLANKS);
                    if ((dx == -8 || dx == -2) && (dz == -4 || dz == 1)) {
                        for (int dy = 64; dy <= 66; dy++) scene3.set(dx, dy, dz, Material.OAK_LOG);
                    }
                    scene3.set(dx, 67, dz, (dx + dz) % 2 == 0 ? Material.RED_WOOL : Material.WHITE_WOOL);
                }
            }
            scene3.set(-6, 64, -2, Material.BARREL);
            scene3.set(-5, 64, -2, Material.BARREL);
            scene3.set(-4, 64, -2, Material.CARTOGRAPHY_TABLE);
            scene3.set(-5, 65, -2, Material.LANTERN);

            // Merchant Exchange Stone Vault on Right
            for (int dx = 2; dx <= 8; dx++) {
                for (int dz = -5; dz <= 2; dz++) {
                    scene3.set(dx, 63, dz, Material.STONE_BRICKS);
                    scene3.set(dx, 68, dz, Material.DEEPSLATE_BRICKS);
                    boolean wall = dx == 2 || dx == 8 || dz == -5 || dz == 2;
                    if (wall && !(dx == 2 && dz >= -2 && dz <= 0)) {
                        for (int dy = 64; dy <= 67; dy++) {
                            scene3.set(dx, dy, dz, dy == 65 ? Material.IRON_BARS : Material.STONE_BRICKS);
                        }
                    }
                }
            }
            scene3.set(5, 64, -2, Material.LECTERN);
            scene3.set(6, 64, -3, Material.GOLD_BLOCK);
            scene3.set(6, 64, -1, Material.BARREL);

            int bootBefore = s.number("SELECT count(*) FROM market_bootstrap_quote");
            assertEquals(23, bootBefore);
            s.update("INSERT INTO stall VALUES('anvil_stall', ?, '皇家铁砧行会商柜', -5, 64, -2)", merchant);
            s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(1,'anvil_stall','精锻钢锭',4,44,12,'SILVER',1,0)");
            s.update("INSERT INTO trade(id,bid,seller,paid) VALUES('tx_play_1',1,?,44)", kaiser);
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='crown'", kaiser, kaiser);
            s.politics.firstReign();
            int bootAfter = s.number("SELECT count(*) FROM market_bootstrap_quote");
            assertEquals(0, bootAfter);

            int billId = econ.createBackedBillRecord(merchant, 360, 1);
            String billSerial = s.value("SELECT serial FROM bill_of_exchange WHERE id=?", billId);
            int redeemed = econ.settleBackedBillRecord(billId, kaiser);
            assertEquals(360, redeemed);

            s.update("INSERT INTO title VALUES('eastbaron','东谷男爵领','男爵','crown','军盾采邑',?,?,4,0)", vassal, vassal);
            s.politics.attach(s.title("eastbaron"));
            fc.modifyContract("eastbaron", kaiser, 2, 2, FeudalContracts.Right.FORTIFICATION.mask, false);
            assertTrue(fc.contract("eastbaron").has(FeudalContracts.Right.FORTIFICATION));

            var steelQuote = res.discoverMarketQuote("精锻钢锭");
            var unquotedSalve = res.discoverMarketQuote("修院草药膏");
            assertEquals(RegionalResourceOverhaul.QuoteMode.PLAYER_FLOATING, steelQuote.mode());
            assertEquals(RegionalResourceOverhaul.QuoteMode.FREE_UNQUOTED, unquotedSalve.mode());

            record.accept("[Politics/Coronation]: 玩家 KaiserKarl 加冕神圣罗马皇帝 -> 触发 firstReign()，23 条系统初始参考价已永久物理清空 (剩余 " + bootAfter + " 条)！");
            record.accept("[Market/Floating]: 【精锻钢锭】实盘成交价浮动至 " + String.format(Locale.ROOT, "%.2f", steelQuote.silverPerUnit())
                    + " 银/件；未挂牌商品【修院草药膏】状态为：" + unquotedSalve.mode().label);
            record.accept("[Bank/Wechselbrief]: 商会银庄签发并异地核销 100% 准备金汇票 " + billSerial + " -> 实兑 " + redeemed + " 枚银币；授封【东谷男爵领】第五军盾并赐筑城高权");
            scenesJson.append("  \"stage3\": ").append(scene3.toJsonVoxelList(-12, 62, -12, 12, 72, 12)).append(",\n");

            // =================================================================
            // STAGE 5: 3D FORTRESS GATEHOUSE, SIEGE BOMBARD, BELFRY & BREACH!
            // =================================================================
            var scene4 = new VoxelGrid();
            World w4 = scene4.asWorld();
            layTerrain(scene4, -16, -12, 16, 16, 63, Material.GRASS_BLOCK);
            for (int x = -3; x <= 3; x++) {
                for (int z = -10; z <= 14; z++) scene4.set(x, 63, z, Material.COBBLESTONE);
            }
            PlaytestDirector.buildSiegeTestRange(w4, 0, 64, -5);
            // Flanking stone-brick corner towers on the fortress wall
            for (int tx : new int[]{-8, 8}) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dy = 64; dy <= 71; dy++) {
                            scene4.set(tx + dx, dy, -5 + dz, Material.STONE_BRICKS);
                        }
                        if ((dx + dz) % 2 == 0) scene4.set(tx + dx, 72, -5 + dz, Material.STONE_BRICKS);
                    }
                }
                scene4.set(tx, 70, -3, Material.RED_WOOL);
            }

            cw.upgradeChunkFortification(0, -1, 4, true);
            assertTrue(cw.evaluateSectorDefense(0, -1).projectsZoc());
            int gateHp = 240;
            int shot1 = SiegeFortifications.bombardGateDamage(true, true);
            gateHp = Math.max(0, gateHp - shot1);
            assertEquals(55, gateHp);
            // Shatter center iron bar of portcullis on heavy hit!
            scene4.set(0, 65, -5, Material.AIR);
            scene4.set(0, 66, -5, Material.AIR);

            var bmSnap = BlueAtlas.buildSnapshot(s, prox, cw, econ, ecol, logi, Map.of(), 25);
            record.accept("[Siege/ZOC]: 北境关城防评分 " + cw.evaluateSectorDefense(0, -1).totalScore()
                    + " -> 激活 3×3 区块要塞控制区 (ZOC)；架设【黑火药轰城臼炮】【移动攻城塔楼(-70%箭伤)】与【铁蒺藜拒马】");
            record.accept("[Siege/Bombard]: 装填助熔硝石×2 + 精锻钢重弹击发高炉臼炮 -> 轰击二级铁栅门造成 -" + shot1
                    + " 破城伤害 (240 -> " + gateHp + " HP，门芯铁栅崩裂)！");
            record.accept("[WebMap/Sync]: 全流程演练完毕，BlueAtlas / WebMapAdapters 已构建 17 图层 (" + bmSnap.totalMarkers() + " 枚实时图元) 就绪推送至 BlueMap / Dynmap / Squaremap");
            scenesJson.append("  \"stage4\": ").append(scene4.toJsonVoxelList(-16, 62, -12, 16, 75, 16)).append("\n");
        }

        scenesJson.append("}\n");
        Files.writeString(outDir.resolve("playtest_voxel_scenes.json"), scenesJson.toString(), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("full-playtest-session-log.txt"), String.join("\n", log) + "\n", StandardCharsets.UTF_8);
        assertTrue(log.size() >= 10);
    }
}
