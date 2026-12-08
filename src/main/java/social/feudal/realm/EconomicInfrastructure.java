package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Deep Medieval Economic Construction, Physical Aqueduct Irrigation, Chunk Development (1-30),
 * Civic Public Works, and Zero-System-Shop Physical Bills of Exchange (Wechselbrief).
 */
public final class EconomicInfrastructure implements Listener {
    public enum CivicWorkKind {
        POSTAL_RELAY("帝国驿站马坊",
                "7×7×5 含：围栏/石墙 ≥5、干草块 ≥2、灯笼/火把 ≥2、讲台/告示牌 ≥1（立项耗【披甲鞍辔】或【铁箍辎重车架】×1）",
                "该区块道路邻近度损耗降至 1，保底控制度 +12%，降低商队遇袭风险"),
        DEEPWATER_WHARF("深水商港栈桥",
                "7×7×5 含：木板/台阶栈桥 ≥10、紧邻水源 ≥10、储货木桶 ≥2、灯笼/铁链 ≥2（立项耗【松脂沥青】×2 捻缝）",
                "晋升区域水陆转运商港（Stapelplatz），向周边投射 85%+ 市场准入度"),
        MUNICIPAL_GUILDHALL("市政行会公所",
                "7×7×5 含：室内屋顶 ≥14、砖石墙 ≥12、铜钟或讲台 ≥1、旗帜/挂毯 ≥4（立项耗【精纺呢绒】×2）",
                "区块开发度立增 +2，市民阶层满意度 +8，解锁本邦工坊晋升【三级·皇家特许巨坊】"),
        MERCHANT_EXCHANGE("商会银庄票号",
                "7×7×5 含：室内屋顶 ≥10、铁栅栏/砖石金库 ≥6、箱桶 ≥2、制图台或讲台 ≥1（立项耗【精锻钢锭】×1 铸锁）",
                "本地市场准入度 +12%，可存入实物金银签发与跨邦兑付 100% 足额背书【商会承兑汇票】");

        public final String label;
        public final String requirement;
        public final String effectSummary;

        CivicWorkKind(String label, String requirement, String effectSummary) {
            this.label = label;
            this.requirement = requirement;
            this.effectSummary = effectSummary;
        }

        public static CivicWorkKind parse(String raw) {
            for (var k : values()) {
                if (k.name().equalsIgnoreCase(raw) || k.label.equals(raw)) return k;
            }
            throw new IllegalArgumentException("未知市政基建类型：" + raw);
        }
    }

    public record CivicScan(
            int roofBlocks,
            int fenceOrWalls,
            int hayBales,
            int lanternsOrTorches,
            int lecternsOrSigns,
            int planksOrSlabs,
            int waterBlocks,
            int barrelsOrChests,
            int masonryBlocks,
            int bells,
            int bannersOrCarpets,
            int ironBars,
            int cartographyOrLecterns
    ) {}

    public record DevelopmentRequirement(
            int nextLevel,
            Map<RegionalResourceOverhaul.SpecialtyGood, Integer> requiredGoods,
            String description
    ) {}

    private final RealmStore s;
    private final RealmService realm;
    private final NamespacedKey billIdKey;

    public EconomicInfrastructure(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        this.billIdKey = realm == null
                ? new NamespacedKey("feudalsurvey", "wechselbrief_id")
                : new NamespacedKey(realm.plugin, "wechselbrief_id");

        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_aqueduct(
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              x INTEGER NOT NULL,
              y INTEGER NOT NULL,
              z INTEGER NOT NULL,
              builder TEXT NOT NULL,
              season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_development(
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              dev_level INTEGER NOT NULL DEFAULT 1,
              last_season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS civic_work(
              id INTEGER PRIMARY KEY,
              kind TEXT NOT NULL,
              polity TEXT,
              owner TEXT NOT NULL,
              x INTEGER NOT NULL,
              y INTEGER NOT NULL,
              z INTEGER NOT NULL,
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              UNIQUE(cx, cz, kind))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS bill_of_exchange(
              id INTEGER PRIMARY KEY,
              serial TEXT NOT NULL UNIQUE,
              issuer TEXT NOT NULL,
              silver_amount INTEGER NOT NULL CHECK(silver_amount > 0),
              redeemed INTEGER NOT NULL DEFAULT 0,
              redeemed_by TEXT,
              created_season INTEGER NOT NULL DEFAULT 0)""");

        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    // ==================== 1. STONE IRRIGATION AQUEDUCTS (石砌引水渠与渡槽) ====================

    public static boolean isValidAqueductSegment(int waterBlocksIn5x3x5, int masonryIn5x3x5,
                                                 boolean reachesNaturalOasisOrParentCanal) {
        return waterBlocksIn5x3x5 >= 3 && masonryIn5x3x5 >= 8 && reachesNaturalOasisOrParentCanal;
    }

    public boolean hasAqueductAtChunk(int cx, int cz) throws SQLException {
        return s.number("SELECT count(*) FROM chunk_aqueduct WHERE cx=? AND cz=?", cx, cz) > 0;
    }

    /** An aqueduct irrigates its own chunk and its 4 cardinal neighbor chunks (canal lateral ditches). */
    public boolean isChunkAqueductIrrigated(int cx, int cz) throws SQLException {
        return s.number("""
            SELECT count(*) FROM chunk_aqueduct
            WHERE abs(cx-?) + abs(cz-?) <= 1""", cx, cz) > 0;
    }

    public boolean hasAdjacentAqueduct(int cx, int cz) throws SQLException {
        return s.number("""
            SELECT count(*) FROM chunk_aqueduct
            WHERE abs(cx-?) + abs(cz-?) = 1""", cx, cz) > 0;
    }

    public void registerAqueductAtBlock(Player p, Block channelBlock) throws SQLException {
        require(channelBlock != null && channelBlock.getWorld() == realm.world, "请瞄准已通水的石砖引水渠或渡槽槽壁");
        int water = 0, masonry = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    Material m = channelBlock.getRelative(dx, dy, dz).getType();
                    if (m == Material.WATER) water++;
                    else if (isMasonry(m)) masonry++;
                }
            }
        }
        int cx = channelBlock.getX() >> 4, cz = channelBlock.getZ() >> 4;
        require(!hasAqueductAtChunk(cx, cz), "本区块已登记石砌引水渠节点 (" + cx + "," + cz + ")");

        int headwater = RegionalResourceOverhaul.countNearbyWaterBlocks(channelBlock, 14);
        boolean connected = headwater >= RegionalResourceOverhaul.ARID_OASIS_MIN_WATER_BLOCKS || hasAdjacentAqueduct(cx, cz);
        require(isValidAqueductSegment(water, masonry, connected),
                "引水渠核验未过：5×3×5 内须有渠水 ≥3(" + water + ")、砖石渠壁 ≥8(" + masonry
                        + ")，且十四格内连通天然河湖绿洲(水源≥12)或紧邻上一级已登记引水渠区块！");

        require(consumeSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.LIME_MORTAR, 2),
                "砌筑防渗引水渡槽须背包备妥海岸特产【海贝灰浆 ×2】抹缝封水");

        int season = s.number("SELECT v FROM setting WHERE k='season'");
        s.update("INSERT OR REPLACE INTO chunk_aqueduct VALUES(?,?,?,?,?,?,?)",
                cx, cz, channelBlock.getX(), channelBlock.getY(), channelBlock.getZ(), p.getUniqueId().toString(), season);
        if (realm != null) realm.changed();
        channelBlock.getWorld().playSound(channelBlock.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1.0f, 0.9f);
        channelBlock.getWorld().spawnParticle(Particle.SPLASH, channelBlock.getLocation().add(0.5, 1.0, 0.5), 24, 0.5, 0.2, 0.5);
        p.sendMessage(Component.text("◆ 水利礼成：已建成【石砌引水渠/渡槽】(" + cx + "," + cz
                + ")！本区及四邻区块旱塬农田获长效渠灌，三圃水土肥力上限永久提升 +15%！", NamedTextColor.AQUA));
    }

    // ==================== 2. CHUNK DEVELOPMENT (区块开发度 1-30) ====================

    public static DevelopmentRequirement requirementForNextLevel(int currentBaseLevel) {
        int next = currentBaseLevel + 1;
        var map = new EnumMap<RegionalResourceOverhaul.SpecialtyGood, Integer>(RegionalResourceOverhaul.SpecialtyGood.class);
        if (currentBaseLevel < 10) {
            map.put(RegionalResourceOverhaul.SpecialtyGood.STRUCTURAL_HEARTWOOD, 2);
            map.put(RegionalResourceOverhaul.SpecialtyGood.LIME_MORTAR, 2);
            return new DevelopmentRequirement(next, map, "栋梁硬木 ×2 + 海贝灰浆 ×2");
        } else if (currentBaseLevel < 20) {
            map.put(RegionalResourceOverhaul.SpecialtyGood.STRUCTURAL_HEARTWOOD, 2);
            map.put(RegionalResourceOverhaul.SpecialtyGood.LIME_MORTAR, 2);
            map.put(RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL, 1);
            map.put(RegionalResourceOverhaul.SpecialtyGood.BROADCLOTH_TEXTILE, 1);
            return new DevelopmentRequirement(next, map, "栋梁硬木 ×2 + 海贝灰浆 ×2 + 精锻钢锭 ×1 + 精纺呢绒 ×1");
        } else {
            map.put(RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL, 2);
            map.put(RegionalResourceOverhaul.SpecialtyGood.BROADCLOTH_TEXTILE, 2);
            map.put(RegionalResourceOverhaul.SpecialtyGood.WAINWRIGHT_KIT, 1);
            map.put(RegionalResourceOverhaul.SpecialtyGood.MONASTIC_SALVE, 1);
            return new DevelopmentRequirement(next, map, "精锻钢锭 ×2 + 精纺呢绒 ×2 + 铁箍辎重车架 ×1 + 修院草药膏 ×1");
        }
    }

    public static int taxYieldMultiplierPercent(int devLevel) {
        return 100 + Math.max(0, Math.clamp(devLevel, 1, 30) - 1) * 3;
    }

    public static int controlBonusForDevelopment(int devLevel) {
        return Math.max(0, Math.clamp(devLevel, 1, 30) - 1) / 2;
    }

    public static int marketAccessBonusForDevelopment(int devLevel) {
        return Math.max(0, Math.clamp(devLevel, 1, 30) - 1);
    }

    public static int extraMilitiaForDevelopment(int devLevel) {
        return Math.clamp(devLevel, 1, 30) / 6;
    }

    public int baseDevelopmentAt(int cx, int cz) throws SQLException {
        String raw = s.value("SELECT dev_level FROM chunk_development WHERE cx=? AND cz=?", cx, cz);
        return raw != null ? Integer.parseInt(raw) : 1;
    }

    /** Effective Chunk Development (1-30) combining invested base capital + built Tier II/III workshops + civic works. */
    public int effectiveDevelopmentAt(int cx, int cz) throws SQLException {
        int dev = baseDevelopmentAt(cx, cz);
        if (hasAqueductAtChunk(cx, cz)) dev += 1;
        try (var q = s.sql("SELECT kind FROM civic_work WHERE cx=? AND cz=?", cx, cz);
             var r = q.executeQuery()) {
            while (r.next()) {
                dev += "MUNICIPAL_GUILDHALL".equals(r.getString(1)) ? 2 : 1;
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='flexible_structure'") != null) {
            try (var q = s.sql("SELECT tier FROM flexible_structure WHERE cx=? AND cz=?", cx, cz);
                 var r = q.executeQuery()) {
                while (r.next()) {
                    int tier = Math.max(1, r.getInt(1));
                    if (tier >= 2) dev += (tier - 1);
                }
            } catch (SQLException ignored) { }
        }
        return Math.clamp(dev, 1, 30);
    }

    public int investChunkDevelopment(Player p, int cx, int cz) throws SQLException {
        require(realm != null && realm.resources != null, "风土物资模块未就绪");
        String actor = p.getUniqueId().toString();
        String owner = s.owner(cx, cz);
        boolean ownManor = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null
                && s.number("SELECT count(*) FROM manor WHERE owner=? AND (west>>4)<=? AND (east>>4)>=? AND (north>>4)<=? AND (south>>4)>=?",
                actor, cx, cx, cz, cz) > 0;
        require(ownManor || (owner != null && actor.equals(s.title(owner).seal())),
                "须在本人持印领地或本人私庄所在区块进行开发营造投资");

        int curBase = baseDevelopmentAt(cx, cz);
        require(curBase < 30, "本区块基础开发度已达帝国大都会上限（30 级）");
        DevelopmentRequirement req = requirementForNextLevel(curBase);

        Block target = p.getTargetBlockExact(5);
        Inventory supplyInv = (target != null && target.getState() instanceof Container cont)
                ? cont.getInventory() : p.getInventory();

        for (var entry : req.requiredGoods().entrySet()) {
            int have = countSpecialty(supplyInv, entry.getKey());
            require(have >= entry.getValue(),
                    "营造升至开发度 " + req.nextLevel() + " 级需实物建材：【" + req.description()
                            + "】（可置入眼前瞄准的木桶/箱子或随身背包；当前缺 " + entry.getKey().label + "）");
        }
        for (var entry : req.requiredGoods().entrySet()) {
            consumeSpecialty(supplyInv, entry.getKey(), entry.getValue());
        }

        int season = s.number("SELECT v FROM setting WHERE k='season'");
        s.update("INSERT OR REPLACE INTO chunk_development VALUES(?,?,?,?)", cx, cz, req.nextLevel(), season);
        realm.changed();
        int eff = effectiveDevelopmentAt(cx, cz);
        p.getWorld().playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 0.9f, 1.15f);
        p.sendMessage(Component.text("◆ 营造兴盛：区块 (" + cx + "," + cz + ") 基础开发度升至 " + req.nextLevel()
                + " 级（含建筑光环综合开发度 " + eff + "/30 · 税基 " + taxYieldMultiplierPercent(eff) + "%）！", NamedTextColor.GOLD));
        return eff;
    }

    // ==================== 3. FOUR CIVIC & COMMERCIAL PUBLIC WORKS ====================

    public static String auditCivicWork(CivicWorkKind kind, CivicScan c) {
        var missing = new ArrayList<String>();
        switch (kind) {
            case POSTAL_RELAY -> {
                if (c.fenceOrWalls() < 5) missing.add("马栏围栏/石墙(" + c.fenceOrWalls() + "/5)");
                if (c.hayBales() < 2) missing.add("驿马干草(" + c.hayBales() + "/2)");
                if (c.lanternsOrTorches() < 2) missing.add("驿灯照明(" + c.lanternsOrTorches() + "/2)");
                if (c.lecternsOrSigns() < 1) missing.add("驿簿讲台或告示牌(0/1)");
            }
            case DEEPWATER_WHARF -> {
                if (c.planksOrSlabs() < 10) missing.add("栈桥木板/台阶(" + c.planksOrSlabs() + "/10)");
                if (c.waterBlocks() < 10) missing.add("泊位深水(" + c.waterBlocks() + "/10)");
                if (c.barrelsOrChests() < 2) missing.add("货栈木桶/箱(" + c.barrelsOrChests() + "/2)");
                if (c.lanternsOrTorches() < 2) missing.add("航标灯笼(" + c.lanternsOrTorches() + "/2)");
            }
            case MUNICIPAL_GUILDHALL -> {
                if (c.roofBlocks() < 14) missing.add("公所大殿屋顶(" + c.roofBlocks() + "/14)");
                if (c.masonryBlocks() < 12) missing.add("砖石墙体(" + c.masonryBlocks() + "/12)");
                if (c.bells() + c.cartographyOrLecterns() < 1) missing.add("议事铜钟或讲台(0/1)");
                if (c.bannersOrCarpets() < 4) missing.add("行会挂毯/旗帜(" + c.bannersOrCarpets() + "/4)");
            }
            case MERCHANT_EXCHANGE -> {
                if (c.roofBlocks() < 10) missing.add("银庄屋顶(" + c.roofBlocks() + "/10)");
                if (c.ironBars() + c.masonryBlocks() < 8) missing.add("铁栅与砖石金库墙(" + (c.ironBars() + c.masonryBlocks()) + "/8)");
                if (c.barrelsOrChests() < 2) missing.add("银库箱桶(" + c.barrelsOrChests() + "/2)");
                if (c.cartographyOrLecterns() < 1) missing.add("票台讲台/制图台(0/1)");
            }
        }
        return missing.isEmpty() ? null : ("【" + kind.label + "】7×7×5 空间尚缺：" + String.join("、", missing));
    }

    public static CivicScan scanCivicEnvelope(Block center) {
        int roof = 0, fences = 0, hay = 0, lights = 0, signs = 0, planks = 0, water = 0;
        int containers = 0, masonry = 0, bells = 0, banners = 0, bars = 0, desks = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (center.getRelative(dx, 1, dz).getLightFromSky() < 14) roof++;
            }
        }
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -2; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    Material m = center.getRelative(dx, dy, dz).getType();
                    if (m.isAir()) continue;
                    if (Tag.FENCES.isTagged(m) || Tag.WALLS.isTagged(m) || Tag.FENCE_GATES.isTagged(m)) fences++;
                    if (m == Material.HAY_BLOCK) hay++;
                    if (m == Material.LANTERN || m == Material.SOUL_LANTERN || m == Material.TORCH || m == Material.WALL_TORCH) lights++;
                    if (m == Material.LECTERN || Tag.ALL_SIGNS.isTagged(m)) signs++;
                    if (Tag.PLANKS.isTagged(m) || Tag.SLABS.isTagged(m) || Tag.LOGS.isTagged(m)) planks++;
                    if (m == Material.WATER) water++;
                    if (m == Material.BARREL || m == Material.CHEST || m == Material.TRAPPED_CHEST) containers++;
                    if (isMasonry(m)) masonry++;
                    if (m == Material.BELL) bells++;
                    if (Tag.BANNERS.isTagged(m) || Tag.WOOL_CARPETS.isTagged(m) || Tag.WOOL.isTagged(m)) banners++;
                    if (m == Material.IRON_BARS || m == Material.IRON_DOOR) bars++;
                    if (m == Material.LECTERN || m == Material.CARTOGRAPHY_TABLE) desks++;
                }
            }
        }
        return new CivicScan(roof, fences, hay, lights, signs, planks, water, containers, masonry, bells, banners, bars, desks);
    }

    public boolean hasCivicWorkAt(int cx, int cz, CivicWorkKind kind) throws SQLException {
        return s.number("SELECT count(*) FROM civic_work WHERE cx=? AND cz=? AND kind=?", cx, cz, kind.name()) > 0;
    }

    public boolean polityHasGuildhall(String polity) throws SQLException {
        if (polity == null) return false;
        return s.number("SELECT count(*) FROM civic_work WHERE polity=? AND kind='MUNICIPAL_GUILDHALL'", polity) > 0;
    }

    public void registerCivicWork(Player p, CivicWorkKind kind) throws SQLException {
        Block target = p.getTargetBlockExact(6);
        require(target != null && target.getWorld() == realm.world, "请瞄准市政设施的核心方块（讲台、木桶、铜钟或制图台）");
        String actor = p.getUniqueId().toString();
        int cx = target.getX() >> 4, cz = target.getZ() >> 4;
        String localTitle = s.owner(cx, cz);
        require(localTitle != null && actor.equals(s.title(localTitle).seal()),
                "市政与商贸公共工程须建于本领辖区内并由现任持印人核准验收");
        require(!hasCivicWorkAt(cx, cz, kind), "本区块已建有【" + kind.label + "】");

        String err = auditCivicWork(kind, scanCivicEnvelope(target));
        require(err == null, err);

        switch (kind) {
            case POSTAL_RELAY -> {
                boolean paid = consumeSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.WARHORSE_TACK, 1)
                        || consumeSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.WAINWRIGHT_KIT, 1);
                require(paid, "设立【帝国驿站马坊】须背包备妥【披甲鞍辔 ×1】或【铁箍辎重车架 ×1】");
            }
            case DEEPWATER_WHARF -> require(consumeSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.PINE_PITCH, 2),
                    "设立【深水商港栈桥】须背包备妥林区【松脂沥青 ×2】涂刷船桩防腐");
            case MUNICIPAL_GUILDHALL -> require(consumeSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.BROADCLOTH_TEXTILE, 2),
                    "设立【市政行会公所】须背包备妥【精纺呢绒 ×2】悬挂行会徽帷");
            case MERCHANT_EXCHANGE -> require(consumeSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL, 1),
                    "设立【商会银庄票号】须背包备妥【精锻钢锭 ×1】铸造金库铁锁");
        }

        String polity = s.politics.nation(localTitle) == null ? "crown" : s.politics.nation(localTitle);
        s.update("INSERT INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES(?,?,?,?,?,?,?,?)",
                kind.name(), polity, actor, target.getX(), target.getY(), target.getZ(), cx, cz);
        if (kind == CivicWorkKind.MUNICIPAL_GUILDHALL && realm.estates != null) {
            realm.estates.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, 8);
        }
        realm.changed();
        p.getWorld().playSound(target.getLocation(), Sound.BLOCK_BELL_USE, 1.1f, 1.1f);
        p.sendMessage(Component.text("◆ 市政竣工：已核验建成【" + kind.label + "】(" + cx + "," + cz
                + ") —— " + kind.effectSummary + "！", NamedTextColor.GOLD));
    }

    // ==================== 4. MERCHANT BILLS OF EXCHANGE (商会承兑汇票 Wechselbrief) ====================

    public boolean isNearMerchantExchange(Location loc) throws SQLException {
        try (var q = s.sql("SELECT x,y,z FROM civic_work WHERE kind='MERCHANT_EXCHANGE'");
             var r = q.executeQuery()) {
            while (r.next()) {
                double dx = loc.getX() - (r.getInt(1) + 0.5);
                double dy = loc.getY() - (r.getInt(2) + 0.5);
                double dz = loc.getZ() - (r.getInt(3) + 0.5);
                if (dx * dx + dy * dy + dz * dz <= 64.0) return true;
            }
        }
        return false;
    }

    public int createBackedBillRecord(String issuerActor, int silverAmount, int season) throws SQLException {
        require(silverAmount >= 12 && silverAmount <= 2400, "单张商会承兑汇票面额须在 12 至 2400 银币之间（即 1 至 200 金粒等值）");
        String serial = "WB-" + (1000 + s.number("SELECT count(*) FROM bill_of_exchange")) + "-" + Math.abs(issuerActor.hashCode() % 900 + 100);
        return s.atomic(() -> {
            s.update("INSERT INTO bill_of_exchange(serial,issuer,silver_amount,redeemed,created_season) VALUES(?,?,?,0,?)",
                    serial, issuerActor, silverAmount, season);
            return s.number("SELECT last_insert_rowid()");
        });
    }

    public int settleBackedBillRecord(int billId, String redeemerActor) throws SQLException {
        return s.atomic(() -> {
            int amount = s.number("SELECT silver_amount FROM bill_of_exchange WHERE id=? AND redeemed=0", billId);
            require(amount > 0, "此张商会承兑汇票已兑付核销或票号无效，严禁重复兑银！");
            require(s.update("UPDATE bill_of_exchange SET redeemed=1,redeemed_by=? WHERE id=? AND redeemed=0",
                    redeemerActor, billId) == 1, "汇票核销冲突");
            return amount;
        });
    }

    public void issuePhysicalBill(Player p, int silverAmount) throws SQLException {
        require(isNearMerchantExchange(p.getLocation()), "签发【商会承兑汇票】须亲赴任意已登记【商会银庄票号】八格内柜台办理");
        require(p.getInventory().firstEmpty() >= 0, "请腾出一个背包空位接取签章汇票");

        Inventory inv = p.getInventory();
        ItemStack silverProto = TollCoin.SILVER.stack(1);
        int silverCoins = 0, goldCoins = 0;
        for (ItemStack st : inv.getContents()) {
            if (st == null || st.isEmpty()) continue;
            if (st.isSimilar(silverProto)) silverCoins += st.getAmount();
            else if (st.getType() == Material.GOLD_NUGGET && !st.hasItemMeta()) goldCoins += st.getAmount();
        }
        int totalWealth = silverCoins + goldCoins * TollCoin.SILVER_PER_GOLD;
        require(totalWealth >= silverAmount, "随身实物金银不足：签发 " + silverAmount + " 银汇票需等值银币或金粒（1金粒=12银币；当前仅携 "
                + totalWealth + " 银等值）");

        int remainingToPay = silverAmount;
        int goldToTake = Math.min(goldCoins, remainingToPay / TollCoin.SILVER_PER_GOLD);
        if (goldToTake > 0) {
            removeExactCoins(inv, st -> st.getType() == Material.GOLD_NUGGET && !st.hasItemMeta(), goldToTake);
            remainingToPay -= goldToTake * TollCoin.SILVER_PER_GOLD;
        }
        if (remainingToPay > 0) {
            if (silverCoins >= remainingToPay) {
                removeExactCoins(inv, st -> st.isSimilar(silverProto), remainingToPay);
            } else {
                removeExactCoins(inv, st -> st.isSimilar(silverProto), silverCoins);
                remainingToPay -= silverCoins;
                removeExactCoins(inv, st -> st.getType() == Material.GOLD_NUGGET && !st.hasItemMeta(), 1);
                int change = TollCoin.SILVER_PER_GOLD - remainingToPay;
                if (change > 0) inv.addItem(TollCoin.SILVER.stack(change));
            }
        }

        int season = s.number("SELECT v FROM setting WHERE k='season'");
        int billId = createBackedBillRecord(p.getUniqueId().toString(), silverAmount, season);
        String serial = s.value("SELECT serial FROM bill_of_exchange WHERE id=?", billId);

        String issuerName = realm != null ? realm.display(p.getUniqueId().toString()) : p.getName();
        ItemStack note = buildBillItem(billId, serial, silverAmount, issuerName);
        inv.addItem(note);
        p.getWorld().playSound(p.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 1.0f, 1.0f);
        p.sendMessage(Component.text("◆ 汇票签发：已存入足额金银，签发【商会承兑汇票 " + serial + "】（面额 "
                + silverAmount + " 银）！长途贸易免受重币负重之苦。", NamedTextColor.GOLD));
    }


    public ItemStack buildBillItem(int billId, String serial, int silverAmount, String issuerName) {
        ItemStack note = new ItemStack(Material.PAPER, 1);
        note.editMeta(meta -> {
            meta.displayName(Component.text("商会承兑汇票 · " + silverAmount + " 银", NamedTextColor.GOLD));
            meta.lore(List.of(
                    Component.text("票号：" + serial + "（100% 实物金银足额准备金背书）", NamedTextColor.YELLOW),
                    Component.text("出票商号：" + issuerName, NamedTextColor.GRAY),
                    Component.text("持票至天下任意【商会银庄票号】潜行右键票台即可见票即付", NamedTextColor.AQUA)
            ));
            meta.getPersistentDataContainer().set(billIdKey, PersistentDataType.INTEGER, billId);
        });
        return note;
    }

    public void redeemPhysicalBill(Player p) throws SQLException {
        require(isNearMerchantExchange(p.getLocation()), "兑付【商会承兑汇票】须在已登记【商会银庄票号】八格内办理");
        ItemStack held = p.getInventory().getItemInMainHand();
        require(held.getType() == Material.PAPER && held.hasItemMeta()
                && held.getItemMeta().getPersistentDataContainer().has(billIdKey, PersistentDataType.INTEGER),
                "请主手持有效的【商会承兑汇票】办理见票兑银");
        int billId = Objects.requireNonNull(held.getItemMeta().getPersistentDataContainer().get(billIdKey, PersistentDataType.INTEGER));
        int silverAmount = settleBackedBillRecord(billId, p.getUniqueId().toString());
        held.subtract();

        int goldOut = silverAmount / TollCoin.SILVER_PER_GOLD;
        int silverOut = silverAmount % TollCoin.SILVER_PER_GOLD;
        if (goldOut > 0) {
            p.getInventory().addItem(TollCoin.GOLD.stack(goldOut)).values()
                    .forEach(rem -> p.getWorld().dropItemNaturally(p.getLocation(), rem));
        }
        if (silverOut > 0) {
            p.getInventory().addItem(TollCoin.SILVER.stack(silverOut)).values()
                    .forEach(rem -> p.getWorld().dropItemNaturally(p.getLocation(), rem));
        }
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.15f);
        p.sendMessage(Component.text("◆ 见票即付：汇票已核销，兑出实物【金粒 ×" + goldOut + " + 银币 ×" + silverOut
                + "】（折合 " + silverAmount + " 银）！", NamedTextColor.GOLD));
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDiegeticEconomyInteract(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (!p.isSneaking() || p.getWorld() != realm.world || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        ItemStack held = p.getInventory().getItemInMainHand();

        if ((b.getType() == Material.LECTERN || b.getType() == Material.CARTOGRAPHY_TABLE || b.getType() == Material.BARREL)
                && held.getType() == Material.PAPER && held.hasItemMeta()
                && held.getItemMeta().getPersistentDataContainer().has(billIdKey, PersistentDataType.INTEGER)) {
            e.setCancelled(true);
            try {
                redeemPhysicalBill(p);
            } catch (IllegalArgumentException | SQLException ex) {
                p.sendActionBar(Component.text(ex.getMessage(), NamedTextColor.RED));
            }
        }
    }

    private static boolean isMasonry(Material m) {
        String n = m.name();
        return n.contains("STONE_BRICK") || n.contains("DEEPSLATE_BRICK") || n.contains("BRICKS")
                || m == Material.SMOOTH_STONE || m == Material.COBBLESTONE || Tag.WALLS.isTagged(m);
    }

    private int countSpecialty(Inventory inv, RegionalResourceOverhaul.SpecialtyGood good) {
        int sum = 0;
        for (ItemStack st : inv.getContents()) {
            if (realm.resources.isSpecialty(st, good)) sum += st.getAmount();
        }
        return sum;
    }

    private void consumeSpecialty(Inventory inv, RegionalResourceOverhaul.SpecialtyGood good, int amount) {
        int left = amount;
        for (int i = 0; i < inv.getSize() && left > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (!realm.resources.isSpecialty(st, good)) continue;
            int take = Math.min(left, st.getAmount());
            inv.setItem(i, st.getAmount() == take ? null : st.asQuantity(st.getAmount() - take));
            left -= take;
        }
    }

    private boolean consumeSpecialtyFromPlayer(Player p, RegionalResourceOverhaul.SpecialtyGood good, int amount) {
        if (realm == null || realm.resources == null) return false;
        if (countSpecialty(p.getInventory(), good) < amount) return false;
        consumeSpecialty(p.getInventory(), good, amount);
        return true;
    }

    private static void removeExactCoins(Inventory inv, java.util.function.Predicate<ItemStack> pred, int count) {
        int left = count;
        for (int i = 0; i < inv.getSize() && left > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (st == null || st.isEmpty() || !pred.test(st)) continue;
            int take = Math.min(left, st.getAmount());
            inv.setItem(i, st.getAmount() == take ? null : st.asQuantity(st.getAmount() - take));
            left -= take;
        }
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        if (a.length >= 2) {
            switch (a[1]) {
                case "aqueduct" -> registerAqueductAtBlock(p, p.getTargetBlockExact(6));
                case "invest" -> investChunkDevelopment(p, cx, cz);
                case "civic" -> {
                    require(a.length >= 3, "请指定市政设施类型");
                    registerCivicWork(p, CivicWorkKind.parse(a[2]));
                }
                case "bill" -> {
                    int amt = a.length >= 3 ? Integer.parseInt(a[2]) : 60;
                    issuePhysicalBill(p, amt);
                }
                case "redeem" -> redeemPhysicalBill(p);
                default -> { }
            }
        }
        openEconomyDialog(p, cx, cz);
    }

    public void openEconomyDialog(Player p, int cx, int cz) throws SQLException {
        int baseDev = baseDevelopmentAt(cx, cz);
        int effDev = effectiveDevelopmentAt(cx, cz);
        boolean irrigated = isChunkAqueductIrrigated(cx, cz);
        DevelopmentRequirement nextReq = baseDev < 30 ? requirementForNextLevel(baseDev) : null;

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();

        body.add(text("脚下区块 (" + cx + ", " + cz + ") · 综合开发度 " + effDev + " / 30（基础营造 " + baseDev
                + " 级）｜赋税税基 " + taxYieldMultiplierPercent(effDev) + "% · 控制加成 +" + controlBonusForDevelopment(effDev)
                + "% · 市场准入 +" + marketAccessBonusForDevelopment(effDev) + "%"));
        body.add(text("石砌引水渠与渡槽：" + (irrigated ? "【已通渠灌溉（旱塬免枯萎 + 水土肥力上限 +15%）】"
                : "未通渠（砌筑通水石砖槽壁连接天然绿洲/河道或邻区水渠，携【海贝灰浆×2】验收）")));
        if (nextReq != null) {
            body.add(text("下一级区块开发营造（升至 " + nextReq.nextLevel() + " 级）：需实物二级制成品【" + nextReq.description()
                    + "】（置于瞄准木桶/箱子或随身背包）。"));
            buttons.add(command("投入制成品提升区块开发度", "realm economy invest"));
        }
        buttons.add(command("核验眼前石砌引水渠/渡槽", "realm economy aqueduct"));

        for (CivicWorkKind k : CivicWorkKind.values()) {
            boolean built = hasCivicWorkAt(cx, cz, k);
            body.add(text("· 【" + k.label + "】" + (built ? "（本区块已建成）" : "") + "：" + k.requirement + "\n  功用：" + k.effectSummary));
            if (!built) {
                buttons.add(command("核验建成 · " + k.label, "realm economy civic " + k.name()));
            }
        }
        if (isNearMerchantExchange(p.getLocation())) {
            buttons.add(command("银庄出票 · 60银承兑汇票", "realm economy bill 60"));
            buttons.add(command("银庄出票 · 240银承兑汇票", "realm economy bill 240"));
            buttons.add(command("兑付手中承兑汇票", "realm economy redeem"));
        }
        buttons.add(command("柔性作坊I-III级扩建", "realm workshop"));
        buttons.add(command("地质贫富探矿", "realm prospect"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "中世纪深度经济建设、水利与银庄汇票", body, List.of(), buttons, 2);
    }
}
