package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkPopulateEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import static social.feudal.ui.Menus.*;

/**
 * Overhauls Vanilla Minecraft Map & Chunk Generation to physically match Regional Biome Differentiation
 * and introduces 5-Tier Spatial Resource Richness (Barren -> Sparse -> Standard -> Abundant -> Motherlode):
 * - Runs at EventPriority.LOWEST on ChunkPopulateEvent (strictly BEFORE MineralRegister snapshots mineral_map!),
 *   using zero-physics ChunkSnapshot scanning + targeted block replacement (<1.5ms/chunk, 20.0 TPS safe).
 * - Strips 85%-96% of non-native vanilla underground ores into host rock (STONE/DEEPSLATE/TUFF), ending
 *   vanilla's homogeneous "mine iron and gold everywhere" survival loop at the world-generation level.
 * - Physically generates clustered Native Regional Ore Lodes (Highland Magnetite Iron & Anthracite Coal seams
 *   with gossan outcrops; Arid Gold-Quartz, Malachite Copper & Saltpeter Evaporite crusts; Coastal Shell-Marl
 *   & Clay shoals; River-Plains Alluvial Wild-Grain & Loam basins; Woodland Primeval Humus & Heartwood).
 * - Drives both Mineral Vein Richness (25% -> 230%) and Soil/Forestry Fertility Ceilings (50% -> 130%),
 *   discoverable in-world via diegetic Pickaxe geological prospecting (/realm prospect) and plotted on maps.
 */
public final class GeologicalWorldGen implements Listener {
    public enum RichnessTier {
        BARREN("贫瘠荒脉", 25, 50, 45, "岩层枯竭碎裂、土薄砂砾，矿农产出极微"),
        SPARSE("稀薄贫壤", 60, 75, 75, "矿脉零星短浅、地力偏薄，仅堪勉强糊口"),
        STANDARD("寻常水土", 100, 100, 100, "岩脉规整、水土适中，合乎常年定额"),
        ABUNDANT("丰饶富脉", 155, 115, 135, "原生矿带富集、沃野千里，兵家必争膏腴"),
        MOTHERLODE("王脉膏腴", 230, 130, 175, "罕世巨型主矿脉与冲积黑土盆地，足以支撑霸权！");

        public final String label;
        public final int oreMultiplierPercent;
        public final int maxSoilFertilityCap;
        public final int ecologyCapPercent;
        public final String summary;

        RichnessTier(String label, int oreMultiplierPercent, int maxSoilFertilityCap,
                     int ecologyCapPercent, String summary) {
            this.label = label;
            this.oreMultiplierPercent = oreMultiplierPercent;
            this.maxSoilFertilityCap = maxSoilFertilityCap;
            this.ecologyCapPercent = ecologyCapPercent;
            this.summary = summary;
        }
    }

    public record ChunkGeologyProfile(
            int cx,
            int cz,
            ProximityControl.Zone zone,
            RichnessTier mineralTier,
            RichnessTier soilTier,
            boolean prospected
    ) {}

    private static final long MINERAL_NOISE_SALT = 0x517CC1B727220A95L;
    private static final long SOIL_NOISE_SALT = 0x9E3779B97F4A7C15L;

    private final RealmStore s;
    private final RealmService realm;
    private final Map<UUID, Long> prospectCooldowns = new HashMap<>();

    public GeologicalWorldGen(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_geology(
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              zone TEXT NOT NULL,
              mineral_tier TEXT NOT NULL,
              soil_tier TEXT NOT NULL,
              rewritten INTEGER NOT NULL DEFAULT 0,
              prospected INTEGER NOT NULL DEFAULT 0,
              prospected_by TEXT,
              prospected_season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    // ==================== DETERMINISTIC MULTI-OCTAVE GEOLOGICAL NOISE ====================

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static double latticeValue(long seed, int gx, int gz) {
        long h = mix64(seed ^ (gx * 0x632BE59BD9B4E019L) ^ (gz * 0x9E3779B185EBCA87L));
        return ((h >>> 11) & ((1L << 53) - 1)) / (double) (1L << 53);
    }

    private static double smoothValueNoise(long seed, double x, double z) {
        int x0 = (int) Math.floor(x);
        int z0 = (int) Math.floor(z);
        double fx = x - x0;
        double fz = z - z0;
        // Quintic Hermite smoothstep for natural regional geological belts
        double ux = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
        double uz = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);

        double v00 = latticeValue(seed, x0, z0);
        double v10 = latticeValue(seed, x0 + 1, z0);
        double v01 = latticeValue(seed, x0, z0 + 1);
        double v11 = latticeValue(seed, x0 + 1, z0 + 1);

        double nx0 = v00 + ux * (v10 - v00);
        double nx1 = v01 + ux * (v11 - v01);
        return nx0 + uz * (nx1 - nx0);
    }

    /**
     * Smooth 3-octave 2D geological field in [0.0, 1.0]:
     * Macro basin (12-chunk wavelength) + Meso belt (5-chunk wavelength) + Local pocket (2-chunk wavelength).
     */
    public static double multiOctaveField(long worldSeed, int cx, int cz, long salt) {
        long s1 = mix64(worldSeed ^ salt);
        long s2 = mix64(s1 ^ 0xD1B54A32D192ED03L);
        long s3 = mix64(s2 ^ 0x8CB92BA72F3D8DD7L);
        double macro = smoothValueNoise(s1, cx / 12.0, cz / 12.0) * 0.55;
        double meso = smoothValueNoise(s2, cx / 5.0, cz / 5.0) * 0.30;
        double pocket = smoothValueNoise(s3, cx / 2.0, cz / 2.0) * 0.15;
        return Math.clamp(macro + meso + pocket, 0.0, 1.0);
    }

    public static RichnessTier classifyScore(double score) {
        if (score < 0.24) return RichnessTier.BARREN;
        if (score < 0.44) return RichnessTier.SPARSE;
        if (score < 0.68) return RichnessTier.STANDARD;
        if (score < 0.85) return RichnessTier.ABUNDANT;
        return RichnessTier.MOTHERLODE;
    }

    public static RichnessTier computeMineralTier(long worldSeed, int cx, int cz, ProximityControl.Zone zone) {
        double raw = multiOctaveField(worldSeed, cx, cz, MINERAL_NOISE_SALT);
        // Contrast stretch around 0.5 so multi-octave central tendency still produces genuine barren wastes & motherlodes
        double stretched = 0.5 + (raw - 0.5) * 1.55;
        double zoneBias = switch (zone) {
            case HIGHLAND_MOUNTAIN -> 0.11;
            case ARID_STEPPE -> 0.09;
            case WOODLAND -> -0.06;
            case COAST_MARSH -> -0.09;
            case RIVER_PLAINS -> -0.14;
        };
        return classifyScore(Math.clamp(stretched + zoneBias, 0.0, 1.0));
    }

    public static RichnessTier computeSoilTier(long worldSeed, int cx, int cz, ProximityControl.Zone zone) {
        double raw = multiOctaveField(worldSeed, cx, cz, SOIL_NOISE_SALT);
        double stretched = 0.5 + (raw - 0.5) * 1.55;
        double zoneBias = switch (zone) {
            case RIVER_PLAINS -> 0.14;
            case WOODLAND -> 0.07;
            case COAST_MARSH -> -0.02;
            case HIGHLAND_MOUNTAIN -> -0.15;
            case ARID_STEPPE -> -0.20;
        };
        return classifyScore(Math.clamp(stretched + zoneBias, 0.0, 1.0));
    }

    /**
     * Pure world-gen stripping rule: determines whether a vanilla underground ore block at generation time
     * should be stripped and replaced with barren host rock before MineralRegister indexes the chunk.
     */
    public static boolean shouldStripVanillaOre(ProximityControl.Zone zone, RichnessTier mineralTier,
                                                Material oreType, int roll0To99) {
        var cat = RegionalResourceOverhaul.OreCategory.fromMaterial(oreType);
        if (cat == null) return false;
        int r = Math.floorMod(roll0To99, 100);
        int keepChancePercent = switch (cat) {
            case IRON, COAL -> switch (zone) {
                case HIGHLAND_MOUNTAIN -> switch (mineralTier) {
                    case BARREN -> 22;
                    case SPARSE -> 58;
                    case STANDARD -> 92;
                    case ABUNDANT, MOTHERLODE -> 100;
                };
                case WOODLAND -> switch (mineralTier) {
                    case BARREN -> 6;
                    case SPARSE -> 16;
                    case STANDARD -> 28;
                    case ABUNDANT, MOTHERLODE -> 42;
                };
                default -> mineralTier == RichnessTier.BARREN ? 2 : (mineralTier == RichnessTier.SPARSE ? 5 : 10);
            };
            case GOLD, COPPER -> switch (zone) {
                case ARID_STEPPE -> switch (mineralTier) {
                    case BARREN -> 24;
                    case SPARSE -> 60;
                    case STANDARD -> 94;
                    case ABUNDANT, MOTHERLODE -> 100;
                };
                case HIGHLAND_MOUNTAIN -> cat == RegionalResourceOverhaul.OreCategory.COPPER
                        ? (mineralTier == RichnessTier.BARREN ? 10 : 32)
                        : (mineralTier == RichnessTier.BARREN ? 4 : 15);
                default -> mineralTier == RichnessTier.BARREN ? 2 : (mineralTier == RichnessTier.SPARSE ? 5 : 9);
            };
            case PRECIOUS_GEM -> switch (mineralTier) {
                case BARREN -> 15;
                case SPARSE -> 45;
                case STANDARD -> 78;
                case ABUNDANT, MOTHERLODE -> 100;
            };
        };
        return r >= keepChancePercent;
    }

    /** Adjusts mined ore drop count by the chunk's 5-tier Mineral Richness. */
    public static int scaleMinedYield(int baseRegionalYield, RichnessTier mineralTier, int roll0To99) {
        if (baseRegionalYield <= 0) return 0;
        int r = Math.floorMod(roll0To99, 100);
        return switch (mineralTier) {
            case BARREN -> r < 45 ? 0 : 1;
            case SPARSE -> r < 70 ? 1 : baseRegionalYield;
            case STANDARD -> baseRegionalYield;
            case ABUNDANT -> baseRegionalYield + (r < 55 ? 1 : 0);
            case MOTHERLODE -> baseRegionalYield + 1 + (r < 45 ? 1 : 0);
        };
    }

    public long activeWorldSeed() {
        return realm != null && realm.world != null ? realm.world.getSeed() : 20260419L;
    }

    public ChunkGeologyProfile profileAt(int cx, int cz) throws SQLException {
        try (var q = s.sql("SELECT zone,mineral_tier,soil_tier,prospected FROM chunk_geology WHERE cx=? AND cz=?", cx, cz);
             var r = q.executeQuery()) {
            if (r.next()) {
                return new ChunkGeologyProfile(cx, cz,
                        ProximityControl.Zone.valueOf(r.getString(1)),
                        RichnessTier.valueOf(r.getString(2)),
                        RichnessTier.valueOf(r.getString(3)),
                        r.getInt(4) != 0);
            }
        }
        ProximityControl.Zone zone = (realm != null && realm.proximity != null)
                ? realm.proximity.zoneAtChunk(cx, cz)
                : (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_zone'") != null
                && s.value("SELECT zone FROM chunk_zone WHERE cx=? AND cz=?", cx, cz) != null
                ? ProximityControl.Zone.valueOf(s.value("SELECT zone FROM chunk_zone WHERE cx=? AND cz=?", cx, cz))
                : ProximityControl.Zone.RIVER_PLAINS);
        long seed = activeWorldSeed();
        RichnessTier minTier = computeMineralTier(seed, cx, cz, zone);
        RichnessTier soilTier = computeSoilTier(seed, cx, cz, zone);
        s.update("""
            INSERT OR IGNORE INTO chunk_geology(cx,cz,zone,mineral_tier,soil_tier,rewritten,prospected)
            VALUES(?,?,?,?,?,0,0)""", cx, cz, zone.name(), minTier.name(), soilTier.name());
        return new ChunkGeologyProfile(cx, cz, zone, minTier, soilTier, false);
    }

    public void setOverrideTiersForChunk(int cx, int cz, ProximityControl.Zone zone,
                                         RichnessTier mineralTier, RichnessTier soilTier) throws SQLException {
        s.update("""
            INSERT INTO chunk_geology(cx,cz,zone,mineral_tier,soil_tier,rewritten,prospected)
            VALUES(?,?,?,?,?,1,1)
            ON CONFLICT(cx,cz) DO UPDATE SET zone=excluded.zone,mineral_tier=excluded.mineral_tier,soil_tier=excluded.soil_tier""",
                cx, cz, zone.name(), mineralTier.name(), soilTier.name());
    }

    // ==================== PHYSICAL VANILLA CHUNK GENERATION OVERHAUL ====================

    /**
     * MUST run at EventPriority.LOWEST so physical ore stripping and native rich-vein placement finish
     * BEFORE MineralRegister.generated (EventPriority.NORMAL) records mineral_map!
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChunkPopulate(ChunkPopulateEvent event) {
        if (realm == null || event.getWorld() != realm.world) return;
        Chunk chunk = event.getChunk();
        int cx = chunk.getX(), cz = chunk.getZ();
        try {
            if (s.number("SELECT rewritten FROM chunk_geology WHERE cx=? AND cz=?", cx, cz) == 1) return;
            ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, cx * 16 + 8, 68, cz * 16 + 8);
            if (realm.proximity != null) {
                realm.proximity.setZoneForChunk(cx, cz, zone);
            }
            long seed = realm.world.getSeed();
            RichnessTier mineralTier = computeMineralTier(seed, cx, cz, zone);
            RichnessTier soilTier = computeSoilTier(seed, cx, cz, zone);

            rewritePhysicalChunkStrata(chunk, seed, zone, mineralTier, soilTier);

            s.update("""
                INSERT INTO chunk_geology(cx,cz,zone,mineral_tier,soil_tier,rewritten,prospected)
                VALUES(?,?,?,?,?,1,0)
                ON CONFLICT(cx,cz) DO UPDATE SET zone=excluded.zone,mineral_tier=excluded.mineral_tier,
                soil_tier=excluded.soil_tier,rewritten=1""",
                    cx, cz, zone.name(), mineralTier.name(), soilTier.name());
        } catch (Exception ignored) { }
    }

    private void rewritePhysicalChunkStrata(Chunk chunk, long worldSeed, ProximityControl.Zone zone,
                                            RichnessTier mineralTier, RichnessTier soilTier) {
        World w = chunk.getWorld();
        int minY = w.getMinHeight(), maxY = w.getMaxHeight();
        int cx = chunk.getX(), cz = chunk.getZ();
        ChunkSnapshot snap = chunk.getChunkSnapshot(true, false, false, false);
        SplittableRandom rng = new SplittableRandom(mix64(worldSeed ^ (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL)));

        // 1. Strip non-native & barren-chunk vanilla ores into native gangue host rock (applyPhysics = false for 20 TPS!)
        for (int y = minY; y < maxY; y++) {
            if (snap.isSectionEmpty((y - minY) >> 4)) {
                y |= 15;
                continue;
            }
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    Material m = snap.getBlockType(x, y, z);
                    if (RegionalResourceOverhaul.OreCategory.fromMaterial(m) == null) continue;
                    int roll = rng.nextInt(100);
                    if (shouldStripVanillaOre(zone, mineralTier, m, roll)) {
                        Material gangue = y < 0
                                ? (roll % 5 == 0 ? Material.TUFF : Material.DEEPSLATE)
                                : (zone == ProximityControl.Zone.HIGHLAND_MOUNTAIN && roll % 4 == 0 ? Material.ANDESITE : Material.STONE);
                        chunk.getBlock(x, y, z).setType(gangue, false);
                    }
                }
            }
        }

        // 2. Physically carve regional rich ore veins in native provinces
        if (zone == ProximityControl.Zone.HIGHLAND_MOUNTAIN && mineralTier.ordinal() >= RichnessTier.STANDARD.ordinal()) {
            int lodes = switch (mineralTier) {
                case STANDARD -> 2;
                case ABUNDANT -> 4;
                case MOTHERLODE -> 7;
                default -> 0;
            };
            for (int i = 0; i < lodes; i++) {
                boolean coalSeam = (i % 3 == 2);
                int vx = 2 + rng.nextInt(12);
                int vz = 2 + rng.nextInt(12);
                int vy = coalSeam ? (24 + rng.nextInt(56)) : (-24 + rng.nextInt(72));
                int blobSize = mineralTier == RichnessTier.MOTHERLODE ? 9 : (mineralTier == RichnessTier.ABUNDANT ? 7 : 5);
                carveOreVein(chunk, vx, vy, vz, blobSize, rng,
                        coalSeam ? Material.COAL_ORE : Material.IRON_ORE,
                        coalSeam ? Material.DEEPSLATE_COAL_ORE : Material.DEEPSLATE_IRON_ORE,
                        !coalSeam && mineralTier == RichnessTier.MOTHERLODE ? Material.RAW_IRON_BLOCK : null,
                        minY, maxY);
            }
            // Visible surface Iron Gossan Outcrop in Highland MOTHERLODE chunks for field prospectors!
            if (mineralTier == RichnessTier.MOTHERLODE) {
                int ox = 6 + rng.nextInt(4), oz = 6 + rng.nextInt(4);
                int topY = Math.clamp(snap.getHighestBlockYAt(ox, oz), minY + 4, maxY - 3);
                Block surf = chunk.getBlock(ox, topY, oz);
                if (surf.getType().isSolid() && surf.getType() != Material.WATER) {
                    surf.setType(Material.CALCITE, false);
                    chunk.getBlock(ox, topY - 1, oz).setType(Material.IRON_ORE, false);
                }
            }
        } else if (zone == ProximityControl.Zone.ARID_STEPPE && mineralTier.ordinal() >= RichnessTier.STANDARD.ordinal()) {
            int lodes = switch (mineralTier) {
                case STANDARD -> 2;
                case ABUNDANT -> 4;
                case MOTHERLODE -> 7;
                default -> 0;
            };
            for (int i = 0; i < lodes; i++) {
                boolean copperVein = (i % 2 == 1);
                int vx = 2 + rng.nextInt(12);
                int vz = 2 + rng.nextInt(12);
                int vy = copperVein ? (8 + rng.nextInt(44)) : (-36 + rng.nextInt(52));
                int blobSize = mineralTier == RichnessTier.MOTHERLODE ? 8 : (mineralTier == RichnessTier.ABUNDANT ? 6 : 4);
                carveOreVein(chunk, vx, vy, vz, blobSize, rng,
                        copperVein ? Material.COPPER_ORE : Material.GOLD_ORE,
                        copperVein ? Material.DEEPSLATE_COPPER_ORE : Material.DEEPSLATE_GOLD_ORE,
                        mineralTier == RichnessTier.MOTHERLODE ? (copperVein ? Material.RAW_COPPER_BLOCK : Material.RAW_GOLD_BLOCK) : null,
                        minY, maxY);
            }
            // Surface Saltpeter Evaporite Crusts in Abundant/Motherlode Arid basins
            if (mineralTier.ordinal() >= RichnessTier.ABUNDANT.ordinal()) {
                int patches = mineralTier == RichnessTier.MOTHERLODE ? 5 : 3;
                for (int p = 0; p < patches; p++) {
                    int sx = 2 + rng.nextInt(12), sz = 2 + rng.nextInt(12);
                    int sy = Math.clamp(snap.getHighestBlockYAt(sx, sz), minY + 2, maxY - 2);
                    Material topMat = snap.getBlockType(sx, sy, sz);
                    if (topMat == Material.SAND || topMat == Material.RED_SAND || topMat == Material.TERRACOTTA || topMat == Material.SANDSTONE) {
                        chunk.getBlock(sx, sy, sz).setType(Material.CALCITE, false);
                    }
                }
            }
        }

        // 3. Surface Soil, Flora & Marl Differentiation (Barren Scree vs Motherlode Breadbaskets)
        applySurfaceEcologyDifferentiation(chunk, snap, rng, zone, soilTier, minY, maxY);
    }

    private static void carveOreVein(Chunk chunk, int cx, int cy, int cz, int count, SplittableRandom rng,
                                     Material stoneOre, Material deepslateOre, Material richCore,
                                     int minY, int maxY) {
        int x = cx, y = cy, z = cz;
        for (int n = 0; n < count; n++) {
            if (x >= 1 && x <= 14 && z >= 1 && z <= 14 && y > minY + 4 && y < maxY - 4) {
                Block target = chunk.getBlock(x, y, z);
                Material cur = target.getType();
                if (isReplaceableRock(cur)) {
                    if (n == 0 && richCore != null) {
                        target.setType(richCore, false);
                    } else {
                        target.setType(y < 0 ? deepslateOre : stoneOre, false);
                    }
                }
            }
            x += rng.nextInt(3) - 1;
            y += rng.nextInt(3) - 1;
            z += rng.nextInt(3) - 1;
        }
    }

    private static boolean isReplaceableRock(Material m) {
        return m == Material.STONE || m == Material.DEEPSLATE || m == Material.TUFF
                || m == Material.ANDESITE || m == Material.DIORITE || m == Material.GRANITE;
    }

    private static void applySurfaceEcologyDifferentiation(Chunk chunk, ChunkSnapshot snap, SplittableRandom rng,
                                                           ProximityControl.Zone zone, RichnessTier soilTier,
                                                           int minY, int maxY) {
        if (soilTier == RichnessTier.BARREN) {
            // Degrade patches of lush surface into stony barren coarse dirt / gravel
            for (int i = 0; i < 10; i++) {
                int x = 1 + rng.nextInt(14), z = 1 + rng.nextInt(14);
                int y = Math.clamp(snap.getHighestBlockYAt(x, z), minY + 2, maxY - 3);
                Material surf = snap.getBlockType(x, y, z);
                if (surf == Material.GRASS_BLOCK || surf == Material.DIRT) {
                    chunk.getBlock(x, y, z).setType(i % 3 == 0 ? Material.GRAVEL : Material.COARSE_DIRT, false);
                    Block above = chunk.getBlock(x, y + 1, z);
                    if (above.getType() == Material.SHORT_GRASS || above.getType() == Material.TALL_GRASS) {
                        above.setType(Material.AIR, false);
                    }
                }
            }
            return;
        }

        if (zone == ProximityControl.Zone.RIVER_PLAINS && soilTier.ordinal() >= RichnessTier.ABUNDANT.ordinal()) {
            // Fertile alluvial chernozem patches with wild mature wheat/flax clusters!
            int clusters = soilTier == RichnessTier.MOTHERLODE ? 6 : 3;
            for (int i = 0; i < clusters; i++) {
                int x = 2 + rng.nextInt(12), z = 2 + rng.nextInt(12);
                int y = Math.clamp(snap.getHighestBlockYAt(x, z), minY + 2, maxY - 4);
                Block ground = chunk.getBlock(x, y, z);
                Block above = chunk.getBlock(x, y + 1, z);
                if (ground.getType() == Material.GRASS_BLOCK && above.isEmpty()) {
                    above.setType(Material.WHEAT, false);
                    if (above.getBlockData() instanceof Ageable age) {
                        age.setAge(age.getMaximumAge());
                        above.setBlockData(age, false);
                    }
                }
            }
        } else if (zone == ProximityControl.Zone.COAST_MARSH && soilTier.ordinal() >= RichnessTier.STANDARD.ordinal()) {
            // Coastal shell-marl & clay shoals for Lime Mortar production
            int beds = soilTier == RichnessTier.MOTHERLODE ? 8 : (soilTier == RichnessTier.ABUNDANT ? 5 : 2);
            for (int i = 0; i < beds; i++) {
                int x = 1 + rng.nextInt(14), z = 1 + rng.nextInt(14);
                int y = Math.clamp(snap.getHighestBlockYAt(x, z), minY + 2, maxY - 3);
                if (y >= 59 && y <= 65) {
                    Material cur = chunk.getBlock(x, y, z).getType();
                    if (cur == Material.SAND || cur == Material.GRAVEL || cur == Material.DIRT || cur == Material.MUD) {
                        chunk.getBlock(x, y, z).setType(i % 2 == 0 ? Material.CLAY : Material.CALCITE, false);
                    }
                }
            }
        } else if (zone == ProximityControl.Zone.WOODLAND && soilTier.ordinal() >= RichnessTier.ABUNDANT.ordinal()) {
            // Primeval woodland humus floor
            int patches = soilTier == RichnessTier.MOTHERLODE ? 7 : 4;
            for (int i = 0; i < patches; i++) {
                int x = 1 + rng.nextInt(14), z = 1 + rng.nextInt(14);
                int y = Math.clamp(snap.getHighestBlockYAt(x, z), minY + 2, maxY - 3);
                if (chunk.getBlock(x, y, z).getType() == Material.GRASS_BLOCK) {
                    chunk.getBlock(x, y, z).setType(i % 2 == 0 ? Material.PODZOL : Material.MOSS_BLOCK, false);
                }
            }
        }
    }

    // ==================== DIEGETIC FIELD PROSPECTING (/realm prospect & Sneak + Pickaxe) ====================

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onFieldProspectInteract(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!p.isSneaking() || p.getWorld() != realm.world || e.getClickedBlock() == null) return;
        ItemStack held = p.getInventory().getItemInMainHand();
        if (held.getType() != Material.IRON_PICKAXE && held.getType() != Material.GOLDEN_PICKAXE
                && held.getType() != Material.DIAMOND_PICKAXE) return;
        Block b = e.getClickedBlock();
        Material m = b.getType();
        if (!(isReplaceableRock(m) || m == Material.CALCITE || m == Material.COBBLESTONE
                || m == Material.SANDSTONE || m == Material.GRASS_BLOCK || m == Material.DIRT
                || m == Material.COARSE_DIRT || m == Material.SAND || m == Material.GRAVEL)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (prospectCooldowns.getOrDefault(p.getUniqueId(), 0L) > now) return;
        prospectCooldowns.put(p.getUniqueId(), now + 2500L);

        e.setCancelled(true);
        if (p.getGameMode() != GameMode.CREATIVE && held.getItemMeta() instanceof Damageable dmg) {
            int nextDmg = dmg.getDamage() + 2;
            if (nextDmg < held.getType().getMaxDurability()) {
                dmg.setDamage(nextDmg);
                held.setItemMeta(dmg);
            }
        }
        p.swingMainHand();
        try {
            ChunkGeologyProfile prof = prospectChunk(p.getUniqueId().toString(), b.getX() >> 4, b.getZ() >> 4);
            Sound snd = prof.mineralTier().ordinal() >= RichnessTier.ABUNDANT.ordinal()
                    ? Sound.BLOCK_AMETHYST_CLUSTER_HIT : Sound.BLOCK_STONE_HIT;
            b.getWorld().playSound(b.getLocation(), snd, 1.0f, 1.15f);
            b.getWorld().spawnParticle(prof.mineralTier() == RichnessTier.MOTHERLODE ? Particle.WAX_ON : Particle.CRIT,
                    b.getLocation().add(0.5, 1.05, 0.5), 14, 0.25, 0.2, 0.25, 0.05);
            String hint = compassMotherlodeHint(prof.cx(), prof.cz());
            p.sendActionBar(Component.text("◆ 锤击探脉 (" + prof.cx() + "," + prof.cz() + ")｜" + prof.zone().label
                    + " · 矿脉【" + prof.mineralTier().label + " " + prof.mineralTier().oreMultiplierPercent + "%】"
                    + " · 水土上限【" + prof.soilTier().label + " " + prof.soilTier().maxSoilFertilityCap + "%】"
                    + (hint.isEmpty() ? "" : "｜" + hint), NamedTextColor.GOLD));
        } catch (SQLException ignored) { }
    }

    public ChunkGeologyProfile prospectChunk(String actor, int cx, int cz) throws SQLException {
        ChunkGeologyProfile base = profileAt(cx, cz);
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        s.update("""
            UPDATE chunk_geology SET prospected=1,prospected_by=?,prospected_season=?
            WHERE cx=? AND cz=?""", actor, season, cx, cz);
        if (realm != null) realm.changed();
        return new ChunkGeologyProfile(cx, cz, base.zone(), base.mineralTier(), base.soilTier(), true);
    }

    public String compassMotherlodeHint(int cx, int cz) throws SQLException {
        long seed = activeWorldSeed();
        RichnessTier best = RichnessTier.STANDARD;
        String dir = "";
        String[][] labels = {
                {"西北", "正北", "东北"},
                {"正西", "", "正东"},
                {"西南", "正南", "东南"}
        };
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) continue;
                ProximityControl.Zone z = (realm != null && realm.proximity != null)
                        ? realm.proximity.zoneAtChunk(cx + dx, cz + dz) : ProximityControl.Zone.RIVER_PLAINS;
                RichnessTier cand = computeMineralTier(seed, cx + dx, cz + dz, z);
                if (cand.ordinal() > best.ordinal()) {
                    best = cand;
                    dir = labels[dz + 1][dx + 1];
                }
            }
        }
        return dir.isEmpty() ? "" : ("邻脉走向：" + dir + "隐现【" + best.label + "】征兆");
    }

    public int[] countRegisteredOresInChunk(int cx, int cz) throws SQLException {
        int iron = 0, copper = 0, gold = 0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='mineral_map'") == null) {
            return new int[]{0, 0, 0};
        }
        try (var q = s.sql("SELECT sample FROM mineral_map WHERE cx=? AND cz=?", cx, cz);
             var r = q.executeQuery()) {
            if (r.next()) {
                var buf = java.nio.ByteBuffer.wrap(r.getBytes(1)).asIntBuffer();
                for (int i = 0; i < buf.limit(); i++) {
                    int kind = buf.get(i) & 3;
                    if (kind == 1) iron++;
                    else if (kind == 2) copper++;
                    else if (kind == 3) gold++;
                }
            }
        }
        return new int[]{iron, copper, gold};
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        ChunkGeologyProfile prof = (a.length >= 2 && a[1].equals("scan"))
                ? prospectChunk(p.getUniqueId().toString(), cx, cz)
                : profileAt(cx, cz);
        int[] ores = countRegisteredOresInChunk(cx, cz);
        int maxFert = (realm != null && realm.ecology != null)
                ? realm.ecology.maxFertilityCap(cx, cz) : prof.soilTier().maxSoilFertilityCap;

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("区块 (" + cx + ", " + cz + ") · 地理风土：" + prof.zone().label + "（" + prof.zone().specialty + "）"));
        if (prof.prospected()) {
            body.add(text("◆ 已实地勘明地质品级：\n"
                    + "  · 地下矿脉丰度：【" + prof.mineralTier().label + "】（采矿产出系数 " + prof.mineralTier().oreMultiplierPercent + "%）\n"
                    + "  · 水土肥力禀赋：【" + prof.soilTier().label + "】（三圃地力上限 " + maxFert + "% · 林牧承载 " + prof.soilTier().ecologyCapPercent + "%）\n"
                    + "  · 本区块天然在册矿点：铁脉 " + ores[0] + " 处 ｜ 铜脉 " + ores[1] + " 处 ｜ 金脉 " + ores[2] + " 处"));
            String hint = compassMotherlodeHint(cx, cz);
            if (!hint.isEmpty()) body.add(text("罗盘地脉走向：" + hint));
        } else {
            body.add(text("本区块尚未实地取样探矿（潜行持铁镐/金镐右键裸露岩石或泥土，或点击下方「锤击取样探脉」即可探明贫瘠/王脉品级并绘入疆域舆图第四层）。"));
        }
        body.add(text("原版生成改写说明：地下非原生风土矿石已在区块生成阶段物理洗除为伴生围岩，唯原生主产区之【丰饶/王脉】盆地与山脊会物理富集巨型磁铁矿脉、金石英脉、硝石盐壳与冲积黑土！"));

        buttons.add(command("锤击取样探脉 (绘入舆图)", "realm prospect scan"));
        buttons.add(command("展开疆域与地质舆图", "realm map"));
        buttons.add(command("经济建设与石砌引水渠", "realm economy"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "地质脉络、贫富分级与实地探矿", body, List.of(), buttons, 2);
    }
}
