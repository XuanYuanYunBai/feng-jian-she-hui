package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.ItemStack;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Medieval Manorial Banalité (庄园公用工坊特权):
 * - Chartered Manor Watermills & Smithies operate at 100% master efficiency and collect lordly banalité tolls (0-25%).
 * - Unchartered wild hand-milling costs 2x grain; wild furnaces burn 2x fuel and suffer 30% slag loss;
 * - Free Peasant Communes (PEASANT_COMMUNE) enjoy communal Allmende exemption from Banalité workshop extortion,
 *   and Court Seneschals (Truchsess) may administer Banalité policy on the ruler's behalf.
 */
public final class ManorialBanalite implements Listener {
    public record Policy(String manor, int tollPercent, boolean openToPublic) {}

    private final RealmStore s;
    private final RealmService realm;
    private final int maxTollPercent;

    public ManorialBanalite(RealmStore store, RealmService realm, int maxTollPercent) throws SQLException {
        this.s = store;
        this.realm = realm;
        this.maxTollPercent = Math.clamp(maxTollPercent, 0, 25);
        s.update("""
            CREATE TABLE IF NOT EXISTS manor_banalite(
              manor TEXT PRIMARY KEY REFERENCES manor(id),
              toll_percent INTEGER NOT NULL DEFAULT 10,
              public_open INTEGER NOT NULL DEFAULT 1,
              collected_units INTEGER NOT NULL DEFAULT 0)""");
        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    public Policy policy(String manorId) throws SQLException {
        try (var q = s.sql("SELECT toll_percent,public_open FROM manor_banalite WHERE manor=?", manorId);
             var r = q.executeQuery()) {
            if (!r.next()) return new Policy(manorId, 10, true);
            return new Policy(manorId, r.getInt(1), r.getBoolean(2));
        }
    }

    private boolean canAdministerBanalite(SettlementRegister.Manor m, String actor) throws SQLException {
        if (new SettlementRegister(s).manages(m, actor)) return true;
        String ownerTitle = s.owner(m.x() >> 4, m.z() >> 4);
        if (ownerTitle != null && realm != null && realm.bureaucracy != null) {
            String polity = s.politics.nation(ownerTitle) == null ? "crown" : s.politics.nation(ownerTitle);
            return realm.bureaucracy.holdsRole(polity, ImperialBureaucracy.CourtRole.SENESCHAL, actor);
        }
        return false;
    }

    private boolean isInFreePeasantCommune(int x, int z) throws SQLException {
        String owner = s.owner(x >> 4, z >> 4);
        if (owner == null) return false;
        ImperialEcologies eco = realm != null && realm.ecologies != null ? realm.ecologies : new ImperialEcologies(s, realm);
        return eco.exemptFromBanaliteLoss(owner);
    }

    public void setPolicy(String manorId, String actor, int tollPercent, boolean openToPublic) throws SQLException {
        require(tollPercent >= 0 && tollPercent <= maxTollPercent, "工坊什一规费须在 0%–" + maxTollPercent + "% 之间");
        var m = new SettlementRegister(s).manor(manorId);
        require(canAdministerBanalite(m, actor), "须由庄主、公产持印人或宫相（Truchsess）核定工坊规费");
        int prev = s.number("SELECT collected_units FROM manor_banalite WHERE manor=?", manorId);
        s.update("INSERT OR REPLACE INTO manor_banalite VALUES(?,?,?,?)", manorId, tollPercent, openToPublic ? 1 : 0, prev);
    }

    public String enclosingManorWithMill(int x, int z) throws SQLException {
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='mill'") == null) return null;
        return s.value("""
            SELECT m.id FROM manor m JOIN mill w ON w.manor=m.id
            WHERE m.west<=? AND m.east>=? AND m.north<=? AND m.south>=? LIMIT 1""", x, x, z, z);
    }

    public String enclosingManorWithSmithy(int x, int z) throws SQLException {
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='smithy'") == null) return null;
        return s.value("""
            SELECT m.id FROM manor m JOIN smithy f ON f.manor=m.id
            WHERE m.west<=? AND m.east>=? AND m.north<=? AND m.south>=? LIMIT 1""", x, x, z, z);
    }

    public int handMillWheatCost(Player p, Block wheel) {
        try {
            if (isInFreePeasantCommune(wheel.getX(), wheel.getZ())) return 1; // Free Peasant Commune Allmende right!
            String manor = enclosingManorWithMill(wheel.getX(), wheel.getZ());
            if (manor == null) return 2;
            var m = realm.manors.register.manor(manor);
            if (realm.manors.register.manages(m, p.getUniqueId().toString())) return 1;
            Policy pol = policy(manor);
            return pol.openToPublic() ? 1 : 2;
        } catch (SQLException ex) {
            return 2;
        }
    }

    public void onHandMillUsed(Player p, Block wheel, int costPaid) {
        if (costPaid > 1) return;
        try {
            if (isInFreePeasantCommune(wheel.getX(), wheel.getZ())) return;
            String manor = enclosingManorWithMill(wheel.getX(), wheel.getZ());
            if (manor == null) return;
            var m = realm.manors.register.manor(manor);
            if (realm.manors.register.manages(m, p.getUniqueId().toString())) return;
            Policy pol = policy(manor);
            if (pol.tollPercent() <= 0) return;
            int cycle = Math.max(4, Math.ceilDiv(100, pol.tollPercent()));
            int count = s.number("SELECT collected_units FROM manor_banalite WHERE manor=?", manor) + 1;
            s.update("INSERT OR REPLACE INTO manor_banalite VALUES(?,?,?,?)", manor, pol.tollPercent(), pol.openToPublic() ? 1 : 0, count);
            if (count % cycle == 0 && p.getInventory().containsAtLeast(new ItemStack(Material.WHEAT), 1)) {
                p.getInventory().removeItem(new ItemStack(Material.WHEAT, 1));
                var pantry = realm.manors.foodBarrel(m);
                if (pantry != null) pantry.getInventory().addItem(new ItemStack(Material.WHEAT, 1));
                p.sendActionBar(Component.text("借用 " + m.name() + " 磨坊，依例缴纳磨坊规费 1 份小麦"));
            }
        } catch (SQLException ignored) { }
    }

    private static boolean isMetallicSmelt(Material source) {
        return switch (source) {
            case RAW_IRON, IRON_ORE, DEEPSLATE_IRON_ORE,
                 RAW_COPPER, COPPER_ORE, DEEPSLATE_COPPER_ORE,
                 RAW_GOLD, GOLD_ORE, DEEPSLATE_GOLD_ORE,
                 ANCIENT_DEBRIS -> true;
            default -> false;
        };
    }

    public static boolean wildSmeltSlagLoss(int x, int y, int z, long sequence) {
        long h = (x * 73428767L) ^ (y * 912931L) ^ (z * 42317861L) ^ (sequence * 2654435761L);
        return Math.floorMod(h, 10) < 3;
    }

    private long smeltCounter = 0;

    @EventHandler(ignoreCancelled = true)
    public void onFurnaceBurn(FurnaceBurnEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world) return;
        try {
            if (!isInFreePeasantCommune(e.getBlock().getX(), e.getBlock().getZ())
                    && enclosingManorWithSmithy(e.getBlock().getX(), e.getBlock().getZ()) == null) {
                e.setBurnTime(Math.max(20, e.getBurnTime() / 2));
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(ignoreCancelled = true)
    public void onFurnaceSmelt(FurnaceSmeltEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world) return;
        if (!isMetallicSmelt(e.getSource().getType())) return;
        Block b = e.getBlock();
        try {
            if (isInFreePeasantCommune(b.getX(), b.getZ())) return;
            String manor = enclosingManorWithSmithy(b.getX(), b.getZ());
            if (manor == null) {
                if (wildSmeltSlagLoss(b.getX(), b.getY(), b.getZ(), ++smeltCounter)) {
                    ItemStack slag = new ItemStack(Material.FLINT, 1);
                    slag.editMeta(m -> m.displayName(Component.text("粗炼炉渣（野炉损耗）")));
                    e.setResult(slag);
                    b.getWorld().spawnParticle(Particle.LARGE_SMOKE, b.getLocation().add(0.5, 1.0, 0.5), 6, 0.15, 0.15, 0.15, 0.01);
                }
            }
        } catch (SQLException ignored) { }
    }

    private static boolean isHighTierGear(ItemStack item) {
        if (item == null || item.isEmpty()) return false;
        String n = item.getType().name();
        return n.startsWith("DIAMOND_") || n.startsWith("NETHERITE_");
    }

    @EventHandler(ignoreCancelled = true)
    public void onPrepareAnvil(PrepareAnvilEvent e) {
        if (realm == null || e.getViewers().isEmpty()) return;
        var viewer = e.getViewers().getFirst();
        if (viewer.getWorld() != realm.world) return;
        if (!isHighTierGear(e.getInventory().getFirstItem()) && !isHighTierGear(e.getResult())) return;
        Location loc = e.getInventory().getLocation();
        if (loc == null) return;
        try {
            String manor = enclosingManorWithSmithy(loc.getBlockX(), loc.getBlockZ());
            if (manor == null) {
                e.setResult(null);
                if (viewer instanceof Player p) {
                    p.sendActionBar(Component.text("重甲利刃（钻石/下界合金）须借用庄园登记铁匠铺的重砧锻修"));
                }
            } else if (viewer instanceof Player p) {
                var m = realm.manors.register.manor(manor);
                if (!realm.manors.register.manages(m, p.getUniqueId().toString()) && !policy(manor).openToPublic()) {
                    e.setResult(null);
                    p.sendActionBar(Component.text(m.name() + " 铁匠铺当前未向庄外开放公用特许"));
                }
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPrepareSmithing(PrepareSmithingEvent e) {
        if (realm == null || e.getViewers().isEmpty()) return;
        var viewer = e.getViewers().getFirst();
        if (viewer.getWorld() != realm.world || !isHighTierGear(e.getResult())) return;
        Location loc = e.getInventory().getLocation();
        if (loc == null) return;
        try {
            if (enclosingManorWithSmithy(loc.getBlockX(), loc.getBlockZ()) == null) {
                e.setResult(null);
                if (viewer instanceof Player p) {
                    p.sendActionBar(Component.text("下界合金锻造须在已登记铁匠铺的庄园工坊内进行"));
                }
            }
        } catch (SQLException ignored) { }
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        RealmService.usage(a.length >= 2 && a.length <= 4, "banalite 庄园代号 [规费0-25] [开放|自用]");
        String manorId = a[1];
        String actor = p.getUniqueId().toString();
        if (a.length >= 3) {
            int rate = Integer.parseInt(a[2]);
            boolean open = a.length < 4 || !a[3].equals("自用");
            setPolicy(manorId, actor, rate, open);
        }
        var m = realm.manors.register.manor(manorId);
        Policy pol = policy(manorId);
        int units = s.number("SELECT collected_units FROM manor_banalite WHERE manor=?", manorId);
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text(m.name() + " · 庄园公用设施特权（Banalité）"));
        body.add(text("当前状态　" + (pol.openToPublic() ? "对庄外行旅开放" : "仅限本庄自用")
                + "　｜　什一规费　" + pol.tollPercent() + "%　｜　累计外客作业 " + units + " 次"));
        body.add(text("野外手磨耗麦翻倍（2:1），野炉冶炼燃耗加倍且有 30% 炉渣损耗（林区自由农公社境内享公社工坊豁免），高阶兵甲锻修须借用庄园铁匠铺。"));
        if (canAdministerBanalite(m, actor)) {
            buttons.add(command("免收规费 (0% 开放)", "realm banalite " + manorId + " 0 开放"));
            buttons.add(command("轻征什一 (10% 开放)", "realm banalite " + manorId + " 10 开放"));
            buttons.add(command("重征规费 (20% 开放)", "realm banalite " + manorId + " 20 开放"));
            buttons.add(command(pol.openToPublic() ? "改为本庄专用" : "向庄外开放工坊",
                    "realm banalite " + manorId + " " + pol.tollPercent() + (pol.openToPublic() ? " 自用" : " 开放")));
        }
        buttons.add(command("铁匠铺与热锻兵械", "realm smith " + manorId));
        buttons.add(command("庄园档案", "realm manor " + manorId));
        show(p, "工坊特权 · " + m.name(), body, List.of(), buttons, 2);
    }
}
