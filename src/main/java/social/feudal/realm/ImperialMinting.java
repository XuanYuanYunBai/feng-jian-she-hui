package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PiglinBarterEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Physical Medieval Minting Houses (诸侯铸币局 Münzstätte), Seigniorage (铸币税),
 * Kipper- und Wipperzeit Coin Debasement & Inflation (足色良币 vs 掺铜劣币通胀 0-60%),
 * and Nether/Piglin Infinite Gold-Farm Lockdown.
 */
public final class ImperialMinting implements Listener {
    public static final int FULL_WEIGHT_SILVER_YIELD = 12;
    public static final int DEBASED_SILVER_YIELD = 18;
    public static final int SEIGNIORAGE_FULL = 2;
    public static final int SEIGNIORAGE_DEBASED = 3;
    public static final int MAX_INFLATION_PCT = 60;

    public record MintAudit(boolean valid, int blastFurnaces, int anvils, int smithingTables,
                            int ironBars, int masonry, boolean hasBarrel, String diagnostic) {}

    public record MintOutcome(int totalMintedSilver, int minterReceived, int treasurySeigniorage,
                              int newInflationPct, boolean debased) {}

    private final RealmStore s;
    private final RealmService realm;

    public ImperialMinting(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        initTables();
        if (realm != null && realm.plugin != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    private void initTables() throws SQLException {
        s.update("""
            CREATE TABLE IF NOT EXISTS mint_house(
              id INTEGER PRIMARY KEY,
              polity TEXT NOT NULL,
              owner TEXT NOT NULL,
              x INTEGER NOT NULL,
              y INTEGER NOT NULL,
              z INTEGER NOT NULL,
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              UNIQUE(x, y, z))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS polity_monetary(
              polity TEXT PRIMARY KEY,
              inflation_pct INTEGER NOT NULL DEFAULT 0,
              seigniorage_reserve INTEGER NOT NULL DEFAULT 0,
              total_full_batches INTEGER NOT NULL DEFAULT 0,
              total_debased_batches INTEGER NOT NULL DEFAULT 0)""");
    }

    /** Blocks Nether Zombified Piglin / Piglin gold farms from injecting infinite gold into the economy. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPiglinGoldFarmDrop(EntityDeathEvent e) {
        EntityType type = e.getEntityType();
        if (type == EntityType.ZOMBIFIED_PIGLIN || type == EntityType.PIGLIN || type == EntityType.PIGLIN_BRUTE
                || type == EntityType.DROWNED) {
            e.getDrops().removeIf(st -> st != null && (
                    st.getType() == Material.GOLD_NUGGET
                    || st.getType() == Material.GOLD_INGOT
                    || st.getType() == Material.GOLDEN_SWORD
                    || st.getType() == Material.GOLDEN_AXE
                    || st.getType() == Material.COPPER_INGOT));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPiglinBarterExploit(PiglinBarterEvent e) {
        e.getOutcome().removeIf(st -> st != null && (st.getType() == Material.IRON_NUGGET || st.getType() == Material.ENDER_PEARL));
    }

    public static MintAudit auditMintEnvelope(Block barrelAnchor) {
        if (barrelAnchor == null || barrelAnchor.getType() != Material.BARREL) {
            return new MintAudit(false, 0, 0, 0, 0, 0, false, "请瞄准铸币局核心【银库木桶】登记");
        }
        int blast = 0, anvil = 0, smith = 0, bars = 0, masonry = 0;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -1; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    Material m = barrelAnchor.getRelative(dx, dy, dz).getType();
                    if (m == Material.AIR || m == Material.CAVE_AIR || m == Material.VOID_AIR) continue;
                    if (m == Material.BLAST_FURNACE) blast++;
                    else if (m == Material.ANVIL || m == Material.CHIPPED_ANVIL || m == Material.DAMAGED_ANVIL) anvil++;
                    else if (m == Material.SMITHING_TABLE) smith++;
                    else if (m == Material.IRON_BARS) bars++;
                    String n = m.name();
                    if (n.contains("STONE_BRICK") || n.contains("DEEPSLATE_BRICK") || m == Material.BRICKS) masonry++;
                }
            }
        }
        boolean ok = blast >= 1 && anvil >= 1 && smith >= 1 && bars >= 4 && masonry >= 12;
        String msg = ok ? "铸币局查验合格（熔金高炉/印花铁砧/检重锻台/金库铁栅齐全）"
                : String.format("铸币局结构不足（须7×5×7内含高炉≥1[%d]、铁砧≥1[%d]、锻造台≥1[%d]、铁栅栏≥4[%d]、砖石墙≥12[%d]）",
                blast, anvil, smith, bars, masonry);
        return new MintAudit(ok, blast, anvil, smith, bars, masonry, true, msg);
    }

    public boolean hasCoinageRegalia(String titleOrPolity) throws SQLException {
        if (titleOrPolity == null) return false;
        if ("crown".equals(titleOrPolity)) return true;
        // Golden Bull Prince-Electors always enjoy Münzrecht (Right of Coinage)
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='elector_seat'") != null
                && s.number("SELECT count(*) FROM elector_seat WHERE polity=?", titleOrPolity) > 0) {
            return true;
        }
        // Free Imperial Cities enjoy municipal minting charters
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='polity_ecology'") != null
                && "FREE_IMPERIAL_CITY".equals(s.value("SELECT ecology FROM polity_ecology WHERE polity=?", titleOrPolity))) {
            return true;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feudal_contract'") != null) {
            int mask = s.number("SELECT rights FROM feudal_contract WHERE fief=?", titleOrPolity);
            if ((mask & FeudalContracts.Right.COINAGE.mask) != 0) return true;
        }
        return false;
    }

    public int registerMintHouse(String actor, String polity, int x, int y, int z) throws SQLException {
        require(hasCoinageRegalia(polity), "本领尚未获授【铸币特权 (Münzrecht)】（仅皇室、七大选帝侯、帝国自由市或获赐铸币封契诸侯可设铸币局）");
        s.update("INSERT OR REPLACE INTO mint_house(polity,owner,x,y,z,cx,cz) VALUES(?,?,?,?,?,?,?)",
                polity, actor, x, y, z, x >> 4, z >> 4);
        s.update("INSERT OR IGNORE INTO polity_monetary(polity) VALUES(?)", polity);
        return s.number("SELECT id FROM mint_house WHERE x=? AND y=? AND z=?", x, y, z);
    }

    public int inflationPercent(String polity) throws SQLException {
        if (polity == null) return 0;
        return s.number("SELECT inflation_pct FROM polity_monetary WHERE polity=?", polity);
    }

    public int seigniorageReserve(String polity) throws SQLException {
        if (polity == null) return 0;
        return s.number("SELECT seigniorage_reserve FROM polity_monetary WHERE polity=?", polity);
    }

    public int effectiveCostWithInflation(String polity, int baseSilver) throws SQLException {
        int inf = inflationPercent(polity);
        return Math.max(1, (int) Math.ceil(baseSilver * (100 + inf) / 100.0));
    }

    /**
     * Executes an authoritative sovereign minting batch:
     * - Full-Weight (debased=false): 1 Gold Bullion -> 12 Silver (10 to minter, 2 Seigniorage), heals -2% inflation.
     * - Debased Kipperzeit (debased=true): 1 Gold + 2 Copper -> 18 Silver (15 to minter, 3 Seigniorage), adds +8% inflation!
     */
    public MintOutcome executeMintBatch(String polity, String actor, int batches, boolean debased) throws SQLException {
        require(batches >= 1 && batches <= 32, "单炉铸币批数须在 1–32 之间");
        require(hasCoinageRegalia(polity), "本领无合法【铸币特权】，私铸伪币属帝国重罪");
        s.update("INSERT OR IGNORE INTO polity_monetary(polity) VALUES(?)", polity);

        int curInf = inflationPercent(polity);
        int yieldPerBatch = debased ? DEBASED_SILVER_YIELD : FULL_WEIGHT_SILVER_YIELD;
        int taxPerBatch = debased ? SEIGNIORAGE_DEBASED : SEIGNIORAGE_FULL;

        int totalSilver = batches * yieldPerBatch;
        int tax = batches * taxPerBatch;
        int netToMinter = totalSilver - tax;

        int nextInf = debased
                ? Math.min(MAX_INFLATION_PCT, curInf + 8 * batches)
                : Math.max(0, curInf - 2 * batches);

        s.update("""
            UPDATE polity_monetary
            SET inflation_pct=?,
                seigniorage_reserve = seigniorage_reserve + ?,
                total_full_batches = total_full_batches + ?,
                total_debased_batches = total_debased_batches + ?
            WHERE polity=?""",
                nextInf, tax, debased ? 0 : batches, debased ? batches : 0, polity);

        if (debased && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feudal_contract'") != null) {
            s.update("UPDATE feudal_contract SET grievance = min(100, grievance + ?) WHERE fief IN (SELECT id FROM title WHERE parent=?)",
                    4 * batches, polity);
        }
        return new MintOutcome(totalSilver, netToMinter, tax, nextInf, debased);
    }

    public void mintFromPhysicalBarrel(Player p, Block barrelBlock, boolean debased) throws SQLException {
        String actor = p.getUniqueId().toString();
        int cx = barrelBlock.getX() >> 4, cz = barrelBlock.getZ() >> 4;
        String ownerTitle = s.owner(cx, cz);
        require(ownerTitle != null, "铸币局须建在已确立主权的领地内");
        String polity = s.politics.nation(ownerTitle) == null ? ownerTitle : s.politics.nation(ownerTitle);

        MintAudit audit = auditMintEnvelope(barrelBlock);
        require(audit.valid(), audit.diagnostic());
        if (s.number("SELECT count(*) FROM mint_house WHERE x=? AND y=? AND z=?",
                barrelBlock.getX(), barrelBlock.getY(), barrelBlock.getZ()) == 0) {
            registerMintHouse(actor, polity, barrelBlock.getX(), barrelBlock.getY(), barrelBlock.getZ());
        }

        if (!(barrelBlock.getState() instanceof Barrel barrel)) throw new IllegalArgumentException("核心容器须为木桶");
        Inventory inv = barrel.getInventory();
        boolean hasGold = inv.contains(Material.RAW_GOLD, 1) || inv.contains(Material.GOLD_INGOT, 1);
        require(hasGold, "银库桶内须放入至少 1 份开采所得【粗金或金锭】母材");
        boolean hasCoke = false;
        int plainCoal = 0;
        for (ItemStack st : inv.getContents()) {
            if (st == null) continue;
            if (realm != null && realm.resources != null
                    && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.COKING_COAL)) {
                hasCoke = true;
            } else if (st.getType() == Material.COAL || st.getType() == Material.CHARCOAL) {
                plainCoal += st.getAmount();
            }
        }
        require(hasCoke || plainCoal >= 3, "熔金压币须耗用【冶金焦煤 ×1】或普通煤/木炭 ×3");
        if (debased) {
            require(inv.contains(Material.COPPER_INGOT, 2), "掺铜减重铸币每炉须额外掺入【铜锭 ×2】");
        }

        // Consume inputs atomically
        if (inv.contains(Material.RAW_GOLD, 1)) inv.removeItem(new ItemStack(Material.RAW_GOLD, 1));
        else inv.removeItem(new ItemStack(Material.GOLD_INGOT, 1));

        if (hasCoke && realm != null && realm.resources != null) {
            inv.removeItem(realm.resources.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.COKING_COAL, 1));
        } else {
            int rem = 3;
            for (int i = 0; i < inv.getSize() && rem > 0; i++) {
                ItemStack st = inv.getItem(i);
                if (st != null && (st.getType() == Material.COAL || st.getType() == Material.CHARCOAL)) {
                    int take = Math.min(rem, st.getAmount());
                    st.setAmount(st.getAmount() - take);
                    rem -= take;
                }
            }
        }
        if (debased) inv.removeItem(new ItemStack(Material.COPPER_INGOT, 2));

        MintOutcome out = executeMintBatch(polity, actor, 1, debased);
        inv.addItem(TollCoin.SILVER.stack(out.minterReceived()));
        p.getWorld().playSound(barrelBlock.getLocation(), Sound.BLOCK_ANVIL_USE, 1.0f, 1.25f);
        p.sendMessage(Component.text("◆ 诸侯铸币局出炉：压铸" + (debased ? "【掺铜减重银币】" : "【足色帝国良币】")
                + "共 " + out.totalMintedSilver() + " 枚（入桶 " + out.minterReceived() + " 枚，铸币税入公库 "
                + out.treasurySeigniorage() + " 枚｜当前辖境通胀率 " + out.newInflationPct() + "%）！",
                debased ? NamedTextColor.RED : NamedTextColor.GOLD));
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        if (a.length >= 2 && (a[1].equalsIgnoreCase("full") || a[1].equalsIgnoreCase("debase"))) {
            Block target = p.getTargetBlockExact(5);
            require(target != null, "请对准 5 格内的铸币局核心木桶");
            mintFromPhysicalBarrel(p, target, a[1].equalsIgnoreCase("debase"));
            return;
        }
        if (a.length >= 2 && a[1].equalsIgnoreCase("claimtax")) {
            int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
            String owner = s.owner(cx, cz);
            require(owner != null, "请站在本邦领地内提领铸币税银");
            String polity = s.politics.nation(owner) == null ? owner : s.politics.nation(owner);
            require(p.getUniqueId().toString().equals(s.title(polity).seal()), "仅本邦持印君主可从公库提领累计铸币税");
            int reserve = seigniorageReserve(polity);
            require(reserve > 0, "当前铸币公库尚无待提领税银");
            s.update("UPDATE polity_monetary SET seigniorage_reserve=0 WHERE polity=?", polity);
            p.getInventory().addItem(TollCoin.SILVER.stack(reserve));
            p.sendMessage(Component.text("◆ 已从铸币局公库提领累计铸币税银 " + reserve + " 枚！", NamedTextColor.GOLD));
            return;
        }
        openMintDialog(p);
    }

    public void openMintDialog(Player p) throws SQLException {
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        String owner = s.owner(cx, cz);
        String polity = owner == null ? "crown" : (s.politics.nation(owner) == null ? owner : s.politics.nation(owner));
        boolean allowed = hasCoinageRegalia(polity);
        int inf = inflationPercent(polity);
        int tax = seigniorageReserve(polity);

        var body = new ArrayList<DialogBody>();
        body.add(text("所在领邦：" + s.title(polity).name() + "　｜　铸币高权 (Münzrecht)：" + (allowed ? "已获特许" : "未获特许（禁私铸）")));
        body.add(text("当前劣币通胀率：" + inf + "%（开发与军饷银耗 ×" + String.format(Locale.ROOT, "%.2f", 1.0 + inf / 100.0)
                + "）　｜　待提领铸币税公库：" + tax + " 银"));
        body.add(text("• 防刷金铁律：下界猪灵/僵尸猪灵掉落金器已彻底截断，原版金粒不可再凭空直兑银币。\n"
                + "• 7×5×7 铸币局结构：高炉≥1 + 铁砧≥1 + 锻造台≥1 + 铁栅栏金库≥4 + 砖石墙≥12 + 核心银库木桶。\n"
                + "• 足色良币：粗金/金锭×1 + 焦煤×1 → 12 银币（含 2 银铸币税，平抑通胀 -2%）。\n"
                + "• 掺铜劣币 (Kipperzeit)：粗金×1 + 铜锭×2 + 焦煤×1 → 18 银币应急军费（通胀 +8% 并增封臣怨情）。"));

        var buttons = new ArrayList<ActionButton>();
        buttons.add(command("对准木桶压铸【足色良币】", "realm mint full"));
        buttons.add(command("对准木桶压铸【掺铜劣币】", "realm mint debase"));
        if (tax > 0) buttons.add(command("提领铸币公库税银 (" + tax + ")", "realm mint claimtax"));
        buttons.add(command("商会银庄与承兑汇票", "realm economy"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "诸侯铸币局、铸币税与货币成色", body, List.of(), buttons, 2);
    }
}
