package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Flexible Multi-Block Functional Architecture (Tier I -> Tier II -> Tier III Upgrades)
 * & Full 9-Unit Differentiated Regional Military Sustainment Engine:
 * - Organic 9x9x6 Spatial Feature-Envelope Scanner around an anchor barrel:
 *   * Tier I (`一级·草创匠坊`): Base functional workshop -> 100% batch output.
 *   * Tier II (`二级·砖石行会大坊`): Expanded masonry (>=16), full roof (>=16) & doubled core stations
 *     -> +50% batch output (3x manufactures / 8x mortar) + +1 Chunk Development!
 *   * Tier III (`三级·皇家特许巨坊`): Monumental guildhall masonry (>=28), large roof (>=22), guild ledger
 *     lecterns/books (>=2) & tripled capacity inside a guildhall-chartered polity -> +100% batch output
 *     (4x manufactures / 10x mortar) + +2 Chunk Development + +10% unit combat aura!
 * - Sustains all 9 differentiated military unit classes (`SPEARMAN`, `PAVISE_HALBERDIER`, `LANDSKNECHT`,
 *   `CROSSBOWMAN`, `HANDGONNER`, `MOUNTED_KNIGHT`, `MOUNTED_ARBALESTER`, `SAPPER`, `FIELD_MEDIC`).
 */
public final class FlexibleStructures implements Listener {
    public enum StructureKind {
        CAVALRY_STABLE("战马马厩", RegionalResourceOverhaul.SpecialtyGood.WARHORSE_TACK,
                "空间内含：栅栏/石墙 ≥6、干草块 ≥3、水槽(水釜或水源) ≥1 及核心料桶（扩建草料≥6与砖石可晋升II-III级）",
                "产【披甲鞍辔】；维持【重装骑枪骑士】与【游骑弩手】并加速驿骑"),
        STEEL_FOUNDRY("精炼钢坊", RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL,
                "空间内含：顶棚 ≥8、高炉 ≥1、铁砧 ≥1、淬火水釜 ≥1、石砖炉壁 ≥6 及核心料桶（双高炉+砖石≥16升II级）",
                "产【精锻钢锭】；维持【国土佣仆/攻城工兵/火门枪手/巨盾重戟】，半耗铁修缮兵甲"),
        WEAVER_GUILD("织造染坊", RegionalResourceOverhaul.SpecialtyGood.BROADCLOTH_TEXTILE,
                "空间内含：室内屋顶 ≥10、织布机 ≥1、水釜 ≥1、羊毛/旗帜/地毯 ≥3 及核心料桶（双织机+砖石≥16升II级）",
                "产【精纺呢绒】；维持【绞盘重弩手/游骑弩手/巨盾重戟】，陈设会堂提振满意度"),
        WAINWRIGHT_YARD("车作攻城场", RegionalResourceOverhaul.SpecialtyGood.WAINWRIGHT_KIT,
                "空间内含：工作台/锻造台/制箭台 ≥1、砂轮/切石机 ≥1、原木/木板堆 ≥4 及核心料桶（双工台+砖石升II级）",
                "产【铁箍辎重车架】；架设移动攻城塔楼、装甲战地车营与重杆长矛方阵"),
        MONASTIC_INFIRMARY("修院药庐", RegionalResourceOverhaul.SpecialtyGood.MONASTIC_SALVE,
                "空间内含：静室屋顶 ≥10、酿造台或热釜 ≥1、床铺 ≥1、书架/讲台 ≥1 及核心料桶（多病榻+砖石升II级）",
                "产【修院草药膏】；维持【随军医侣】战地群疗编制，庄园防疫增丁 +8"),
        MASON_LIME_KILN("灰浆石作窑", RegionalResourceOverhaul.SpecialtyGood.LIME_MORTAR,
                "空间内含：熔炉/烟熏炉/点燃营火 ≥1、切石机 ≥1、石砖/石墙堆 ≥6 及核心料桶（多窑炉+砖石升II级）",
                "高产煅烧【海贝灰浆×5~10】；砌筑石砌引水渡槽、石铺官道与 3×3 要塞控制区(ZOC)");

        public final String label;
        public final RegionalResourceOverhaul.SpecialtyGood product;
        public final String architecturalRequirement;
        public final String functionSummary;

        StructureKind(String label, RegionalResourceOverhaul.SpecialtyGood product,
                      String architecturalRequirement, String functionSummary) {
            this.label = label;
            this.product = product;
            this.architecturalRequirement = architecturalRequirement;
            this.functionSummary = functionSummary;
        }

        public static StructureKind parse(String raw) {
            for (var k : values()) {
                if (k.name().equalsIgnoreCase(raw) || k.label.equals(raw)) return k;
            }
            throw new IllegalArgumentException("未知专精建筑类型：" + raw);
        }
    }

    public enum WorkshopTier {
        TIER_1_ARTISAN(1, "一级·草创匠坊", 0, 0.00),
        TIER_2_GUILD(2, "二级·砖石行会大坊", 1, 0.05),
        TIER_3_ROYAL_CHARTER(3, "三级·皇家特许巨坊", 2, 0.10);

        public final int level;
        public final String label;
        public final int extraBatchOutput;
        public final double extraMilitaryBonus;

        WorkshopTier(int level, String label, int extraBatchOutput, double extraMilitaryBonus) {
            this.level = level;
            this.label = label;
            this.extraBatchOutput = extraBatchOutput;
            this.extraMilitaryBonus = extraMilitaryBonus;
        }

        public static WorkshopTier ofLevel(int lvl) {
            return lvl >= 3 ? TIER_3_ROYAL_CHARTER : (lvl == 2 ? TIER_2_GUILD : TIER_1_ARTISAN);
        }
    }

    /** Pure architectural feature counts inside the flexible envelope around an anchor barrel. */
    public record FeatureScan(
            boolean hasAnchorBarrel,
            int roofBlocks,
            int fenceOrWalls,
            int hayBales,
            int waterSources,
            int blastFurnaces,
            int anvils,
            int looms,
            int woolOrBanners,
            int worktables,
            int grindersOrCutters,
            int timberLogsOrPlanks,
            int brewingOrHotCauldrons,
            int beds,
            int booksOrLecterns,
            int kilnsOrFires,
            int masonryStones
    ) {}

    public record AuditResult(boolean valid, String diagnostic) {}

    public record SustainmentReport(boolean canRecruit, double combatMultiplier, String note) {}

    public record RegisteredStructure(int id, StructureKind kind, String owner, String manor, String polity,
                                      int x, int y, int z, int cx, int cz, WorkshopTier tier) {}

    private final RealmStore s;
    private final RealmService realm;

    public FlexibleStructures(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;

        s.update("""
            CREATE TABLE IF NOT EXISTS flexible_structure(
              id INTEGER PRIMARY KEY,
              kind TEXT NOT NULL,
              owner TEXT NOT NULL,
              manor TEXT,
              polity TEXT,
              x INTEGER NOT NULL,
              y INTEGER NOT NULL,
              z INTEGER NOT NULL,
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              tier INTEGER NOT NULL DEFAULT 1,
              UNIQUE(x, y, z))""");
        try (var q = s.sql("PRAGMA table_info(flexible_structure)"); var r = q.executeQuery()) {
            boolean hasTier = false;
            while (r.next()) if ("tier".equalsIgnoreCase(r.getString("name"))) hasTier = true;
            if (!hasTier) s.update("ALTER TABLE flexible_structure ADD COLUMN tier INTEGER NOT NULL DEFAULT 1");
        }

        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    /** Pure feature-envelope validation logic — flexible layout in any direction/style, zero rigid coordinate offsets! */
    public static AuditResult auditFeatures(StructureKind kind, FeatureScan f) {
        if (!f.hasAnchorBarrel()) {
            return new AuditResult(false, "请瞄准工坊核心原料木桶（Barrel）进行核验");
        }
        var missing = new ArrayList<String>();
        switch (kind) {
            case CAVALRY_STABLE -> {
                if (f.fenceOrWalls() < 6) missing.add("围栏/石墙(" + f.fenceOrWalls() + "/6)");
                if (f.hayBales() < 3) missing.add("干草块(" + f.hayBales() + "/3)");
                if (f.waterSources() < 1) missing.add("饮马水槽/盛水炼药锅(0/1)");
            }
            case STEEL_FOUNDRY -> {
                if (f.roofBlocks() < 8) missing.add("遮雨顶棚(" + f.roofBlocks() + "/8)");
                if (f.blastFurnaces() < 1) missing.add("高炉(0/1)");
                if (f.anvils() < 1) missing.add("铁砧(0/1)");
                if (f.waterSources() < 1) missing.add("淬火水釜(0/1)");
                if (f.masonryStones() < 6) missing.add("石砖炉台构件(" + f.masonryStones() + "/6)");
            }
            case WEAVER_GUILD -> {
                if (f.roofBlocks() < 10) missing.add("室内屋顶(" + f.roofBlocks() + "/10)");
                if (f.looms() < 1) missing.add("织布机(0/1)");
                if (f.waterSources() < 1) missing.add("染洗水釜(0/1)");
                if (f.woolOrBanners() < 3) missing.add("羊毛/挂毯/旗帜(" + f.woolOrBanners() + "/3)");
            }
            case WAINWRIGHT_YARD -> {
                if (f.worktables() < 1) missing.add("工作台/锻造台/制箭台(0/1)");
                if (f.grindersOrCutters() < 1) missing.add("砂轮/切石机(0/1)");
                if (f.timberLogsOrPlanks() < 4) missing.add("原木/木板材堆(" + f.timberLogsOrPlanks() + "/4)");
            }
            case MONASTIC_INFIRMARY -> {
                if (f.roofBlocks() < 10) missing.add("静室屋顶(" + f.roofBlocks() + "/10)");
                if (f.brewingOrHotCauldrons() < 1) missing.add("酿造台或营火热釜(0/1)");
                if (f.beds() < 1) missing.add("病榻床铺(0/1)");
                if (f.booksOrLecterns() < 1) missing.add("医典书架/讲台(0/1)");
            }
            case MASON_LIME_KILN -> {
                if (f.kilnsOrFires() < 1) missing.add("煅烧熔炉/烟熏炉/点燃营火(0/1)");
                if (f.grindersOrCutters() < 1) missing.add("切石机/砂轮(0/1)");
                if (f.masonryStones() < 6) missing.add("石砖/石墙料堆(" + f.masonryStones() + "/6)");
            }
        }
        if (missing.isEmpty()) {
            return new AuditResult(true, "【" + kind.label + "】空间特征核验通过！");
        }
        return new AuditResult(false, "【" + kind.label + "】空间内尚缺（可在桶旁任意方位自由布置）：" + String.join("、", missing));
    }

    /** Evaluates organic architectural tier (Tier I -> Tier II Brick Guild -> Tier III Royal Chartered Manufactory). */
    public static WorkshopTier evaluateWorkshopTier(StructureKind kind, FeatureScan f, boolean royalCharterEligible) {
        if (!auditFeatures(kind, f).valid()) return WorkshopTier.TIER_1_ARTISAN;
        boolean tier2Stations = switch (kind) {
            case CAVALRY_STABLE -> f.hayBales() >= 6 && f.fenceOrWalls() >= 12;
            case STEEL_FOUNDRY -> f.blastFurnaces() >= 2 && f.anvils() >= 1;
            case WEAVER_GUILD -> f.looms() >= 2 && f.woolOrBanners() >= 6;
            case WAINWRIGHT_YARD -> (f.worktables() + f.grindersOrCutters()) >= 4 && f.timberLogsOrPlanks() >= 8;
            case MONASTIC_INFIRMARY -> f.beds() >= 2 && f.brewingOrHotCauldrons() >= 2;
            case MASON_LIME_KILN -> f.kilnsOrFires() >= 2 && f.grindersOrCutters() >= 2;
        };
        if (!tier2Stations || f.masonryStones() < 16 || f.roofBlocks() < 14) {
            return WorkshopTier.TIER_1_ARTISAN;
        }
        boolean tier3Stations = switch (kind) {
            case CAVALRY_STABLE -> f.hayBales() >= 10 && f.waterSources() >= 2;
            case STEEL_FOUNDRY -> f.blastFurnaces() >= 3 && f.anvils() >= 2;
            case WEAVER_GUILD -> f.looms() >= 3 && f.woolOrBanners() >= 9;
            case WAINWRIGHT_YARD -> (f.worktables() + f.grindersOrCutters()) >= 6 && f.timberLogsOrPlanks() >= 12;
            case MONASTIC_INFIRMARY -> f.beds() >= 3 && f.booksOrLecterns() >= 3;
            case MASON_LIME_KILN -> f.kilnsOrFires() >= 3 && f.masonryStones() >= 32;
        };
        if (royalCharterEligible && tier3Stations && f.masonryStones() >= 28 && f.roofBlocks() >= 20 && f.booksOrLecterns() >= 2) {
            return WorkshopTier.TIER_3_ROYAL_CHARTER;
        }
        return WorkshopTier.TIER_2_GUILD;
    }

    public static FeatureScan scanWorldEnvelope(Block anchor) {
        boolean isBarrel = anchor != null && anchor.getType() == Material.BARREL;
        if (!isBarrel) {
            return new FeatureScan(false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        int roof = 0, fences = 0, hay = 0, water = 0, blast = 0, anvils = 0, looms = 0, wool = 0;
        int tables = 0, grinders = 0, timber = 0, brew = 0, beds = 0, books = 0, kilns = 0, masonry = 0;

        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                Block probe = anchor.getRelative(dx, 1, dz);
                if (probe.getLightFromSky() < 14) roof++;
            }
        }

        // 9x9x6 flexible envelope so Tier II & Tier III guild halls have natural room to breathe!
        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -1; dy <= 4; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    Block b = anchor.getRelative(dx, dy, dz);
                    Material m = b.getType();
                    if (m.isAir()) continue;
                    String n = m.name();
                    if (Tag.FENCES.isTagged(m) || Tag.FENCE_GATES.isTagged(m) || Tag.WALLS.isTagged(m)) fences++;
                    if (m == Material.HAY_BLOCK) hay++;
                    if (m == Material.WATER || m == Material.WATER_CAULDRON) water++;
                    if (m == Material.BLAST_FURNACE) blast++;
                    if (Tag.ANVIL.isTagged(m)) anvils++;
                    if (m == Material.LOOM) looms++;
                    if (Tag.WOOL.isTagged(m) || Tag.WOOL_CARPETS.isTagged(m) || Tag.BANNERS.isTagged(m)) wool++;
                    if (m == Material.CRAFTING_TABLE || m == Material.SMITHING_TABLE || m == Material.FLETCHING_TABLE || m == Material.CARTOGRAPHY_TABLE) tables++;
                    if (m == Material.GRINDSTONE || m == Material.STONECUTTER) grinders++;
                    if (Tag.LOGS.isTagged(m) || Tag.PLANKS.isTagged(m)) timber++;
                    if (m == Material.BREWING_STAND) brew++;
                    else if (m == Material.WATER_CAULDRON) {
                        Block below = b.getRelative(BlockFace.DOWN);
                        if ((below.getType() == Material.CAMPFIRE || below.getType() == Material.SOUL_CAMPFIRE)
                                && below.getBlockData() instanceof Campfire cf && cf.isLit()) brew++;
                    }
                    if (Tag.BEDS.isTagged(m)) beds++;
                    if (m == Material.BOOKSHELF || m == Material.CHISELED_BOOKSHELF || m == Material.LECTERN) books++;
                    if (m == Material.FURNACE || m == Material.SMOKER || m == Material.BLAST_FURNACE
                            || ((m == Material.CAMPFIRE || m == Material.SOUL_CAMPFIRE) && b.getBlockData() instanceof Campfire cf && cf.isLit())) {
                        kilns++;
                    }
                    if (n.contains("STONE_BRICK") || n.contains("DEEPSLATE_BRICK") || n.contains("BRICKS")
                            || m == Material.SMOOTH_STONE || m == Material.COBBLESTONE || Tag.WALLS.isTagged(m)) {
                        masonry++;
                    }
                }
            }
        }
        return new FeatureScan(true, roof, fences, hay, water, blast, anvils, looms, wool,
                tables, grinders, timber, brew, beds, books, kilns, masonry);
    }

    public int registerStructure(String actor, StructureKind kind, String manorId, String polityId,
                                 int x, int y, int z, FeatureScan scan) throws SQLException {
        AuditResult audit = auditFeatures(kind, scan);
        require(audit.valid(), audit.diagnostic());
        int cx = x >> 4, cz = z >> 4;
        boolean royalEligible = isRoyalCharterEligible(polityId, cx, cz);
        WorkshopTier tier = evaluateWorkshopTier(kind, scan, royalEligible);
        s.update("""
            INSERT OR REPLACE INTO flexible_structure(kind,owner,manor,polity,x,y,z,cx,cz,tier)
            VALUES(?,?,?,?,?,?,?,?,?,?)""",
                kind.name(), actor, manorId, polityId, x, y, z, cx, cz, tier.level);
        if (realm != null) realm.changed();
        return s.number("SELECT id FROM flexible_structure WHERE x=? AND y=? AND z=?", x, y, z);
    }

    private boolean isRoyalCharterEligible(String polityId, int cx, int cz) throws SQLException {
        if (realm != null && realm.economy != null) {
            if (realm.economy.polityHasGuildhall(polityId) || realm.economy.effectiveDevelopmentAt(cx, cz) >= 6) {
                return true;
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='civic_work'") != null && polityId != null) {
            if (s.number("SELECT count(*) FROM civic_work WHERE polity=? AND kind='MUNICIPAL_GUILDHALL'", polityId) > 0) {
                return true;
            }
        }
        return false;
    }

    public boolean hasStructureForPolityOrActor(String polityId, String actor, StructureKind kind) throws SQLException {
        return highestTierForPolityOrActor(polityId, actor, kind) >= 1;
    }

    public int highestTierForPolityOrActor(String polityId, String actor, StructureKind kind) throws SQLException {
        int best = 0;
        if (actor != null) {
            best = Math.max(best, s.number("SELECT coalesce(max(tier),0) FROM flexible_structure WHERE owner=? AND kind=?", actor, kind.name()));
        }
        if (polityId != null) {
            best = Math.max(best, s.number("SELECT coalesce(max(tier),0) FROM flexible_structure WHERE polity=? AND kind=?", polityId, kind.name()));
        }
        return best;
    }

    // ==================== 9-UNIT REGIONAL MILITARY SUSTAINMENT COUPLING ====================

    public SustainmentReport evaluateUnitSustainment(String commanderActor, String manorId,
                                                     RetinueWarfare.UnitClass unit) throws SQLException {
        int cx = 0, cz = 0;
        if (manorId != null && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null
                && s.value("SELECT id FROM manor WHERE id=?", manorId) != null) {
            cx = s.number("SELECT x FROM manor WHERE id=?", manorId) >> 4;
            cz = s.number("SELECT z FROM manor WHERE id=?", manorId) >> 4;
        } else {
            String tId = s.value("SELECT id FROM title WHERE seal=? ORDER BY parent IS NOT NULL, id LIMIT 1", commanderActor);
            if (tId != null) {
                cx = s.number("SELECT x FROM title WHERE id=?", tId);
                cz = s.number("SELECT z FROM title WHERE id=?", tId);
            }
        }
        String localTitle = s.owner(cx, cz);
        String polity = localTitle != null ? (s.politics.nation(localTitle) == null ? "crown" : s.politics.nation(localTitle))
                : s.value("SELECT id FROM title WHERE seal=? ORDER BY parent IS NOT NULL, id LIMIT 1", commanderActor);

        ProximityControl.Zone zone = ProximityControl.Zone.RIVER_PLAINS;
        boolean zoneExplicitlyKnown = false;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_zone'") != null) {
            String zRaw = s.value("SELECT zone FROM chunk_zone WHERE cx=? AND cz=?", cx, cz);
            if (zRaw != null) {
                zone = ProximityControl.Zone.valueOf(zRaw);
                zoneExplicitlyKnown = true;
            }
        }
        if (!zoneExplicitlyKnown && realm != null && realm.world.isChunkLoaded(cx, cz)) {
            zone = ProximityControl.Zone.at(realm.world, cx * 16 + 8, 68, cz * 16 + 8);
            zoneExplicitlyKnown = true;
        }

        RegionalResourceOverhaul res = realm != null && realm.resources != null
                ? realm.resources : (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='trade_charter'") != null
                ? new RegionalResourceOverhaul(s, null) : null);

        double chancelleryBonus = 0.0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='domain_edict'") != null && polity != null) {
            if ("HEERESREFORM".equals(s.value("SELECT focus FROM domain_edict WHERE polity=?", polity))) {
                chancelleryBonus = 0.10;
            }
        }

        return switch (unit) {
            case MOUNTED_KNIGHT -> {
                boolean nativeHorseZone = zone == ProximityControl.Zone.ARID_STEPPE || zone == ProximityControl.Zone.RIVER_PLAINS;
                int stableTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.CAVALRY_STABLE);
                double tierBonus = stableTier > 0 ? WorkshopTier.ofLevel(stableTier).extraMilitaryBonus : 0.0;
                boolean importsTackOrHay = res != null && (res.importsGoodViaCharter(polity, "披甲鞍辔") || res.importsGoodViaCharter(polity, "干草"));
                if (nativeHorseZone) {
                    double mult = (stableTier > 0 ? 1.15 : 1.0) + tierBonus + chancelleryBonus;
                    yield new SustainmentReport(true, mult,
                            stableTier > 0 ? "产马风土 + 战马马厩整备（骑兵战力加成）" : "本地水草丰美，适宜维持骑兵");
                }
                if (stableTier > 0 && (importsTackOrHay || !zoneExplicitlyKnown || isWorkshopBarrelStockedWithCavalrySupplies(polity, commanderActor))) {
                    yield new SustainmentReport(true, 1.05 + tierBonus + chancelleryBonus, "依托【战马马厩】与跨区进口鞍草维持重骑");
                }
                if (stableTier > 0) {
                    yield new SustainmentReport(false, 0.65,
                            zone.label + "不产战马：虽已建【战马马厩】，但桶内须储备进口【干草】与【披甲鞍辔】（或签跨邦贸易长单）方可维持骑兵！");
                }
                yield new SustainmentReport(false, 0.60,
                        zone.label + "地形不宜牧马且未建【战马马厩】，无法组建与维持重装骑兵！");
            }
            case MOUNTED_ARBALESTER -> {
                boolean horseAccess = zone == ProximityControl.Zone.ARID_STEPPE || zone == ProximityControl.Zone.RIVER_PLAINS
                        || hasStructureForPolityOrActor(polity, commanderActor, StructureKind.CAVALRY_STABLE)
                        || (res != null && res.importsGoodViaCharter(polity, "披甲鞍辔"));
                boolean cordAccess = zone == ProximityControl.Zone.RIVER_PLAINS
                        || hasStructureForPolityOrActor(polity, commanderActor, StructureKind.WEAVER_GUILD)
                        || (res != null && res.importsGoodViaCharter(polity, "亚麻弦索"));
                int stableTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.CAVALRY_STABLE);
                if (horseAccess && cordAccess) {
                    double mult = 1.08 + WorkshopTier.ofLevel(Math.max(1, stableTier)).extraMilitaryBonus + chancelleryBonus;
                    yield new SustainmentReport(true, mult, "轻骑牧马与亚麻弓弦兼备，可维持高机动【游骑弩手】");
                }
                yield new SustainmentReport(false, 0.68,
                        "维持【游骑弩手】需同时具备马源（旱塬/河谷或【战马马厩】）与弓弦（河谷或【织造染坊】/进口【亚麻弦索】）！");
            }
            case HANDGONNER -> {
                int foundryTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.STEEL_FOUNDRY);
                boolean hasSteel = zone == ProximityControl.Zone.HIGHLAND_MOUNTAIN || foundryTier >= 1
                        || (res != null && res.importsGoodViaCharter(polity, "精锻钢锭"));
                boolean hasPowder = zone == ProximityControl.Zone.ARID_STEPPE || foundryTier >= 2
                        || (res != null && res.importsGoodViaCharter(polity, "助熔硝石"));
                if (hasSteel && hasPowder) {
                    double mult = 1.12 + WorkshopTier.ofLevel(Math.max(1, foundryTier)).extraMilitaryBonus + chancelleryBonus;
                    yield new SustainmentReport(true, mult, "精钢铳管与旱塬硝石火药完备，可成建制维持【黑火药火门枪手】");
                }
                yield new SustainmentReport(false, 0.70,
                        "维持【黑火药火门枪手】须同时具备铳钢（山地或【精炼钢坊】）与黑火药原料（旱塬产区、进口【助熔硝石】或二级以上行会大钢坊）！");
            }
            case PAVISE_HALBERDIER -> {
                int foundryTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.STEEL_FOUNDRY);
                int wainTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.WAINWRIGHT_YARD);
                boolean hasHalberdMetal = zone == ProximityControl.Zone.HIGHLAND_MOUNTAIN || foundryTier >= 1
                        || (res != null && res.importsGoodViaCharter(polity, "精锻钢锭"));
                boolean hasPaviseWoodOrCloth = zone == ProximityControl.Zone.WOODLAND || wainTier >= 1
                        || hasStructureForPolityOrActor(polity, commanderActor, StructureKind.WEAVER_GUILD)
                        || (res != null && (res.importsGoodViaCharter(polity, "栋梁硬木") || res.importsGoodViaCharter(polity, "精纺呢绒")));
                if (hasHalberdMetal && hasPaviseWoodOrCloth) {
                    double mult = 1.12 + WorkshopTier.ofLevel(Math.max(1, Math.max(foundryTier, wainTier))).extraMilitaryBonus + chancelleryBonus;
                    yield new SustainmentReport(true, mult, "精钢长戟与硬木巨盾齐备，可维持【巨盾重戟卫士】");
                }
                yield new SustainmentReport(false, 0.78,
                        "维持【巨盾重戟卫士】需精钢兵械（山地或【精炼钢坊】）配合巨盾木料/絮甲（林区、【车作攻城场】或【织造染坊】）！");
            }
            case FIELD_MEDIC -> {
                int infTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.MONASTIC_INFIRMARY);
                boolean abbey = polity != null && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='polity_ecology'") != null
                        && "ECCLESIASTICAL_ABBEY".equals(s.value("SELECT ecology FROM polity_ecology WHERE polity=?", polity));
                boolean importsSalve = res != null && res.importsGoodViaCharter(polity, "修院草药膏");
                if (infTier >= 1 || abbey || importsSalve) {
                    double mult = 1.10 + WorkshopTier.ofLevel(Math.max(1, infTier)).extraMilitaryBonus + chancelleryBonus;
                    yield new SustainmentReport(true, mult, "修院药庐与草药膏完备，可随军维持【随军医侣】战地救护");
                }
                yield new SustainmentReport(false, 0.75,
                        "维持【随军医侣】须在本领营建【修院药庐】、奉行修院主教领宪制，或跨邦进口【修院草药膏】！");
            }
            case LANDSKNECHT, SAPPER -> {
                boolean nativeSteel = zone == ProximityControl.Zone.HIGHLAND_MOUNTAIN;
                int foundryTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.STEEL_FOUNDRY);
                boolean importsSteel = res != null && (res.importsGoodViaCharter(polity, "精锻钢锭")
                        || res.importsGoodViaCharter(polity, "冶金焦煤") || res.importsGoodViaCharter(polity, "铁锭"));
                if (nativeSteel || foundryTier >= 1 || importsSteel) {
                    double mult = ((nativeSteel && foundryTier >= 1) ? 1.16 : 1.05)
                            + WorkshopTier.ofLevel(Math.max(1, foundryTier)).extraMilitaryBonus + chancelleryBonus;
                    yield new SustainmentReport(true, mult, "精钢军工充沛，重甲剑戟与攻城工兵全盛维持");
                }
                int existingHeavy = s.number("""
                    SELECT count(*) FROM retinue_troop
                    WHERE commander=? AND alive=1 AND unit_class IN ('LANDSKNECHT','SAPPER')""", commanderActor);
                if (existingHeavy < 2) {
                    yield new SustainmentReport(true, 0.85 + chancelleryBonus,
                            "非产铁区仅可维持至多 2 名近卫重步（扩编须建【精炼钢坊】或进口高地精锻钢/焦煤）");
                }
                yield new SustainmentReport(false, 0.78,
                        zone.label + "匮乏精钢：须建造【精炼钢坊】或缔结钢铁/焦煤进口长单，方可扩编重装国土佣仆与工兵！");
            }
            case CROSSBOWMAN -> {
                boolean nativeFlax = zone == ProximityControl.Zone.RIVER_PLAINS;
                boolean freeCity = polity != null && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='polity_ecology'") != null
                        && "FREE_IMPERIAL_CITY".equals(s.value("SELECT ecology FROM polity_ecology WHERE polity=?", polity));
                int weaverTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.WEAVER_GUILD);
                boolean importsFlax = res != null && (res.importsGoodViaCharter(polity, "亚麻弦索") || res.importsGoodViaCharter(polity, "精纺呢绒"));
                if (nativeFlax || freeCity || weaverTier >= 1 || importsFlax) {
                    double mult = (weaverTier >= 1 ? 1.12 : 1.04)
                            + WorkshopTier.ofLevel(Math.max(1, weaverTier)).extraMilitaryBonus + chancelleryBonus;
                    yield new SustainmentReport(true, mult, "亚麻弦索与织坊完备，重弩兵团满张力维持");
                }
                int existingXbow = s.number("""
                    SELECT count(*) FROM retinue_troop
                    WHERE commander=? AND alive=1 AND unit_class='CROSSBOWMAN'""", commanderActor);
                if (existingXbow < 2) {
                    yield new SustainmentReport(true, 0.85 + chancelleryBonus,
                            "非产麻区仅可维持 2 名哨塔弩手（成建制重弩团须建【织造染坊】或自河谷进口【亚麻弦索】）");
                }
                yield new SustainmentReport(false, 0.75,
                        zone.label + "缺乏亚麻弓弦：须建造【织造染坊】或进口河谷【亚麻弦索】方可扩编绞盘重弩团！");
            }
            case SPEARMAN -> {
                int wainTier = highestTierForPolityOrActor(polity, commanderActor, StructureKind.WAINWRIGHT_YARD);
                boolean woodland = zone == ProximityControl.Zone.WOODLAND;
                double mult = ((woodland || wainTier >= 1) ? 1.14 : 1.0)
                        + WorkshopTier.ofLevel(Math.max(1, wainTier)).extraMilitaryBonus + chancelleryBonus;
                yield new SustainmentReport(true, mult,
                        (woodland || wainTier >= 1) ? "林区栋梁硬木长杆加成（方阵战力提升）" : "基础庄户长矛守备");
            }
        };
    }

    private boolean isWorkshopBarrelStockedWithCavalrySupplies(String polity, String actor) throws SQLException {
        if (realm == null || realm.resources == null) return false;
        try (var q = s.sql("""
            SELECT x,y,z FROM flexible_structure
            WHERE kind='CAVALRY_STABLE' AND (owner=? OR polity=?)""", actor, polity);
             var r = q.executeQuery()) {
            while (r.next()) {
                int x = r.getInt(1), y = r.getInt(2), z = r.getInt(3);
                if (!realm.world.isChunkLoaded(x >> 4, z >> 4)) continue;
                if (!(realm.world.getBlockAt(x, y, z).getState() instanceof Barrel bin)) continue;
                boolean hasHay = false, hasTack = false;
                for (ItemStack st : bin.getInventory().getContents()) {
                    if (st == null || st.isEmpty()) continue;
                    if (st.getType() == Material.HAY_BLOCK || st.getType() == Material.WHEAT) hasHay = true;
                    if (realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.WARHORSE_TACK)) hasTack = true;
                }
                if (hasHay && hasTack) return true;
            }
        }
        return false;
    }

    // ==================== TIERED WORKSHOP BARREL CRAFTING & REPAIR ====================

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onWorkshopInteract(PlayerInteractEvent e) {
        if (realm == null || realm.resources == null || e.getHand() != EquipmentSlot.HAND
                || e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        if (b.getWorld() != realm.world || !e.getPlayer().isSneaking()) return;
        Player p = e.getPlayer();

        // 1. Half-Iron Non-Mending Equipment Repair on an Anvil inside a registered Steel Foundry!
        if (Tag.ANVIL.isTagged(b.getType())) {
            ItemStack main = p.getInventory().getItemInMainHand();
            ItemStack off = p.getInventory().getItemInOffHand();
            if (!main.isEmpty() && main.getItemMeta() instanceof Damageable dmg && dmg.hasDamage()
                    && main.getType().getMaxDurability() > 0 && off.getType() == Material.IRON_INGOT) {
                try {
                    int foundryTier = s.number("""
                        SELECT coalesce(max(tier),0) FROM flexible_structure
                        WHERE kind='STEEL_FOUNDRY' AND abs(x-?)<=4 AND abs(y-?)<=3 AND abs(z-?)<=4""",
                            b.getX(), b.getY(), b.getZ());
                    if (foundryTier > 0) {
                        e.setCancelled(true);
                        boolean tempered = realm.resources.isSpecialty(off, RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL);
                        int pct = tempered ? 100 : Math.min(90, 55 + foundryTier * 10);
                        int restore = main.getType().getMaxDurability() * pct / 100;
                        dmg.setDamage(Math.max(0, dmg.getDamage() - restore));
                        main.setItemMeta(dmg);
                        p.getInventory().setItemInOffHand(off.getAmount() == 1 ? null : off.asQuantity(off.getAmount() - 1));
                        b.getWorld().playSound(b.getLocation(), Sound.BLOCK_ANVIL_USE, 1.0f, 1.05f);
                        p.sendActionBar(Component.text("【" + WorkshopTier.ofLevel(foundryTier).label + " · 精炼钢坊】重砧修缮 · 恢复 "
                                + pct + "% 耐久！", NamedTextColor.GOLD));
                        return;
                    }
                } catch (SQLException ignored) { }
            }
        }

        // 2. Sneak + Empty-Hand Right-Click a registered Flexible Workshop's Barrel -> Run Tiered batch production!
        if (b.getType() == Material.BARREL && p.getInventory().getItemInMainHand().isEmpty()) {
            try {
                String kindStr = s.value("SELECT kind FROM flexible_structure WHERE x=? AND y=? AND z=?", b.getX(), b.getY(), b.getZ());
                if (kindStr == null) return;
                e.setCancelled(true);
                StructureKind kind = StructureKind.parse(kindStr);
                FeatureScan liveScan = scanWorldEnvelope(b);
                AuditResult recheck = auditFeatures(kind, liveScan);
                if (!recheck.valid()) {
                    p.sendActionBar(Component.text("工坊结构残损：" + recheck.diagnostic(), NamedTextColor.RED));
                    return;
                }
                int cx = b.getX() >> 4, cz = b.getZ() >> 4;
                String pol = s.value("SELECT polity FROM flexible_structure WHERE x=? AND y=? AND z=?", b.getX(), b.getY(), b.getZ());
                WorkshopTier tier = evaluateWorkshopTier(kind, liveScan, isRoyalCharterEligible(pol, cx, cz));
                s.update("UPDATE flexible_structure SET tier=? WHERE x=? AND y=? AND z=?", tier.level, b.getX(), b.getY(), b.getZ());

                Barrel bin = (Barrel) b.getState();
                String msg = executeWorkshopBatch(kind, bin.getInventory(), cx, cz, tier);
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_SMITHING_TABLE_USE, 0.95f, 1.0f);
                p.sendActionBar(Component.text(msg, NamedTextColor.GOLD));
            } catch (IllegalArgumentException | SQLException ex) {
                p.sendActionBar(Component.text(ex.getMessage(), NamedTextColor.RED));
            }
        }
    }

    public String executeWorkshopBatch(StructureKind kind, Inventory inv, int cx, int cz) throws SQLException {
        return executeWorkshopBatch(kind, inv, cx, cz, WorkshopTier.TIER_1_ARTISAN);
    }

    public String executeWorkshopBatch(StructureKind kind, Inventory inv, int cx, int cz, WorkshopTier tier) throws SQLException {
        var res = realm.resources;
        boolean tradeFocus = false;
        String owner = s.owner(cx, cz);
        if (owner != null && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='domain_edict'") != null) {
            String pol = s.politics.nation(owner) == null ? owner : s.politics.nation(owner);
            tradeFocus = "HANDELSBLUTE".equals(s.value("SELECT focus FROM domain_edict WHERE polity=?", pol));
        }
        int bonusOut = (tradeFocus ? 1 : 0) + tier.extraBatchOutput;
        int mortarExtra = tier == WorkshopTier.TIER_3_ROYAL_CHARTER ? 5 : (tier == WorkshopTier.TIER_2_GUILD ? 3 : 0);

        switch (kind) {
            case STEEL_FOUNDRY -> {
                boolean hasIron = countMatch(inv, st -> st.getType() == Material.IRON_INGOT && res.identifySpecialty(st) == null) >= 2;
                boolean hasCoke = countMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.COKING_COAL)) >= 1;
                boolean hasFlux = countMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX)) >= 1;
                require(hasIron && hasCoke && hasFlux, "【精炼钢坊】料桶需备：山地铁锭 ×2 + 冶金焦煤 ×1 + 旱塬助熔硝石 ×1");
                takeMatch(inv, st -> st.getType() == Material.IRON_INGOT && res.identifySpecialty(st) == null, 2);
                takeMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.COKING_COAL), 1);
                takeMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX), 1);
                int out = 2 + bonusOut;
                inv.addItem(res.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL, out));
                return "【" + tier.label + "】精炼钢坊出炉 · 铸得【精锻钢锭】×" + out + "！";
            }
            case WEAVER_GUILD -> {
                boolean hasWool = countMatch(inv, st -> Tag.WOOL.isTagged(st.getType())) >= 3;
                boolean hasFlax = countMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.FLAX_CORDAGE)) >= 1;
                require(hasWool && hasFlax, "【织造染坊】料桶需备：山地/旱塬羊毛 ×3 + 河谷亚麻弦索 ×1");
                takeMatch(inv, st -> Tag.WOOL.isTagged(st.getType()), 3);
                takeMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.FLAX_CORDAGE), 1);
                int out = 2 + bonusOut;
                inv.addItem(res.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.BROADCLOTH_TEXTILE, out));
                return "【" + tier.label + "】织造染坊下机 · 织得【精纺呢绒】×" + out + "！";
            }
            case CAVALRY_STABLE -> {
                boolean hasLeather = countMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.HEAVY_LEATHER)) >= 2;
                boolean hasSteel = countMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL)) >= 1;
                boolean hasPlainIron = countMatch(inv, st -> st.getType() == Material.IRON_INGOT) >= 2;
                require(hasLeather && (hasSteel || hasPlainIron), "【战马马厩】鞍具桶需备：林区重鞣熟革 ×2 + 精锻钢锭 ×1（或铁锭 ×2）");
                takeMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.HEAVY_LEATHER), 2);
                if (hasSteel) takeMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL), 1);
                else takeMatch(inv, st -> st.getType() == Material.IRON_INGOT, 2);
                int out = 2 + bonusOut;
                inv.addItem(res.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.WARHORSE_TACK, out));
                return "【" + tier.label + "】马厩鞍匠完工 · 制得【披甲鞍辔】×" + out + "！";
            }
            case WAINWRIGHT_YARD -> {
                boolean hasHeartwood = countMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.STRUCTURAL_HEARTWOOD)) >= 2;
                boolean hasIron = countMatch(inv, st -> st.getType() == Material.IRON_INGOT) >= 1;
                boolean hasPitch = countMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.PINE_PITCH)) >= 1;
                require(hasHeartwood && hasIron && hasPitch, "【车作攻城场】料桶需备：林区栋梁硬木 ×2 + 铁件/精锻钢/铁锭 ×1 + 松脂沥青 ×1");
                takeMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.STRUCTURAL_HEARTWOOD), 2);
                takeMatch(inv, st -> st.getType() == Material.IRON_INGOT, 1);
                takeMatch(inv, st -> res.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.PINE_PITCH), 1);
                int out = 2 + bonusOut;
                inv.addItem(res.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.WAINWRIGHT_KIT, out));
                return "【" + tier.label + "】车作工场完工 · 制得【铁箍辎重车架】×" + out + "！";
            }
            case MONASTIC_INFIRMARY -> {
                boolean hasSalt = realm.climate != null && countMatch(inv, realm.climate::isSalt) >= 1;
                boolean hasHerbs = countMatch(inv, st -> st.getType() == Material.SWEET_BERRIES || st.getType() == Material.APPLE
                        || st.getType() == Material.HONEY_BOTTLE || st.getType() == Material.WHEAT) >= 2;
                require(hasSalt && hasHerbs, "【修院药庐】料桶需备：海岸官盐 ×1 + 草药蜜果(甜浆果/苹果/蜂蜜瓶/小麦) ×2");
                takeMatch(inv, realm.climate::isSalt, 1);
                takeMatch(inv, st -> st.getType() == Material.SWEET_BERRIES || st.getType() == Material.APPLE
                        || st.getType() == Material.HONEY_BOTTLE || st.getType() == Material.WHEAT, 2);
                int out = 2 + bonusOut;
                inv.addItem(res.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.MONASTIC_SALVE, out));
                return "【" + tier.label + "】修院药庐出釜 · 熬得【修院草药膏】×" + out + "！";
            }
            case MASON_LIME_KILN -> {
                boolean hasShellGravel = countMatch(inv, st -> (st.getType() == Material.GRAVEL || st.getType() == Material.CLAY_BALL
                        || st.getType() == Material.FLINT) && res.identifySpecialty(st) == null) >= 2;
                boolean hasFuel = countMatch(inv, st -> st.getType() == Material.COAL || st.getType() == Material.CHARCOAL) >= 1;
                require(hasShellGravel && hasFuel, "【灰浆石作窑】料桶需备：海岸沙砾/黏土/燧石 ×2 + 炭煤燃料 ×1");
                takeMatch(inv, st -> (st.getType() == Material.GRAVEL || st.getType() == Material.CLAY_BALL || st.getType() == Material.FLINT)
                        && res.identifySpecialty(st) == null, 2);
                takeMatch(inv, st -> st.getType() == Material.COAL || st.getType() == Material.CHARCOAL, 1);
                int out = 5 + (tradeFocus ? 1 : 0) + mortarExtra;
                inv.addItem(res.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.LIME_MORTAR, out));
                return "【" + tier.label + "】灰浆石作窑出窑 · 高产煅得【海贝灰浆】×" + out + "！";
            }
        }
        return "";
    }

    private static int countMatch(Inventory inv, java.util.function.Predicate<ItemStack> pred) {
        int sum = 0;
        for (ItemStack st : inv.getContents()) if (st != null && !st.isEmpty() && pred.test(st)) sum += st.getAmount();
        return sum;
    }

    private static void takeMatch(Inventory inv, java.util.function.Predicate<ItemStack> pred, int count) {
        int left = count;
        for (int i = 0; i < inv.getSize() && left > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (st == null || st.isEmpty() || !pred.test(st)) continue;
            int take = Math.min(left, st.getAmount());
            inv.setItem(i, st.getAmount() == take ? null : st.asQuantity(st.getAmount() - take));
            left -= take;
        }
    }

    // ==================== COMMAND & DIALOG UI (/realm workshop) ====================

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        if (a.length >= 3 && a[1].equals("register")) {
            StructureKind kind = StructureKind.parse(a[2]);
            Block target = p.getTargetBlockExact(6);
            require(target != null && target.getType() == Material.BARREL, "请瞄准工坊空间内的核心原料木桶进行核验登记或扩建定级");
            String manorId = s.value("""
                SELECT id FROM manor WHERE owner=? AND west<=? AND east>=? AND north<=? AND south>=? LIMIT 1""",
                    actor, target.getX(), target.getX(), target.getZ(), target.getZ());
            String localTitle = s.owner(target.getX() >> 4, target.getZ() >> 4);
            require(manorId != null || (localTitle != null && actor.equals(s.title(localTitle).seal())),
                    "须在本人私庄围界内或本人持印领地上营建功能工坊");
            String polity = localTitle != null ? (s.politics.nation(localTitle) == null ? "crown" : s.politics.nation(localTitle)) : null;
            int id = registerStructure(actor, kind, manorId, polity, target.getX(), target.getY(), target.getZ(), scanWorldEnvelope(target));
            int tierLvl = s.number("SELECT tier FROM flexible_structure WHERE id=?", id);
            WorkshopTier tier = WorkshopTier.ofLevel(tierLvl);
            p.sendMessage(Component.text("◆ 营造礼成：已核验定级【" + tier.label + " · " + kind.label + "】(#" + id
                    + ")！将跨产区原料放入该木桶，潜行空手右键木桶即可批量制造【" + kind.product.label + "】！", NamedTextColor.GOLD));
        }
        openWorkshopDialog(p);
    }

    public void openWorkshopDialog(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("柔性三级扩建工坊体系：以原料木桶为中心自由设计院落或殿堂！\n"
                + "  · 一级·草创匠坊（基础要素）→ 标准产出\n"
                + "  · 二级·砖石行会大坊（双工位 + 砖石墙 ≥16 + 屋顶 ≥14）→ 批量产出 +50% · 开发度 +1\n"
                + "  · 三级·皇家特许巨坊（三工位 + 砖石 ≥28 + 账房书架/讲台 ≥2 + 本邦建有市政行会公所或开发度≥6）→ 产出翻倍 · 开发度 +2 · 兵种战力 +10%！"));

        for (StructureKind k : StructureKind.values()) {
            int count = s.number("SELECT count(*) FROM flexible_structure WHERE owner=? AND kind=?", actor, k.name());
            int maxT = s.number("SELECT coalesce(max(tier),0) FROM flexible_structure WHERE owner=? AND kind=?", actor, k.name());
            String tierTag = maxT > 0 ? "（最高 " + WorkshopTier.ofLevel(maxT).label + "）" : "";
            body.add(text("【" + k.label + "】（已建 " + count + " 座" + tierTag + "）→ 产：" + k.product.label
                    + "\n  空间要素：" + k.architecturalRequirement + "\n  战略功用：" + k.functionSummary));
            buttons.add(command("核验/升阶 · " + k.label, "realm workshop register " + k.name()));
        }
        buttons.add(command("深度经济与行会公所", "realm economy"));
        buttons.add(command("九大兵种与地域维持", "realm retinue"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "柔性多方块三级工坊与九兵种军工维持", body, List.of(), buttons, 2);
    }
}
