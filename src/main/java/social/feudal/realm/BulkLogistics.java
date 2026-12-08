package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.Container;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.persistence.PersistentDataType;
import social.feudal.transport.HaulNetwork.Point;
import social.feudal.transport.RoadSurface;
import social.feudal.transport.TransportCrew.Team;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Physical Bulk Cargo & Road Security (行旅险度与货线治安):
 * - Blocks bulk commodities & sealed consignments from Ender Chests and Shulker Boxes.
 * - Blocks Elytra gliding and Ender Pearl teleportation under heavy cargo load (> 32 units) or sealed crates.
 * - Computes chunk & route Travel Danger (0-100%) from road paving, EU5 Control, Court Marshal (-25%),
 *   Imperial Knight Armed Escort Charters (Geleit -50%), patrols and road breaks;
 * - Credits Free Imperial City Staple Right (强制转运过境商税 Stapelrecht) when freight convoys pass through Free Cities.
 */
public final class BulkLogistics implements Listener {
    private static final Set<Material> BULK_COMMODITIES = Set.of(
            Material.HAY_BLOCK, Material.IRON_BLOCK, Material.RAW_IRON_BLOCK,
            Material.COPPER_BLOCK, Material.RAW_COPPER_BLOCK, Material.GOLD_BLOCK, Material.RAW_GOLD_BLOCK,
            Material.COAL_BLOCK, Material.DIAMOND_BLOCK, Material.NETHERITE_BLOCK, Material.DRIED_KELP_BLOCK,
            Material.BONE_BLOCK, Material.BARREL
    );

    private static final Set<Material> TRADE_STAPLES = Set.of(
            Material.WHEAT, Material.BREAD, Material.IRON_INGOT, Material.COPPER_INGOT,
            Material.GOLD_INGOT, Material.RAW_IRON, Material.RAW_COPPER, Material.RAW_GOLD,
            Material.WHITE_WOOL
    );

    private final RealmStore s;
    private final RealmService realm;
    private final NamespacedKey haltedKey;

    public BulkLogistics(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        this.haltedKey = realm == null ? new NamespacedKey("feudalsurvey", "convoy_halted") : new NamespacedKey(realm.plugin, "convoy_halted");
        s.update("""
            CREATE TABLE IF NOT EXISTS road_patrol(
              polity TEXT NOT NULL REFERENCES title(id),
              cx INTEGER NOT NULL, cz INTEGER NOT NULL,
              until_season INTEGER NOT NULL,
              PRIMARY KEY(cx, cz))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS road_incident(
              trip_id TEXT PRIMARY KEY,
              route TEXT NOT NULL,
              x INTEGER NOT NULL, z INTEGER NOT NULL,
              reason TEXT NOT NULL,
              cleared INTEGER NOT NULL DEFAULT 0)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS staple_customs_receipt(
              trip_id TEXT NOT NULL,
              city_polity TEXT NOT NULL,
              PRIMARY KEY(trip_id, city_polity))""");
        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    /** True if an item stack represents a sealed consignment or bulk commodity barred from Ender Chests & Shulker Boxes. */
    public static boolean isBulkRestricted(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Material type = stack.getType();
        if (Tag.SHULKER_BOXES.isTagged(type) || BULK_COMMODITIES.contains(type) || Tag.LOGS.isTagged(type)) return true;
        if (TRADE_STAPLES.contains(type) && stack.getAmount() >= 16) return true;
        if (stack.hasItemMeta()) {
            var meta = stack.getItemMeta();
            for (var key : meta.getPersistentDataContainer().getKeys()) {
                String k = key.getKey();
                if (k.equals("tax_crate") || k.equals("relief") || k.equals("estate_cash")
                        || k.equals("family_purse") || k.equals("official_salt") || k.equals("bridge_brace")) {
                    return true;
                }
            }
            if (meta instanceof BlockStateMeta bsm && bsm.hasBlockState() && bsm.getBlockState() instanceof Container c) {
                for (var inner : c.getSnapshotInventory().getContents()) {
                    if (inner != null && !inner.isEmpty()) return true;
                }
            }
        }
        return false;
    }

    public static boolean carriesHeavyOrSealedLoad(Player p) {
        long units = 0;
        for (var stack : p.getInventory().getContents()) {
            if (stack == null || stack.isEmpty()) continue;
            if (stack.hasItemMeta()) {
                for (var key : stack.getItemMeta().getPersistentDataContainer().getKeys()) {
                    String k = key.getKey();
                    if (k.equals("tax_crate") || k.equals("relief") || k.equals("estate_cash") || k.equals("family_purse")) {
                        return true;
                    }
                }
            }
            if (BULK_COMMODITIES.contains(stack.getType())) units += 9L * stack.getAmount();
            else if (stack.getMaxStackSize() > 1) units += stack.getAmount();
            if (units > 32) return true;
        }
        return false;
    }

    public boolean isPatrolled(int cx, int cz, int currentSeason) throws SQLException {
        return s.number("""
            SELECT count(*) FROM road_patrol
            WHERE until_season>=? AND abs(cx-?)<=8 AND abs(cz-?)<=8""", currentSeason, cx, cz) > 0;
    }

    public void deployPatrol(String actor, String manorId) throws SQLException {
        var m = realm.manors.register.manor(manorId);
        int cx = m.x() >> 4, cz = m.z() >> 4;
        String owner = s.owner(cx, cz);
        require(owner != null, "巡防岗哨须依托已建领辖区设立");
        String polity = s.politics.nation(owner) == null ? "crown" : s.politics.nation(owner);
        boolean isMarshal = realm.bureaucracy != null && realm.bureaucracy.holdsRole(polity, ImperialBureaucracy.CourtRole.MARSHAL, actor);
        require(realm.manors.register.manages(m, actor) || isMarshal, "须由庄主、领地持印人或本邦军务元帅（Marschall）派驻巡路乡勇");
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        require(!isPatrolled(cx, cz, season), "本区周边八区块已有当季有效巡防");
        realm.labor.reserve(manorId, 6, "巡防/" + season);
        s.update("INSERT OR REPLACE INTO road_patrol VALUES(?,?,?,?)", polity, cx, cz, season + 1);
    }

    /** CK3/EU5 Travel Danger (0-100%) for a chunk given paving, Control, Court Marshal, Knight Escorts, patrols & road breaks. */
    public int chunkDanger(int cx, int cz, RoadSurface surface) throws SQLException {
        int base = surface == null ? 38 : switch (surface) {
            case MASONRY -> 4;
            case COBBLE -> 10;
            case WOOD -> 12;
            case GRAVEL -> 18;
            case EARTH -> 24;
        };
        String owner = s.owner(cx, cz);
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        if (owner == null) {
            base += 18;
        } else {
            int ctrl = realm != null && realm.proximity != null ? realm.proximity.chunkControl(owner, cx, cz) : 60;
            base += (100 - ctrl) / 3;
            String polity = s.politics.nation(owner) == null ? "crown" : s.politics.nation(owner);
            if (realm != null && realm.estates != null
                    && realm.estates.hasPrivilege(polity, EstatesLedger.Privilege.MARSHAL_HEREDITARY)) {
                base -= 15;
            }
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='court_office'") != null
                    && s.number("SELECT count(*) FROM court_office WHERE polity=? AND role='MARSHAL'", polity) > 0) {
                base = base * 75 / 100; // Court Marshal -25% bandit danger
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='road_work'") != null) {
            if (s.number("SELECT count(*) FROM road_work WHERE (x>>4)=? AND (z>>4)=? AND result IS NULL", cx, cz) > 0) {
                base += 25;
            }
        }
        if (isPatrolled(cx, cz, season)) base -= 25;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='knight_escort_charter'") != null) {
            ImperialEcologies eco = realm != null ? realm.ecologies : new ImperialEcologies(s, null);
            if (eco.hasActiveKnightEscortNear(cx, cz)) {
                base /= 2; // Imperial Knight Armed Escort Charter (Geleitsrecht) cuts road danger by 50%!
            }
        }
        return Math.clamp(base, 0, 95);
    }

    public int routeDanger(List<Point> path, boolean sea) throws SQLException {
        if (path == null || path.isEmpty()) return 0;
        if (sea) return 8;
        int sum = 0, samples = 0;
        int step = Math.max(1, path.size() / 12);
        for (int i = 0; i < path.size(); i += step) {
            Point p = path.get(i);
            RoadSurface surf = null;
            if (realm != null && realm.roads.loaded(p)) {
                surf = RoadSurface.of(realm.roads.block(p).getType());
            }
            sum += chunkDanger(p.x() >> 4, p.z() >> 4, surf);
            samples++;
        }
        return samples == 0 ? 0 : sum / samples;
    }

    /** Enforces convoy road security & credits Free Imperial City Staple Right customs on transit! */
    public void checkRoadSecurity(String routeName, Point pt, String tripId, String sender, Team team) throws SQLException {
        // Free Imperial City Staple Right (强制转运权 Stapelrecht): transit convoy credits +2 wheat customs once per city per trip!
        String chunkOwner = s.owner(pt.x() >> 4, pt.z() >> 4);
        if (chunkOwner != null && realm != null && realm.ecologies != null) {
            String cityPolity = s.politics.nation(chunkOwner) == null ? chunkOwner : s.politics.nation(chunkOwner);
            if (realm.ecologies.ecologyOf(cityPolity) == ImperialEcologies.Ecology.FREE_IMPERIAL_CITY) {
                if (s.update("INSERT OR IGNORE INTO staple_customs_receipt VALUES(?,?)", tripId, cityPolity) == 1
                        && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='treasury'") != null) {
                    int cur = s.number("SELECT grain FROM treasury WHERE title=?", cityPolity);
                    s.update("INSERT OR REPLACE INTO treasury VALUES(?,?)", cityPolity, cur + 2);
                }
            }
        }

        var existing = s.value("SELECT reason FROM road_incident WHERE trip_id=? AND cleared=0", tripId);
        if (existing != null) {
            team.halt();
            throw new IllegalArgumentException(existing + "（请到 " + pt.x() + "," + pt.y() + "," + pt.z() + " 潜行右键脚夫护送复行）");
        }
        if (s.number("SELECT count(*) FROM road_incident WHERE trip_id=?", tripId) > 0) return;

        RoadSurface surf = realm != null && realm.roads.loaded(pt) ? RoadSurface.of(realm.roads.block(pt).getType()) : RoadSurface.EARTH;
        int danger = chunkDanger(pt.x() >> 4, pt.z() >> 4, surf);
        if (danger < 32) return;

        if (realm != null) {
            boolean escorted = !realm.world.getNearbyPlayers(pt.feet(realm.world), 18).isEmpty();
            if (escorted) return;
        }

        int hash = Math.floorMod(Objects.hash(tripId, pt.x() >> 4, pt.z() >> 4), 100);
        if (hash >= danger / 2) return;

        String reason = surf == RoadSurface.EARTH || surf == RoadSurface.GRAVEL ? "荒僻土路车轴受阻" : "治安废弛遭路匪惊扰";
        s.update("INSERT INTO road_incident VALUES(?,?,?,?,?,0)", tripId, routeName, pt.x(), pt.z(), reason);
        team.porter().getPersistentDataContainer().set(haltedKey, PersistentDataType.STRING, tripId);
        team.halt();

        if (chunkOwner != null && realm != null && realm.contracts != null) {
            var t = s.title(chunkOwner);
            if (t.parent() != null) {
                realm.contracts.recordGrievance(chunkOwner, 25, "辖区驿道 " + routeName + " 治安废弛致商队受阻");
            }
        }
        throw new IllegalArgumentException(reason + "（险度 " + danger + "%，请亲临护送、聘请帝国自由骑士护镖或派庄户巡防）");
    }

    /** Diegetic convoy rescue: crouch + right-click a halted porter in the field to clear axle/bandit delay! */
    @EventHandler(ignoreCancelled = true)
    public void onEscortRescue(PlayerInteractEntityEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || !e.getPlayer().isSneaking()) return;
        if (!(e.getRightClicked() instanceof Mannequin porter)) return;
        String tripId = porter.getPersistentDataContainer().get(haltedKey, PersistentDataType.STRING);
        if (tripId == null) return;
        e.setCancelled(true);
        try {
            s.update("UPDATE road_incident SET cleared=1 WHERE trip_id=?", tripId);
            porter.getPersistentDataContainer().remove(haltedKey);
            porter.getWorld().playSound(porter.getLocation(), Sound.BLOCK_ANVIL_USE, 0.8f, 1.3f);
            e.getPlayer().sendActionBar(Component.text("已整修车轴驱散路匪，脚夫车队恢复前行！"));
        } catch (SQLException ignored) { }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || (realm != null && p.getWorld() != realm.world)) return;
        Inventory top = e.getView().getTopInventory();
        InventoryType type = top.getType();
        if (type != InventoryType.ENDER_CHEST && type != InventoryType.SHULKER_BOX) return;

        ItemStack moving = null;
        if (e.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY && e.getClickedInventory() != top) {
            moving = e.getCurrentItem();
        } else if (e.getClickedInventory() == top) {
            if (e.getAction() == InventoryAction.HOTBAR_SWAP) {
                moving = e.getHotbarButton() >= 0 ? p.getInventory().getItem(e.getHotbarButton()) : p.getInventory().getItemInOffHand();
            } else {
                moving = e.getCursor();
            }
        }
        if (isBulkRestricted(moving)) {
            e.setCancelled(true);
            p.sendActionBar(Component.text("大宗物资与封缄货单不可存入末影箱或潜影盒，须由驿道车船实运"));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || (realm != null && p.getWorld() != realm.world)) return;
        Inventory top = e.getView().getTopInventory();
        if (top.getType() != InventoryType.ENDER_CHEST && top.getType() != InventoryType.SHULKER_BOX) return;
        if (!isBulkRestricted(e.getOldCursor())) return;
        int topSize = top.getSize();
        for (int rawSlot : e.getRawSlots()) {
            if (rawSlot < topSize) {
                e.setCancelled(true);
                p.sendActionBar(Component.text("大宗物资与封缄货单不可存入末影箱或潜影盒，须由驿道车船实运"));
                return;
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onToggleGlide(EntityToggleGlideEvent e) {
        if (!e.isGliding() || !(e.getEntity() instanceof Player p) || (realm != null && p.getWorld() != realm.world)) return;
        if (carriesHeavyOrSealedLoad(p)) {
            e.setCancelled(true);
            p.sendActionBar(Component.text("身负大宗重货或公私税银，无法展翅滑翔，请走水陆驿道"));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPearlTeleport(PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        if (realm != null && p.getWorld() != realm.world) return;
        if (e.getCause() != PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                && e.getCause() != PlayerTeleportEvent.TeleportCause.CONSUMABLE_EFFECT) return;
        if (carriesHeavyOrSealedLoad(p)) {
            e.setCancelled(true);
            p.sendActionBar(Component.text("身负大宗重货或封缄税银，无法凭虚空传送跨越路卡"));
        }
    }

    public void openPatrolDialog(Player p, String[] args) throws SQLException {
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        if (args.length >= 2) {
            deployPatrol(p.getUniqueId().toString(), args[1]);
            p.sendMessage("已抽调 6 份庄园劳役派驻当季巡路乡勇，周边八区块路匪险度大幅下降！");
        }
        RoadSurface surf = RoadSurface.of(p.getLocation().getBlock().getRelative(0, -1, 0).getType());
        int danger = chunkDanger(cx, cz, surf);
        boolean patrolled = isPatrolled(cx, cz, season);
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("所在区块　" + cx + "，" + cz + "　｜　脚下路况　" + (surf == null ? "荒野草地" : surf.name())));
        body.add(text("当前行旅险度　" + danger + "%　｜　巡防状态　" + (patrolled ? "当季乡勇在岗" : "尚无巡防岗哨")));
        body.add(text("大宗货物禁入末影箱与潜影盒，重装背负禁绝鞘翅与珍珠传送。铺筑砖石大道、任命军务元帅（-25%）、聘请帝国自由骑士护商（Geleit -50%）或派驻巡路乡勇可确保商路畅通。"));
        String actor = p.getUniqueId().toString();
        for (String mid : realm.diplomacy.column("SELECT id FROM manor WHERE owner=? ORDER BY id", actor)) {
            var m = realm.manors.register.manor(mid);
            if (s.owner(m.x() >> 4, m.z() >> 4) != null) {
                buttons.add(command("由 " + m.name() + " 派巡防（6 工时）", "realm patrol " + mid));
            }
        }
        buttons.add(command("公共货运与航线", "realm freight"));
        buttons.add(command("风土与控制度", "realm control"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "大宗物流与货线治安", body, List.of(), buttons, 2);
    }
}
