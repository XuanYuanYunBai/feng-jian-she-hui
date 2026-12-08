package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Foundational medieval resource exclusivity, 12 differentiated secondary manufactured goods
 * (each possessing both peacetime development utility and wartime military/sustainment utility),
 * Mending abolition, Inter-Realm Trade Charters & Embargoes, and Pure Player-Driven Floating Market Pricing
 * (with temporary pre-Emperor regency bootstrap quotes permanently deleted once any player becomes Emperor).
 */
public final class RegionalResourceOverhaul implements Listener {
    public enum OreCategory {
        IRON("铁矿"),
        COPPER("铜锡矿"),
        GOLD("金砂矿"),
        COAL("煤矿"),
        PRECIOUS_GEM("深层晶矿");

        public final String label;
        OreCategory(String label) {
            this.label = label;
        }

        public static OreCategory fromMaterial(Material m) {
            return switch (m) {
                case IRON_ORE, DEEPSLATE_IRON_ORE -> IRON;
                case COPPER_ORE, DEEPSLATE_COPPER_ORE -> COPPER;
                case GOLD_ORE, DEEPSLATE_GOLD_ORE -> GOLD;
                case COAL_ORE, DEEPSLATE_COAL_ORE -> COAL;
                case DIAMOND_ORE, DEEPSLATE_DIAMOND_ORE, EMERALD_ORE, DEEPSLATE_EMERALD_ORE,
                     LAPIS_ORE, DEEPSLATE_LAPIS_ORE, REDSTONE_ORE, DEEPSLATE_REDSTONE_ORE -> PRECIOUS_GEM;
                default -> null;
            };
        }
    }

    /**
     * Complete 12-item Secondary Manufactured & Regional Strategic Goods Matrix.
     * Every item uses a 64-stackable base material for physical barrel market lots, requires differentiated
     * cross-biome raw inputs, and provides BOTH a concrete Development mechanic and a Military/Sustainment mechanic.
     */
    public enum SpecialtyGood {
        COKING_COAL("冶金焦煤", Material.COAL, ProximityControl.Zone.HIGHLAND_MOUNTAIN, "coking_coal",
                "山地原煤 ×3（高炉潜行干馏）",
                "内政：庄园铁匠铺免炉渣损耗、矿镐修缮效率提升",
                "军事：高炉热锻精钢标准燃料，精炼钢坊炼钢主料"),
        SALTPETER_FLUX("助熔硝石", Material.GLOWSTONE_DUST, ProximityControl.Zone.ARID_STEPPE, "saltpeter_flux",
                "旱塬盐滩刮硝 / 金铜伴生盐脉",
                "内政：潜行右键特许矿场岩层松岩爆破，提振深井采出率",
                "军事：水釜淬火脱杂炼「精粹」耐久兵械，配制城头猛火沸釜"),
        FLAX_CORDAGE("亚麻弦索", Material.STRING, ProximityControl.Zone.RIVER_PLAINS, "flax_cordage",
                "河谷小麦秸麻 ×3（织布机潜行绩麻或秋收伴生）",
                "内政：潜行右键水磨磨石升级传动绞索，提升面粉工班效率",
                "军事：绞盘重弩挂弦、投石机远射强索(+25%)，维持【重弩手】编制"),
        STRUCTURAL_HEARTWOOD("栋梁硬木", Material.STRIPPED_OAK_LOG, ProximityControl.Zone.WOODLAND, "structural_heartwood",
                "林莽百年乔木芯材",
                "内政：特许深井矿场每3班防塌支柱刚需、战后焦土屋舍重建",
                "军事：打造重型攻城槌与辎重车架，维持【庄户长矛兵】长杆方阵"),
        HEAVY_LEATHER("重鞣熟革", Material.LEATHER, ProximityControl.Zone.WOODLAND, "heavy_leather",
                "林区生皮革 ×2 + 海岸官盐 ×1 + 单宁树皮（水釜重鞣）",
                "内政：潜行右键高炉加装重革鼓风箱，钢坯保温时长翻倍",
                "军事：步兵皮锁甲衬带、盾牌握带及合成重骑【披甲鞍辔】"),
        PINE_PITCH("松脂沥青", Material.HONEYCOMB, ProximityControl.Zone.WOODLAND, "pine_pitch",
                "林莽针叶松木 ×2（营火潜行熬脂）",
                "内政：航船与渡口栈桥捻缝防漏、合成耐腐辎重车架",
                "军事：配重投石机【松脂焚城火弹】（高破门+烈焰灼烧）"),
        LIME_MORTAR("海贝灰浆", Material.CLAY_BALL, ProximityControl.Zone.COAST_MARSH, "lime_mortar",
                "海岸沙砾/黏土/贝壳 ×2（营火或灰浆窑煅烧）",
                "内政：抹缝加固密封粮窖、潜行右键圆石路铺筑最高级石铺官道",
                "军事：灌缝加固石砖城垣(+36城防分)激活 3×3 要塞控制区(ZOC)"),
        TEMPERED_STEEL("精锻钢锭", Material.IRON_INGOT, ProximityControl.Zone.HIGHLAND_MOUNTAIN, "tempered_steel",
                "山地铁锭 ×2 + 冶金焦煤 ×1 + 旱塬助熔硝石 ×1（精炼钢坊）",
                "内政：潜行右键耕地锻造【重型铁铧犁】深耕，立即恢复地力 +25%",
                "军事：维持【国土佣仆/攻城工兵】重甲钢材，抢修铁栅城门 +160 耐久"),
        BROADCLOTH_TEXTILE("精纺呢绒", Material.WHITE_CARPET, ProximityControl.Zone.RIVER_PLAINS, "broadcloth_textile",
                "山地/旱塬羊毛 ×3 + 河谷亚麻弦索 ×1（织造染坊）",
                "内政：潜行右键议事厅讲台陈设挂毯，市民与平民满意度 +10",
                "军事：右键士卒披挂【絮甲内衬】(+6护盾)，车营大帐扩充补给半径"),
        WARHORSE_TACK("披甲鞍辔", Material.RABBIT_HIDE, ProximityControl.Zone.ARID_STEPPE, "warhorse_tack",
                "林区重鞣熟革 ×2 + 山地精锻钢(或铁锭×2)（战马马厩）",
                "内政：右键坐骑披挂快马驿鞍，长途驿运与坐骑疾驰提速",
                "军事：组建与跨产区维持【重装骑枪骑士】核心马具（缺鞍马则失骑）"),
        WAINWRIGHT_KIT("铁箍辎重车架", Material.RAIL, ProximityControl.Zone.WOODLAND, "wainwright_kit",
                "林区栋梁硬木 ×2 + 桥路铁件/精钢 ×1 + 松脂沥青 ×1（车作攻城场）",
                "内政：潜行右键断路工程现场抢修通车，改装大宗货运马车",
                "军事：构筑装甲【战地车营 Wagenburg】（双倍初始补给分+车阵掩护）"),
        MONASTIC_SALVE("修院草药膏", Material.GLISTERING_MELON_SLICE, ProximityControl.Zone.COAST_MARSH, "monastic_salve",
                "海岸官盐 ×1 + 草药蜜果/小麦 ×2（修院药庐熬制）",
                "内政：潜行右键庄厅粮桶防疫抚恤，抑制饥荒损耗并助庄民增丁 +8",
                "军事：战地军医急救包，右键重伤士卒瞬间恢复 +22 生命并振奋士气");

        public final String label;
        public final Material baseMaterial;
        public final ProximityControl.Zone nativeZone;
        public final String pdcKeyName;
        public final String recipeNote;
        public final String devNote;
        public final String milNote;

        SpecialtyGood(String label, Material baseMaterial, ProximityControl.Zone nativeZone,
                      String pdcKeyName, String recipeNote, String devNote, String milNote) {
            this.label = label;
            this.baseMaterial = baseMaterial;
            this.nativeZone = nativeZone;
            this.pdcKeyName = pdcKeyName;
            this.recipeNote = recipeNote;
            this.devNote = devNote;
            this.milNote = milNote;
        }

        public static SpecialtyGood byLabel(String label) {
            if (label == null) return null;
            for (var g : values()) {
                if (g.label.equals(label) || g.name().equalsIgnoreCase(label)) return g;
            }
            return null;
        }
    }

    public enum QuoteMode {
        PLAYER_FLOATING("玩家商站浮动市价"),
        PRE_EMPEROR_BOOTSTRAP("无帝摄政期开荒暂参价"),
        FREE_UNQUOTED("自由议价（待玩家商站首单开盘）");

        public final String label;
        QuoteMode(String label) { this.label = label; }
    }

    public record MarketQuote(String goods, Double silverPerUnit, QuoteMode mode,
                              int settledSamples, int activeAskCount, int activeBidCount,
                              Double bestAskSilver, Double bestBidSilver) {
        public String summaryLine() {
            if (mode == QuoteMode.PLAYER_FLOATING && silverPerUnit != null) {
                String spread = "";
                if (bestBidSilver != null || bestAskSilver != null) {
                    spread = "（买 " + (bestBidSilver == null ? "-" : String.format(Locale.ROOT, "%.1f", bestBidSilver))
                            + " / 卖 " + (bestAskSilver == null ? "-" : String.format(Locale.ROOT, "%.1f", bestAskSilver)) + "）";
                }
                return String.format(Locale.ROOT, "实盘浮动 %.2f 银/件%s · 成交样本 %d", silverPerUnit, spread, settledSamples);
            }
            if (mode == QuoteMode.PRE_EMPEROR_BOOTSTRAP && silverPerUnit != null) {
                return String.format(Locale.ROOT, "开服暂参 %.2f 银/件（玩家登基为帝或商站挂牌后自动废除）", silverPerUnit);
            }
            return "无系统定价 · 由各家商站自主挂牌博弈";
        }
    }

    public record TradeCharterRow(int id, String exporterPolity, String importerPolity,
                                  String exportGood, int exportLot, String importGood, int importLot,
                                  int tariffDiscount, String status, int createdSeason) {}

    public static final int ARID_OASIS_MIN_WATER_BLOCKS = 12;

    private final RealmStore s;
    private final RealmService realm;
    private final Map<SpecialtyGood, NamespacedKey> goodKeys = new EnumMap<>(SpecialtyGood.class);
    private final Map<Location, Long> leatherBellowsUntil = new HashMap<>();

    public RegionalResourceOverhaul(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        for (var g : SpecialtyGood.values()) {
            goodKeys.put(g, realm == null
                    ? new NamespacedKey("feudalsurvey", g.pdcKeyName)
                    : new NamespacedKey(realm.plugin, g.pdcKeyName));
        }

        s.update("""
            CREATE TABLE IF NOT EXISTS trade_charter(
              id INTEGER PRIMARY KEY,
              exporter_polity TEXT NOT NULL REFERENCES title(id),
              importer_polity TEXT NOT NULL REFERENCES title(id),
              export_good TEXT NOT NULL,
              export_lot INTEGER NOT NULL,
              import_good TEXT NOT NULL,
              import_lot INTEGER NOT NULL,
              tariff_discount INTEGER NOT NULL DEFAULT 50,
              status TEXT NOT NULL DEFAULT '待签署',
              created_season INTEGER NOT NULL DEFAULT 0)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS trade_embargo(
              issuer_polity TEXT NOT NULL REFERENCES title(id),
              target_polity TEXT NOT NULL REFERENCES title(id),
              reason TEXT NOT NULL,
              season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(issuer_polity, target_polity)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_saltpan_gather(
              cx INTEGER NOT NULL, cz INTEGER NOT NULL,
              gathered INTEGER NOT NULL DEFAULT 0,
              season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS market_bootstrap_quote(
              goods TEXT PRIMARY KEY,
              silver_per_unit REAL NOT NULL) WITHOUT ROWID""");

        initializeOrPurgeBootstrapQuotes();

        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    // ==================== PURE PLAYER-DRIVEN FLOATING PRICE DISCOVERY ====================

    /**
     * Checks if a human player has ever ascended to the Imperial throne (`crown`).
     * The moment a player becomes Emperor, ALL pre-market bootstrap prices are permanently deleted!
     */
    public boolean isPlayerEmperorSeated() throws SQLException {
        if (s.number("SELECT v FROM setting WHERE k='first_player_emperor'") == 1) {
            return true;
        }
        String crownSeal = s.value("SELECT seal FROM title WHERE id='crown'");
        if (crownSeal != null && Succession.isPlayer(crownSeal)) {
            s.update("INSERT OR IGNORE INTO setting VALUES('first_player_emperor','1')");
            return true;
        }
        return false;
    }

    /** Permanently deletes all temporary bootstrap reference prices once a player becomes Emperor. */
    public void purgeBootstrapPricesOnPlayerEmperor() throws SQLException {
        s.update("DELETE FROM market_bootstrap_quote");
    }

    private void initializeOrPurgeBootstrapQuotes() throws SQLException {
        if (isPlayerEmperorSeated()) {
            purgeBootstrapPricesOnPlayerEmperor();
            return;
        }
        if (s.number("SELECT count(*) FROM market_bootstrap_quote") > 0) return;
        // Temporary pre-Emperor regency seed quotes ONLY used when 0 player stalls exist for a good
        Map<String, Double> seeds = new LinkedHashMap<>();
        seeds.put("小麦", 0.5);
        seeds.put("干草", 1.5);
        seeds.put("原木", 0.8);
        seeds.put("羊毛", 1.0);
        seeds.put("皮革", 1.5);
        seeds.put("铜锭", 1.2);
        seeds.put("铁锭", 2.5);
        seeds.put("金锭", 12.0);
        seeds.put("桥路铁件", 3.0);
        seeds.put("官盐", 2.0);
        seeds.put("盐腌肉脯", 2.5);
        seeds.put("冶金焦煤", 2.8);
        seeds.put("助熔硝石", 3.0);
        seeds.put("亚麻弦索", 2.2);
        seeds.put("栋梁硬木", 2.4);
        seeds.put("重鞣熟革", 3.2);
        seeds.put("松脂沥青", 2.2);
        seeds.put("海贝灰浆", 2.0);
        seeds.put("精锻钢锭", 6.5);
        seeds.put("精纺呢绒", 5.0);
        seeds.put("披甲鞍辔", 7.5);
        seeds.put("铁箍辎重车架", 7.0);
        seeds.put("修院草药膏", 4.5);
        for (var e : seeds.entrySet()) {
            s.update("INSERT OR IGNORE INTO market_bootstrap_quote VALUES(?,?)", e.getKey(), e.getValue());
        }
    }

    /**
     * Pure Player-Market Price Discovery:
     * 1. Zero system NPC shops exist anywhere.
     * 2. If a player has ascended as Emperor, `market_bootstrap_quote` is permanently purged.
     * 3. Whenever any player stall has settled trades (`market_reference`) OR active live orders (`bid`),
     *    the quote floats 100% dynamically from real player trade medians & live order-book bid/ask prices!
     * 4. Only before any player becomes Emperor AND before any player stall lists `goods`, the temporary
     *    regency bootstrap quote is shown.
     */
    public MarketQuote discoverMarketQuote(String goods) throws SQLException {
        if (isPlayerEmperorSeated()) {
            if (s.number("SELECT count(*) FROM market_bootstrap_quote") > 0) {
                purgeBootstrapPricesOnPlayerEmperor();
            }
        }

        Double settledSilver = null;
        int samples = 0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='view' AND name='market_reference'") != null) {
            try (var q = s.sql("SELECT silver, samples FROM market_reference WHERE goods=?", goods);
                 var r = q.executeQuery()) {
                if (r.next() && r.getObject(1) != null) {
                    settledSilver = r.getDouble(1);
                    samples = r.getInt(2);
                }
            }
        }

        Double bestAsk = null, bestBid = null;
        int askCount = 0, bidCount = 0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='bid'") != null
                && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='stall'") != null) {
            try (var q = s.sql("""
                SELECT b.ask, b.price, b.lot, b.currency
                FROM bid b JOIN stall t ON t.id=b.stall
                WHERE b.goods=? AND b.remaining>0 AND t.x IS NOT NULL""", goods);
                 var r = q.executeQuery()) {
                while (r.next()) {
                    boolean isAsk = r.getInt(1) != 0;
                    int price = r.getInt(2), lot = Math.max(1, r.getInt(3));
                    String curr = r.getString(4);
                    double mult = "GOLD".equalsIgnoreCase(curr) ? TollCoin.SILVER_PER_GOLD
                            : ("COPPER".equalsIgnoreCase(curr) ? 0.125 : 1.0);
                    double unitSilver = (price * mult) / lot;
                    if (isAsk) {
                        askCount++;
                        if (bestAsk == null || unitSilver < bestAsk) bestAsk = unitSilver;
                    } else {
                        bidCount++;
                        if (bestBid == null || unitSilver > bestBid) bestBid = unitSilver;
                    }
                }
            }
        }

        // Case 1: Real player stall activity exists -> 100% player-driven floating price!
        if (settledSilver != null || askCount > 0 || bidCount > 0) {
            Double bookAnchor = (bestAsk != null && bestBid != null) ? (bestAsk + bestBid) / 2.0
                    : (bestAsk != null ? bestAsk : bestBid);
            double floating;
            if (settledSilver != null && bookAnchor != null) {
                floating = settledSilver * 0.70 + bookAnchor * 0.30;
            } else if (settledSilver != null) {
                floating = settledSilver;
            } else {
                floating = bookAnchor;
            }
            return new MarketQuote(goods, Math.round(floating * 100.0) / 100.0, QuoteMode.PLAYER_FLOATING,
                    samples, askCount, bidCount, bestAsk, bestBid);
        }

        // Case 2: No player stall quotes yet; check if pre-Emperor regency bootstrap still exists
        String bootRaw = s.value("SELECT silver_per_unit FROM market_bootstrap_quote WHERE goods=?", goods);
        if (bootRaw != null && !isPlayerEmperorSeated()) {
            return new MarketQuote(goods, Double.parseDouble(bootRaw), QuoteMode.PRE_EMPEROR_BOOTSTRAP,
                    0, 0, 0, null, null);
        }

        // Case 3: Pure free market after player Emperor ascension with no active listings yet
        return new MarketQuote(goods, null, QuoteMode.FREE_UNQUOTED, 0, 0, 0, null, null);
    }

    // ==================== GEOLOGICAL & ECOLOGICAL EXCLUSIVITY ====================

    public static int computeGeologicalYield(ProximityControl.Zone zone, OreCategory ore,
                                             boolean charteredPit, int yLevel, int roll0To99) {
        int r = Math.floorMod(roll0To99, 100);
        return switch (ore) {
            case IRON -> switch (zone) {
                case HIGHLAND_MOUNTAIN -> (charteredPit && r < 45) ? 2 : (r < 25 ? 2 : 1);
                case WOODLAND -> charteredPit ? (r < 32 ? 1 : 0) : (r < 12 ? 1 : 0);
                case RIVER_PLAINS, COAST_MARSH, ARID_STEPPE -> charteredPit ? (r < 12 ? 1 : 0) : (r < 5 ? 1 : 0);
            };
            case COAL -> switch (zone) {
                case HIGHLAND_MOUNTAIN -> (charteredPit && r < 50) ? 2 : 1;
                case WOODLAND -> r < 35 ? 1 : 0;
                case RIVER_PLAINS, COAST_MARSH, ARID_STEPPE -> charteredPit ? (r < 15 ? 1 : 0) : (r < 8 ? 1 : 0);
            };
            case GOLD -> switch (zone) {
                case ARID_STEPPE -> (charteredPit && r < 50) ? 2 : (r < 30 ? 2 : 1);
                case HIGHLAND_MOUNTAIN -> charteredPit ? (r < 25 ? 1 : 0) : (r < 12 ? 1 : 0);
                case RIVER_PLAINS, WOODLAND, COAST_MARSH -> charteredPit ? (r < 8 ? 1 : 0) : 0;
            };
            case COPPER -> switch (zone) {
                case ARID_STEPPE -> (charteredPit && r < 45) ? 2 : 1;
                case HIGHLAND_MOUNTAIN -> r < 50 ? 1 : 0;
                case COAST_MARSH, WOODLAND, RIVER_PLAINS -> charteredPit ? (r < 15 ? 1 : 0) : (r < 6 ? 1 : 0);
            };
            case PRECIOUS_GEM -> {
                if (!charteredPit || yLevel > -16) yield r < 8 ? 1 : 0;
                yield switch (zone) {
                    case HIGHLAND_MOUNTAIN, ARID_STEPPE -> r < 75 ? 1 : 0;
                    default -> r < 15 ? 1 : 0;
                };
            }
        };
    }

    public static boolean isAridCropIrrigated(ProximityControl.Zone zone, int nearbyWaterBlocks) {
        if (zone != ProximityControl.Zone.ARID_STEPPE) return true;
        return nearbyWaterBlocks >= ARID_OASIS_MIN_WATER_BLOCKS;
    }

    public static boolean yieldsStructuralLogOnFell(ProximityControl.Zone zone, int roll0To99) {
        int r = Math.floorMod(roll0To99, 100);
        return switch (zone) {
            case WOODLAND -> true;
            case RIVER_PLAINS, HIGHLAND_MOUNTAIN -> r < 40;
            case COAST_MARSH -> r < 30;
            case ARID_STEPPE -> r < 15;
        };
    }

    public static boolean canBreedWarhorseInZone(ProximityControl.Zone zone, int roll0To99) {
        int r = Math.floorMod(roll0To99, 100);
        return switch (zone) {
            case ARID_STEPPE, RIVER_PLAINS -> true;
            case WOODLAND, HIGHLAND_MOUNTAIN -> r < 25;
            case COAST_MARSH -> r < 15;
        };
    }

    public static int countNearbyWaterBlocks(Block center, int radius) {
        int count = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -2; dy <= 1; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    Material t = center.getRelative(dx, dy, dz).getType();
                    if (t == Material.WATER || t == Material.BUBBLE_COLUMN) {
                        count++;
                        if (count >= ARID_OASIS_MIN_WATER_BLOCKS) return count;
                    }
                }
            }
        }
        return count;
    }

    public ItemStack createSpecialty(SpecialtyGood good, int amount) {
        ItemStack stack = new ItemStack(good.baseMaterial, Math.max(1, amount));
        NamespacedKey key = goodKeys.get(good);
        stack.editMeta(meta -> {
            meta.displayName(Component.text(good.label, NamedTextColor.GOLD));
            meta.lore(List.of(
                    Component.text("原料：" + good.recipeNote, NamedTextColor.GRAY),
                    Component.text(good.devNote, NamedTextColor.AQUA),
                    Component.text(good.milNote, NamedTextColor.YELLOW)
            ));
            meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
        });
        return stack;
    }

    public boolean isSpecialty(ItemStack stack, SpecialtyGood good) {
        if (stack == null || stack.isEmpty() || stack.getType() != good.baseMaterial || !stack.hasItemMeta()) return false;
        return stack.getItemMeta().getPersistentDataContainer().has(goodKeys.get(good), PersistentDataType.BYTE);
    }

    public SpecialtyGood identifySpecialty(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.hasItemMeta()) return null;
        var pdc = stack.getItemMeta().getPersistentDataContainer();
        for (var g : SpecialtyGood.values()) {
            if (stack.getType() == g.baseMaterial && pdc.has(goodKeys.get(g), PersistentDataType.BYTE)) return g;
        }
        return null;
    }

    public boolean hasUpgradedLeatherBellows(Location blastFurnaceLoc) {
        return leatherBellowsUntil.getOrDefault(blastFurnaceLoc, 0L) > System.currentTimeMillis();
    }

    // ==================== INTER-REALM TRADE CHARTERS & EMBARGOES ====================

    public int proposeTradeCharter(String exporterPolity, String importerPolity, String actor,
                                   String exportGood, int exportLot, String importGood, int importLot,
                                   int currentSeason) throws SQLException {
        require(!exporterPolity.equals(importerPolity), "跨邦贸易长单须在两个不同领邦之间缔结");
        require(actor.equals(s.title(exporterPolity).seal()), "须由供货方领邦持印人发起跨邦贸易契约");
        require(exportLot > 0 && exportLot <= 64 && importLot > 0 && importLot <= 64, "单批交割量须在 1–64 之间");
        require(!isEmbargoed(exporterPolity, importerPolity) && !isEmbargoed(importerPolity, exporterPolity),
                "双方正处于商业禁运状态，须先解除禁运或通过「商路破锁」战争迫开商路");
        s.update("""
            INSERT INTO trade_charter(exporter_polity,importer_polity,export_good,export_lot,import_good,import_lot,tariff_discount,status,created_season)
            VALUES(?,?,?,?,?,?,50,'待签署',?)""",
                exporterPolity, importerPolity, exportGood, exportLot, importGood, importLot, currentSeason);
        return s.number("SELECT last_insert_rowid()");
    }

    public void ratifyTradeCharter(int charterId, String actor) throws SQLException {
        String imp = s.value("SELECT importer_polity FROM trade_charter WHERE id=? AND status='待签署'", charterId);
        require(imp != null, "未找到待签署的跨邦贸易契约 #" + charterId);
        require(actor.equals(s.title(imp).seal()), "须由受货方领邦持印人副署生效");
        s.update("UPDATE trade_charter SET status='履约中' WHERE id=?", charterId);
    }

    public int activeTradeCharterCount(String polityId) throws SQLException {
        return s.number("""
            SELECT count(*) FROM trade_charter
            WHERE status='履约中' AND (exporter_polity=? OR importer_polity=?)""", polityId, polityId);
    }

    public boolean importsGoodViaCharter(String polityId, String goodLabel) throws SQLException {
        if (polityId == null) return false;
        return s.number("""
            SELECT count(*) FROM trade_charter
            WHERE status='履约中' AND ((importer_polity=? AND export_good=?) OR (exporter_polity=? AND import_good=?))""",
                polityId, goodLabel, polityId, goodLabel) > 0;
    }

    public int tradeCharterMarketBonus(String polityId) throws SQLException {
        if (polityId == null) return 0;
        int count = activeTradeCharterCount(polityId);
        int embargoesAgainst = s.number("SELECT count(*) FROM trade_embargo WHERE target_polity=?", polityId);
        return Math.clamp(count * 6 - embargoesAgainst * 8, -24, 18);
    }

    public void declareEmbargo(String issuerPolity, String targetPolity, String actor, String reason, int season) throws SQLException {
        require(!issuerPolity.equals(targetPolity), "不可对本邦实施商业禁运");
        require(actor.equals(s.title(issuerPolity).seal()), "须由领邦实际持印人颁布商业禁运令");
        s.update("INSERT OR REPLACE INTO trade_embargo VALUES(?,?,?,?)",
                issuerPolity, targetPolity, (reason == null || reason.isBlank()) ? "封锁战略物资出口" : reason, season);
        s.update("""
            UPDATE trade_charter SET status='因禁运中止'
            WHERE status='履约中' AND ((exporter_polity=? AND importer_polity=?) OR (exporter_polity=? AND importer_polity=?))""",
                issuerPolity, targetPolity, targetPolity, issuerPolity);
    }

    public void liftEmbargo(String issuerPolity, String targetPolity) throws SQLException {
        s.update("DELETE FROM trade_embargo WHERE issuer_polity=? AND target_polity=?", issuerPolity, targetPolity);
    }

    public void liftAllEmbargoesBetween(String polityA, String polityB) throws SQLException {
        s.update("""
            DELETE FROM trade_embargo
            WHERE (issuer_polity=? AND target_polity=?) OR (issuer_polity=? AND target_polity=?)""",
                polityA, polityB, polityB, polityA);
    }

    public boolean isEmbargoed(String stallHostPolity, String visitorActorOrPolity) throws SQLException {
        if (stallHostPolity == null || visitorActorOrPolity == null) return false;
        if (s.number("SELECT count(*) FROM trade_embargo WHERE issuer_polity=? AND target_polity=?",
                stallHostPolity, visitorActorOrPolity) > 0) {
            return true;
        }
        return s.number("""
            SELECT count(*) FROM trade_embargo e
            JOIN title t ON (t.id=e.target_polity OR t.parent=e.target_polity)
            WHERE e.issuer_polity=? AND t.seal=?""", stallHostPolity, visitorActorOrPolity) > 0;
    }

    public List<TradeCharterRow> chartersForPolity(String polityId) throws SQLException {
        var list = new ArrayList<TradeCharterRow>();
        try (var q = s.sql("""
            SELECT id,exporter_polity,importer_polity,export_good,export_lot,import_good,import_lot,tariff_discount,status,created_season
            FROM trade_charter WHERE exporter_polity=? OR importer_polity=? ORDER BY id DESC LIMIT 12""", polityId, polityId);
             var r = q.executeQuery()) {
            while (r.next()) {
                list.add(new TradeCharterRow(
                        r.getInt(1), r.getString(2), r.getString(3), r.getString(4), r.getInt(5),
                        r.getString(6), r.getInt(7), r.getInt(8), r.getString(9), r.getInt(10)));
            }
        }
        return list;
    }

    // ==================== MENDING ABOLITION & GEOLOGICAL MINING ====================

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemMend(PlayerItemMendEvent e) {
        if (realm == null || e.getPlayer().getWorld() != realm.world) return;
        e.setCancelled(true);
        e.getPlayer().sendActionBar(Component.text("经验修补魔咒已封印：中世纪兵甲器物磨损后须以精锻钢、熟革于铁匠铺修缮"));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAnvilBlockMending(PrepareAnvilEvent e) {
        if (realm == null || e.getView().getPlayer().getWorld() != realm.world) return;
        ItemStack second = e.getInventory().getSecondItem();
        if (second != null && second.hasItemMeta()) {
            boolean hasMend = second.getEnchantments().containsKey(Enchantment.MENDING);
            if (second.getItemMeta() instanceof EnchantmentStorageMeta bookMeta) {
                hasMend |= bookMeta.hasStoredEnchant(Enchantment.MENDING);
            }
            if (hasMend) e.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCoalAndGemMine(BlockBreakEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world || e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        Block b = e.getBlock();
        OreCategory cat = OreCategory.fromMaterial(b.getType());
        if (cat != OreCategory.COAL && cat != OreCategory.PRECIOUS_GEM) return;

        ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, b.getX(), b.getY(), b.getZ());
        int cx = b.getX() >> 4, cz = b.getZ() >> 4;
        boolean charteredPit = false;
        try {
            charteredPit = s.number("SELECT count(*) FROM pit WHERE cx=? AND cz=?", cx, cz) > 0;
        } catch (SQLException ignored) { }

        int roll = Math.floorMod(Objects.hash(b.getX(), b.getY(), b.getZ(), 17), 100);
        int yield = computeGeologicalYield(zone, cat, charteredPit, b.getY(), roll);
        e.setExpToDrop(0);
        e.setDropItems(false);

        if (yield <= 0) {
            b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5), new ItemStack(Material.COBBLESTONE, 1));
            e.getPlayer().sendActionBar(Component.text(zone.label + "非" + cat.label + "富集带"
                    + (charteredPit ? "，贫瘠岩层崩落为碎石" : "（未设特许深井矿场），仅采出伴生碎砾")));
            return;
        }

        if (cat == OreCategory.COAL) {
            b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5), new ItemStack(Material.COAL, 1));
            if (zone == ProximityControl.Zone.HIGHLAND_MOUNTAIN && (yield >= 2 || roll < 55)) {
                b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5), createSpecialty(SpecialtyGood.COKING_COAL, 1));
                e.getPlayer().sendActionBar(Component.text("高地煤脉精纯 · 采出【冶金焦煤】！"));
            }
        } else {
            Material drop = switch (b.getType()) {
                case DIAMOND_ORE, DEEPSLATE_DIAMOND_ORE -> Material.DIAMOND;
                case EMERALD_ORE, DEEPSLATE_EMERALD_ORE -> Material.EMERALD;
                case LAPIS_ORE, DEEPSLATE_LAPIS_ORE -> Material.LAPIS_LAZULI;
                default -> Material.REDSTONE;
            };
            b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5), new ItemStack(drop, yield));
        }
    }

    // ==================== DIEGETIC PRODUCTION & DUAL DEV/MILITARY APPLICATIONS ====================

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onRegionalCraftAndApply(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        if (b.getWorld() != realm.world) return;
        Player p = e.getPlayer();
        ItemStack main = p.getInventory().getItemInMainHand();
        ItemStack off = p.getInventory().getItemInOffHand();
        ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, b.getX(), b.getY(), b.getZ());
        SpecialtyGood heldSpec = identifySpecialty(main);

        // --- DEVELOPMENT APPLICATIONS OF SECONDARY MANUFACTURES ---
        if (p.isSneaking() && heldSpec != null) {
            try {
                // 1. Tempered Steel -> Heavy Iron Plowshare deep-tilling (+25% Three-Field fertility!)
                if (heldSpec == SpecialtyGood.TEMPERED_STEEL && b.getType() == Material.FARMLAND && realm.ecology != null) {
                    e.setCancelled(true);
                    int cx = b.getX() >> 4, cz = b.getZ() >> 4;
                    int cur = realm.ecology.fertility(cx, cz);
                    if (cur >= 100) {
                        p.sendActionBar(Component.text("本区良田地力已达 100%，无需重铧深耕"));
                        return;
                    }
                    main.subtract();
                    realm.ecology.applyCompost(cx, cz, realm.manors.register.season());
                    int after = realm.ecology.applyCompost(cx, cz, realm.manors.register.season());
                    b.getWorld().playSound(b.getLocation(), Sound.ITEM_HOE_TILL, 1.0f, 0.85f);
                    p.sendActionBar(Component.text("【重型精钢铧犁】深翻板结土壤 · 本区三圃地力跃升至 " + after + "%！", NamedTextColor.GOLD));
                    return;
                }
                // 2. Tempered Steel -> Emergency Portcullis Gate reinforcement (+160 HP!)
                if (heldSpec == SpecialtyGood.TEMPERED_STEEL && (b.getType() == Material.LEVER || b.getType() == Material.GRINDSTONE)) {
                    Integer gid = s.number("SELECT coalesce(max(id),0) FROM fort_gate WHERE wx=? AND wy=? AND wz=?", b.getX(), b.getY(), b.getZ());
                    if (gid > 0 && realm.siege != null) {
                        e.setCancelled(true);
                        var g = realm.siege.gate(gid);
                        if (g.hp() < g.maxHp()) {
                            main.subtract();
                            int nextHp = Math.min(g.maxHp(), g.hp() + 160);
                            s.update("UPDATE fort_gate SET hp=? WHERE id=?", nextHp, gid);
                            b.getWorld().playSound(b.getLocation(), Sound.BLOCK_ANVIL_USE, 1.0f, 1.1f);
                            p.sendActionBar(Component.text("以【精锻钢锭】重铸门枢 · 铁栅城门耐久恢复至 " + nextHp + "/" + g.maxHp(), NamedTextColor.GOLD));
                            return;
                        }
                    }
                }
                // 3. Broadcloth Textile -> Furnish Council Hall Lectern (+10 Burgher & Commoner Satisfaction!)
                if (heldSpec == SpecialtyGood.BROADCLOTH_TEXTILE && b.getType() == Material.LECTERN && realm.estates != null) {
                    String owner = s.owner(b.getX() >> 4, b.getZ() >> 4);
                    if (owner != null) {
                        e.setCancelled(true);
                        String polity = s.politics.nation(owner) == null ? owner : s.politics.nation(owner);
                        main.subtract();
                        realm.estates.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, 10);
                        b.getWorld().playSound(b.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 1.0f, 1.0f);
                        p.sendActionBar(Component.text("议事厅悬挂【精纺呢绒】锦帷 · " + s.title(polity).name() + " 市民满意度 +10、平民 +8！", NamedTextColor.GOLD));
                        return;
                    }
                }
                // 4. Shell Lime Mortar -> Upgrade cobblestone road chunk to highest-grade Imperial Paved Highway!
                if (heldSpec == SpecialtyGood.LIME_MORTAR && realm.proximity != null
                        && (b.getType() == Material.COBBLESTONE || b.getType() == Material.STONE_BRICKS || b.getType() == Material.GRAVEL)) {
                    e.setCancelled(true);
                    main.subtract();
                    if (b.getType() == Material.GRAVEL) b.setType(Material.STONE_BRICKS);
                    realm.proximity.recordRoadGrade(b.getX() >> 4, b.getZ() >> 4, ProximityControl.RoadGrade.PAVED);
                    b.getWorld().playSound(b.getLocation(), Sound.BLOCK_STONE_PLACE, 1.0f, 1.0f);
                    p.sendActionBar(Component.text("【海贝灰浆】浇筑石铺官道 · 本区块晋升为军用铺装大道（可达性低损 & 城防粮道加成）！", NamedTextColor.GOLD));
                    return;
                }
                // 5. Heavy Leather -> Upgrade Blast Furnace Bellows (60-minute double heat retention!)
                if (heldSpec == SpecialtyGood.HEAVY_LEATHER && b.getType() == Material.BLAST_FURNACE) {
                    e.setCancelled(true);
                    main.subtract();
                    leatherBellowsUntil.put(b.getLocation(), System.currentTimeMillis() + 3_600_000L);
                    b.getWorld().playSound(b.getLocation(), Sound.ENTITY_HORSE_SADDLE, 1.0f, 0.9f);
                    p.sendActionBar(Component.text("高炉加装【重鞣熟革鼓风箱】· 一小时内赤热钢坯保温窗口翻倍！", NamedTextColor.GOLD));
                    return;
                }
                // 6. Flax Cordage -> Rig Watermill Grindstone (+2 ration credit to enclosing manor!)
                if (heldSpec == SpecialtyGood.FLAX_CORDAGE && b.getType() == Material.GRINDSTONE) {
                    String manorId = s.value("SELECT manor FROM mill WHERE x=? AND y=? AND z=?", b.getX(), b.getY(), b.getZ());
                    if (manorId != null) {
                        e.setCancelled(true);
                        main.subtract();
                        s.update("UPDATE manor SET ration_credit = ration_credit + 35 WHERE id=?", manorId);
                        b.getWorld().playSound(b.getLocation(), Sound.UI_LOOM_TAKE_RESULT, 1.0f, 1.0f);
                        p.sendActionBar(Component.text("水磨换装【亚麻强力传动索】· 研磨增效折抵本庄 35 人季粮定额！", NamedTextColor.GOLD));
                        return;
                    }
                }
                // 7. Wainwright Kit -> Instant Road Repair on damaged road_work!
                if (heldSpec == SpecialtyGood.WAINWRIGHT_KIT && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='road_work'") != null) {
                    int fixed = s.update("UPDATE road_work SET result='车架抢修通车' WHERE (x>>4)=? AND (z>>4)=? AND result IS NULL",
                            b.getX() >> 4, b.getZ() >> 4);
                    if (fixed > 0) {
                        e.setCancelled(true);
                        main.subtract();
                        realm.changed();
                        b.getWorld().playSound(b.getLocation(), Sound.BLOCK_ANVIL_USE, 0.9f, 1.0f);
                        p.sendActionBar(Component.text("投入【铁箍辎重车架】抢修驿道 · 本区块断路隐患已彻底消除！", NamedTextColor.GOLD));
                        return;
                    }
                }
                // 8. Monastic Salve -> Manor Infirmary Public Health (+8 healthy residents!)
                if (heldSpec == SpecialtyGood.MONASTIC_SALVE && b.getType() == Material.BARREL) {
                    String manorId = s.value("SELECT id FROM manor WHERE owner=? AND west<=? AND east>=? AND north<=? AND south>=? LIMIT 1",
                            p.getUniqueId().toString(), b.getX(), b.getX(), b.getZ(), b.getZ());
                    if (manorId != null) {
                        e.setCancelled(true);
                        main.subtract();
                        s.update("UPDATE manor SET residents = min(max(residents, housing), residents + 8) WHERE id=?", manorId);
                        b.getWorld().playSound(b.getLocation(), Sound.ENTITY_VILLAGER_CELEBRATE, 0.9f, 1.1f);
                        p.sendActionBar(Component.text("施放【修院草药膏】防疫抚恤 · 庄园健康丁口净增 +8 人！", NamedTextColor.GREEN));
                        return;
                    }
                }
                // 9. Saltpeter Flux -> Chartered Mine Rock Blasting (clears spent ore block or boosts shift!)
                if (heldSpec == SpecialtyGood.SALTPETER_FLUX && (b.getType() == Material.STONE || b.getType() == Material.DEEPSLATE)) {
                    boolean inPit = s.number("SELECT count(*) FROM pit WHERE cx=? AND cz=?", b.getX() >> 4, b.getZ() >> 4) > 0;
                    if (inPit) {
                        e.setCancelled(true);
                        main.subtract();
                        b.setType(Material.COBBLESTONE);
                        b.getWorld().spawnParticle(Particle.EXPLOSION, b.getLocation().add(0.5, 0.5, 0.5), 2, 0.2, 0.2, 0.2);
                        b.getWorld().playSound(b.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 0.7f, 1.2f);
                        b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.8, 0.5), new ItemStack(Material.RAW_IRON, 1));
                        p.sendActionBar(Component.text("【助熔硝石】定向松岩爆破 · 震开深井夹层析出伴生矿砂！", NamedTextColor.GOLD));
                        return;
                    }
                }
            } catch (SQLException ignored) { }
        }

        // --- RAW FIELD EXTRACTION & BASIC REGIONAL PROCESSING ---
        if (zone == ProximityControl.Zone.ARID_STEPPE && p.isSneaking() && main.getType().name().endsWith("_SHOVEL")) {
            Material bt = b.getType();
            if (bt == Material.SANDSTONE || bt == Material.RED_SANDSTONE || bt == Material.TERRACOTTA || bt == Material.SAND || bt == Material.RED_SAND) {
                e.setCancelled(true);
                if (p.hasCooldown(main.getType())) return;
                try {
                    int cx = b.getX() >> 4, cz = b.getZ() >> 4;
                    int season = realm.manors.register.season();
                    int prevSeason = s.number("SELECT season FROM chunk_saltpan_gather WHERE cx=? AND cz=?", cx, cz);
                    int count = prevSeason == season ? s.number("SELECT gathered FROM chunk_saltpan_gather WHERE cx=? AND cz=?", cx, cz) : 0;
                    if (count >= 16) {
                        p.sendActionBar(Component.text("本区旱塬盐硝表壳本季已刮采殆尽（16/16），请赴别处盐滩或待下季析出"));
                        return;
                    }
                    s.update("INSERT OR REPLACE INTO chunk_saltpan_gather VALUES(?,?,?,?)", cx, cz, count + 1, season);
                    p.setCooldown(main.getType(), 30);
                    ItemStack flux = createSpecialty(SpecialtyGood.SALTPETER_FLUX, 1);
                    p.getInventory().addItem(flux).values().forEach(rem -> b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 1.0, 0.5), rem));
                    p.swingMainHand();
                    b.getWorld().playSound(b.getLocation(), Sound.ITEM_BRUSH_BRUSHING_SAND_COMPLETE, 0.9f, 1.2f);
                    p.sendActionBar(Component.text("刮取旱塬硝霜 · 得【助熔硝石】×1（本区本季余量 " + (15 - count) + "）"));
                } catch (SQLException ignored) { }
                return;
            }
        }

        if (b.getType() == Material.WATER_CAULDRON && main.getType() == Material.LEATHER && heldSpec == null
                && realm.climate != null && realm.climate.isSalt(off)) {
            e.setCancelled(true);
            boolean hasOakBark = zone == ProximityControl.Zone.WOODLAND;
            if (!hasOakBark) {
                for (var f : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
                    if (Tag.LOGS.isTagged(b.getRelative(f).getType())) { hasOakBark = true; break; }
                }
            }
            if (!hasOakBark) {
                p.sendActionBar(Component.text("鞣制【重鞣熟革】须在林莽猎场，或在水釜旁置原木提供单宁树皮"));
                return;
            }
            if (main.getAmount() < 2) {
                p.sendActionBar(Component.text("重鞣熟革需主手生皮革 ×2 + 副手官盐 ×1"));
                return;
            }
            if (b.getBlockData() instanceof Levelled lvl) {
                if (lvl.getLevel() <= 1) b.setType(Material.CAULDRON);
                else { lvl.setLevel(lvl.getLevel() - 1); b.setBlockData(lvl); }
            }
            p.getInventory().setItemInMainHand(main.getAmount() == 2 ? null : main.asQuantity(main.getAmount() - 2));
            p.getInventory().setItemInOffHand(off.getAmount() == 1 ? null : off.asQuantity(off.getAmount() - 1));
            ItemStack tanned = createSpecialty(SpecialtyGood.HEAVY_LEATHER, 2);
            p.getInventory().addItem(tanned).values().forEach(rem -> b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 1.1, 0.5), rem));
            b.getWorld().playSound(b.getLocation(), Sound.ITEM_BUCKET_FILL, 0.8f, 0.9f);
            p.sendActionBar(Component.text("橡皮盐浸重鞣 · 制得【重鞣熟革】×2"));
            return;
        }

        if ((b.getType() == Material.CAMPFIRE || b.getType() == Material.SOUL_CAMPFIRE)
                && b.getBlockData() instanceof Campfire cf && cf.isLit() && p.isSneaking()) {
            if (zone == ProximityControl.Zone.WOODLAND
                    && (main.getType() == Material.SPRUCE_LOG || main.getType() == Material.DARK_OAK_LOG)
                    && main.getAmount() >= 2) {
                e.setCancelled(true);
                p.getInventory().setItemInMainHand(main.getAmount() == 2 ? null : main.asQuantity(main.getAmount() - 2));
                ItemStack pitch = createSpecialty(SpecialtyGood.PINE_PITCH, 2);
                p.getInventory().addItem(pitch).values().forEach(rem -> b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 1.0, 0.5), rem));
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_FIRE_AMBIENT, 1.0f, 0.8f);
                p.sendActionBar(Component.text("林区松脂熬炼 · 得【松脂沥青】×2"));
                return;
            }
            if (zone == ProximityControl.Zone.COAST_MARSH
                    && (main.getType() == Material.GRAVEL || main.getType() == Material.CLAY_BALL || main.getType() == Material.FLINT)
                    && heldSpec == null && main.getAmount() >= 2) {
                e.setCancelled(true);
                p.getInventory().setItemInMainHand(main.getAmount() == 2 ? null : main.asQuantity(main.getAmount() - 2));
                ItemStack mortar = createSpecialty(SpecialtyGood.LIME_MORTAR, 3);
                p.getInventory().addItem(mortar).values().forEach(rem -> b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 1.0, 0.5), rem));
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_FURNACE_FIRE_CRACKLE, 1.0f, 1.1f);
                p.sendActionBar(Component.text("海贝煅烧出窑 · 得【海贝灰浆】×3"));
                return;
            }
        }

        if (b.getType() == Material.BLAST_FURNACE && zone == ProximityControl.Zone.HIGHLAND_MOUNTAIN
                && p.isSneaking() && main.getType() == Material.COAL && heldSpec == null && main.getAmount() >= 3) {
            e.setCancelled(true);
            p.getInventory().setItemInMainHand(main.getAmount() == 3 ? null : main.asQuantity(main.getAmount() - 3));
            ItemStack coke = createSpecialty(SpecialtyGood.COKING_COAL, 2);
            p.getInventory().addItem(coke).values().forEach(rem -> b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 1.0, 0.5), rem));
            b.getWorld().playSound(b.getLocation(), Sound.BLOCK_BLASTFURNACE_FIRE_CRACKLE, 1.0f, 0.9f);
            p.sendActionBar(Component.text("山地干馏炼焦 · 得【冶金焦煤】×2"));
            return;
        }

        if (b.getType() == Material.LOOM && zone == ProximityControl.Zone.RIVER_PLAINS
                && p.isSneaking() && main.getType() == Material.WHEAT && main.getAmount() >= 3) {
            e.setCancelled(true);
            p.getInventory().setItemInMainHand(main.getAmount() == 3 ? null : main.asQuantity(main.getAmount() - 3));
            ItemStack cord = createSpecialty(SpecialtyGood.FLAX_CORDAGE, 2);
            p.getInventory().addItem(cord).values().forEach(rem -> b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 1.0, 0.5), rem));
            b.getWorld().playSound(b.getLocation(), Sound.UI_LOOM_TAKE_RESULT, 1.0f, 1.1f);
            p.sendActionBar(Component.text("河谷机杼绩麻 · 得【亚麻弦索】×2"));
        }
    }

    /** Direct Military Entity Applications of Secondary Manufactured Goods (Broadcloth Gambeson, Monastic Salve, Warhorse Tack). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onApplyManufactureToEntity(PlayerInteractEntityEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getPlayer().getWorld() != realm.world) return;
        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        SpecialtyGood spec = identifySpecialty(held);
        if (spec == null) return;

        // 1. Apply Warhorse Tack to tamed Horse -> equips saddle/armor + grants swift courier speed & full heal!
        if (spec == SpecialtyGood.WARHORSE_TACK && e.getRightClicked() instanceof AbstractHorse horse && horse.isTamed()) {
            e.setCancelled(true);
            held.subtract();
            if (horse.getInventory().getSaddle() == null) {
                horse.getInventory().setSaddle(new ItemStack(Material.SADDLE));
            }
            var maxHp = horse.getAttribute(Attribute.MAX_HEALTH);
            if (maxHp != null) horse.setHealth(maxHp.getValue());
            horse.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 20 * 600, 0, false, false));
            horse.getWorld().playSound(horse.getLocation(), Sound.ENTITY_HORSE_ARMOR, 1.0f, 1.05f);
            p.sendActionBar(Component.text("战马披挂【披甲鞍辔】· 满血整备并获十分钟快马疾驰！", NamedTextColor.GOLD));
            return;
        }

        // 2. Apply Monastic Salve or Broadcloth Gambeson to Retinue Soldier!
        if (e.getRightClicked() instanceof Mannequin soldier) {
            NamespacedKey cmdKey = new NamespacedKey(realm.plugin, "retinue_commander");
            String cmd = soldier.getPersistentDataContainer().get(cmdKey, PersistentDataType.STRING);
            if (!p.getUniqueId().toString().equals(cmd)) return;

            if (spec == SpecialtyGood.MONASTIC_SALVE) {
                e.setCancelled(true);
                var maxAttr = soldier.getAttribute(Attribute.MAX_HEALTH);
                double max = maxAttr == null ? 30.0 : maxAttr.getValue();
                held.subtract();
                soldier.setHealth(Math.min(max, soldier.getHealth() + 22.0));
                soldier.removePotionEffect(PotionEffectType.SLOWNESS);
                soldier.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 120, 1));
                soldier.getWorld().playSound(soldier.getLocation(), Sound.ITEM_HONEY_BOTTLE_DRINK, 1.0f, 1.1f);
                p.sendActionBar(Component.text("【修院草药膏】战地敷创 · 士卒生命立即恢复至 " + Math.round(soldier.getHealth()) + "/" + Math.round(max) + "！", NamedTextColor.GREEN));
            } else if (spec == SpecialtyGood.BROADCLOTH_TEXTILE) {
                e.setCancelled(true);
                held.subtract();
                soldier.setAbsorptionAmount(Math.max(soldier.getAbsorptionAmount(), 6.0));
                soldier.getWorld().playSound(soldier.getLocation(), Sound.ITEM_ARMOR_EQUIP_LEATHER, 1.0f, 1.0f);
                p.sendActionBar(Component.text("士卒披挂【精纺呢绒絮甲内衬】· 获得 +6 钝击箭矢吸收护甲！", NamedTextColor.AQUA));
            }
        }
    }

    // ==================== COMMAND & DIALOG UI (/realm trade) ====================

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        String localTitle = s.owner(cx, cz);
        String defaultPolity = localTitle != null ? (s.politics.nation(localTitle) == null ? "crown" : s.politics.nation(localTitle))
                : s.value("SELECT id FROM title WHERE seal=? ORDER BY parent IS NOT NULL, id LIMIT 1", actor);
        if (defaultPolity == null) defaultPolity = "crown";

        if (a.length >= 2) {
            switch (a[1]) {
                case "proposeform" -> {
                    String pol = a.length >= 3 ? a[2] : defaultPolity;
                    DiplomacyDesk.form(p, "拟定跨邦大宗易货贸易契约",
                            "打通 12 类差异化二级制成品与原材料供应链（无系统商店，全服价格由玩家商站实盘浮动）。履约期间双方享 +6% 市场准入。",
                            "realm trade propose " + pol,
                            List.of(
                                    new DiplomacyDesk.Field("importer", "对方领邦代号", "", 24),
                                    new DiplomacyDesk.Field("exgood", "本邦供货品种（如 精锻钢锭 / 冶金焦煤 / 披甲鞍辔）", "精锻钢锭", 24),
                                    new DiplomacyDesk.Field("exlot", "每批供货件数 (1-64)", "8", 4),
                                    new DiplomacyDesk.Field("imgood", "对方回易品种（如 精纺呢绒 / 亚麻弦索 / 栋梁硬木）", "精纺呢绒", 24),
                                    new DiplomacyDesk.Field("imlot", "每批回易件数 (1-64)", "8", 4)));
                    return;
                }
                case "propose" -> {
                    RealmService.usage(a.length == 8, "trade propose 供货邦 受货邦 供货种 件数 回易种 件数");
                    int id = proposeTradeCharter(a[2], a[3], actor, a[4], Integer.parseInt(a[5]),
                            a[6], Integer.parseInt(a[7]), realm.manors.register.season());
                    p.sendMessage("已向【" + s.title(a[3]).name() + "】发去跨邦贸易契书 #" + id + "，待对方持印人副署生效。");
                    openTradeDialog(p, a[2]);
                    return;
                }
                case "ratify" -> {
                    RealmService.usage(a.length == 3, "trade ratify 契约号");
                    int id = Integer.parseInt(a[2]);
                    ratifyTradeCharter(id, actor);
                    p.sendMessage("跨邦大宗贸易契约 #" + id + " 已正式生效！双方商路市场准入度与军备原料维持共享已激活。");
                    openTradeDialog(p, defaultPolity);
                    return;
                }
                case "embargoform" -> {
                    String pol = a.length >= 3 ? a[2] : defaultPolity;
                    DiplomacyDesk.form(p, "颁布商业禁运令",
                            "禁止目标领邦在本邦全部商站购入任何二级制成品与军工原料。遭受禁运的一方将获得合法【商路破锁】宣战权！",
                            "realm trade embargo " + pol,
                            List.of(
                                    new DiplomacyDesk.Field("target", "制裁目标领邦代号", "", 24),
                                    new DiplomacyDesk.Field("reason", "禁运事由", "战略军工制成品封锁", 40)));
                    return;
                }
                case "embargo" -> {
                    RealmService.usage(a.length >= 4, "trade embargo 本邦 目标邦 事由");
                    String reason = String.join(" ", Arrays.copyOfRange(a, 4, a.length));
                    declareEmbargo(a[2], a[3], actor, reason, realm.manors.register.season());
                    Bukkit.broadcast(Component.text("◆ 商业禁运：" + s.title(a[2]).name() + " 宣布对 "
                            + s.title(a[3]).name() + " 实施贸易封锁！（受封锁方取得「商路破锁」开战权）", NamedTextColor.GOLD));
                    openTradeDialog(p, a[2]);
                    return;
                }
                case "unembargo" -> {
                    RealmService.usage(a.length == 4, "trade unembargo 本邦 目标邦");
                    require(actor.equals(s.title(a[2]).seal()), "须由本邦持印人解除禁运");
                    liftEmbargo(a[2], a[3]);
                    p.sendMessage("已解除对 " + s.title(a[3]).name() + " 的商业禁运。");
                    openTradeDialog(p, a[2]);
                    return;
                }
                case "catalog" -> {
                    openManufactureCatalog(p);
                    return;
                }
                default -> defaultPolity = a[1];
            }
        }
        openTradeDialog(p, defaultPolity);
    }

    private void openManufactureCatalog(Player p) throws SQLException {
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        boolean empSeated = isPlayerEmperorSeated();
        body.add(text("定价机制：" + (empSeated
                ? "【皇位已归玩家 · 皇廷暂参价已永久废除】全服零系统定价，完全依玩家商站实盘成交与挂单浮动！"
                : "【无帝摄政开荒期】无玩家商站挂牌的货种暂列开荒参考价；一旦有商站挂牌即转为实盘浮动，且首任玩家登基为帝后系统参考价永久清空！")));
        for (SpecialtyGood g : SpecialtyGood.values()) {
            MarketQuote mq = discoverMarketQuote(g.label);
            body.add(text("【" + g.label + "】 " + mq.summaryLine() + "\n  配方：" + g.recipeNote
                    + "\n  " + g.devNote + "　｜　" + g.milNote));
        }
        buttons.add(command("柔性多方块专精工坊", "realm workshop"));
        buttons.add(command("全服商站实盘行情", "realm prices"));
        buttons.add(command("返回跨邦贸易页", "realm trade"));
        show(p, "12 类差异化二级制成品与实盘行情", body, List.of(), buttons, 2);
    }

    public void openTradeDialog(Player p, String polityId) throws SQLException {
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        var zone = ProximityControl.Zone.at(realm.world, p.getLocation().getBlockX(), p.getLocation().getBlockY(), p.getLocation().getBlockZ());
        boolean empSeated = isPlayerEmperorSeated();
        body.add(text("所在风土：" + zone.label + "（" + zone.specialty + "）　｜　市场体制："
                + (empSeated ? "纯玩家商站浮动定价（零系统价）" : "开服摄政过渡期（玩家登基为帝即永久删除初始参考价）")));
        body.add(text("全链条耦合：12 类二级制成品（冶金焦煤、助熔硝石、精锻钢锭、亚麻弦索、精纺呢绒、栋梁硬木、重鞣熟革、披甲鞍辔、铁箍辎重车架、松脂沥青、海贝灰浆、修院草药膏）均需跨产区原料在柔性多方块工坊制造，且同时决定领地生产力升级与差异化兵种维持力！"));

        if (s.value("SELECT id FROM title WHERE id=?", polityId) != null) {
            var pol = s.title(polityId);
            int bonus = tradeCharterMarketBonus(polityId);
            body.add(text("领邦贸易邦交 · " + pol.name() + "　｜　长单/禁运准入修正 " + (bonus >= 0 ? "+" : "") + bonus + "%"));
            for (var c : chartersForPolity(polityId)) {
                body.add(text("契约 #" + c.id() + " [" + c.status() + "] " + s.safeTitleName(c.exporterPolity(), c.exporterPolity())
                        + " 供 " + c.exportGood() + "×" + c.exportLot() + " ⇄ "
                        + s.safeTitleName(c.importerPolity(), c.importerPolity()) + " 易 " + c.importGood() + "×" + c.importLot()));
                if (c.status().equals("待签署") && p.getUniqueId().toString().equals(s.title(c.importerPolity()).seal())) {
                    buttons.add(command("副署生效 #" + c.id(), "realm trade ratify " + c.id()));
                }
            }
            try (var q = s.sql("SELECT target_polity,reason FROM trade_embargo WHERE issuer_polity=?", polityId);
                 var r = q.executeQuery()) {
                while (r.next()) {
                    String tgt = r.getString(1);
                    body.add(text("生效禁运：本邦封锁 → " + s.safeTitleName(tgt, tgt) + "（" + r.getString(2) + "）"));
                    if (p.getUniqueId().toString().equals(pol.seal())) {
                        buttons.add(command("解除禁运 · " + s.safeTitleName(tgt, tgt), "realm trade unembargo " + polityId + " " + tgt));
                    }
                }
            }
            if (p.getUniqueId().toString().equals(pol.seal())) {
                buttons.add(command("拟定跨邦贸易长单", "realm trade proposeform " + polityId));
                buttons.add(command("颁布商业禁运令", "realm trade embargoform " + polityId));
            }
        }
        buttons.add(command("12类二级制成品图鉴与用途", "realm trade catalog"));
        buttons.add(command("柔性多方块工坊营造", "realm workshop"));
        buttons.add(command("全服商站实盘行情", "realm prices"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "差异化制成品、浮动市场与跨邦贸易", body, List.of(), buttons, 2);
    }
}
