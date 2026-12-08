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
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BellRingEvent;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Medieval Castle Fortifications & 7 Physical 3D Siege / Counter-Siege Engines:
 * 1. `攻城槌 (Battering Ram)` — Cooperative log ramming at gates
 * 2. `攀城云梯 (Scaling Ladder)` — Assault ladders vs Halberd push-off
 * 3. `配重投石机 (Counterweight Trebuchet)` — Grindstone-on-post firing boulders & Pine-Pitch fire-pots
 * 4. `扭力攻城床弩 (Torsion Ballista)` — Fletching-Table/Dispenser on post firing flat-trajectory piercing javelins
 * 5. `黑火药轰城臼炮 (Siege Bombard)` — Blast-Furnace breech + Anvil/Iron-Block barrel firing black-powder cannonballs (145-185 gate dmg!)
 * 6. `移动攻城塔楼 (Mobile Siege Belfry / Wandelturm)` — Wainwright-kit armored scaffolding tower giving climbers -70% arrow cover
 * 7. `工兵坑道爆破药箱 (Sapping Petard)` & `铁蒺藜拒马鹿砦 (Anti-Cavalry Chevaux-de-frise / Caltrops)` — Gate undermining fuse (can be doused by defenders!) & horse-crippling barricades
 */
public final class SiegeFortifications implements Listener {
    public record Gate(int id, String polity, int wx, int wy, int wz, int west, int east, int bottom, int top,
                       int zFixed, boolean alongX, boolean ironGrade, int hp, int maxHp, boolean lowered) {}

    private record RamState(int gateId, Location ramBlock, long lastPushTick, Set<UUID> recentPushers) {}

    private record BelfryTower(Location base, List<Block> placedBlocks, long expiresAtMs) {}

    private record ActivePetard(int gateId, String attacker, Block fuseBlock, BukkitTask detonationTask) {}

    private record CaltropField(String defenderOwner, long expiresAtMs) {}

    private final RealmStore s;
    private final RealmService realm;
    private final NamespacedKey boulderKey, incendiaryKey, bombardKey, steelShotKey, ballistaBoltKey;
    private final Map<Location, RamState> activeRams = new HashMap<>();
    private final Map<Location, Long> cauldronCooldowns = new HashMap<>();
    private final Map<Location, Long> bombardCoolUntilMs = new HashMap<>();
    private final Map<UUID, Long> horseHazardImmunityUntil = new HashMap<>();
    private final Set<Block> temporarySiegeLadders = new HashSet<>();
    private final List<BelfryTower> activeBelfries = new ArrayList<>();
    private final Map<Location, ActivePetard> activePetards = new HashMap<>();
    private final Map<Long, CaltropField> caltropCells = new HashMap<>();
    private List<Gate> cachedLoweredGates = null;

    public SiegeFortifications(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        this.boulderKey = realm == null ? new NamespacedKey("feudalsurvey", "trebuchet_boulder") : new NamespacedKey(realm.plugin, "trebuchet_boulder");
        this.incendiaryKey = realm == null ? new NamespacedKey("feudalsurvey", "trebuchet_fire") : new NamespacedKey(realm.plugin, "trebuchet_fire");
        this.bombardKey = realm == null ? new NamespacedKey("feudalsurvey", "bombard_shell") : new NamespacedKey(realm.plugin, "bombard_shell");
        this.steelShotKey = realm == null ? new NamespacedKey("feudalsurvey", "bombard_steel") : new NamespacedKey(realm.plugin, "bombard_steel");
        this.ballistaBoltKey = realm == null ? new NamespacedKey("feudalsurvey", "ballista_bolt") : new NamespacedKey(realm.plugin, "ballista_bolt");

        s.update("""
            CREATE TABLE IF NOT EXISTS fort_gate(
              id INTEGER PRIMARY KEY,
              polity TEXT NOT NULL REFERENCES title(id),
              wx INTEGER NOT NULL, wy INTEGER NOT NULL, wz INTEGER NOT NULL,
              min_c INTEGER NOT NULL, max_c INTEGER NOT NULL,
              bottom INTEGER NOT NULL, top INTEGER NOT NULL,
              fixed_coord INTEGER NOT NULL,
              along_x INTEGER NOT NULL,
              iron_grade INTEGER NOT NULL DEFAULT 1,
              hp INTEGER NOT NULL,
              max_hp INTEGER NOT NULL,
              lowered INTEGER NOT NULL DEFAULT 1,
              UNIQUE(wx, wy, wz))""");

        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
            // Lightweight 10-tick check for player-ridden horses hitting anti-cavalry caltrops/barricades
            Bukkit.getScheduler().runTaskTimer(realm.plugin, this::tickMountedPlayerBarricades, 40L, 10L);
        }
    }

    private void invalidateGateCache() {
        cachedLoweredGates = null;
    }

    private List<Gate> activeLoweredGates() throws SQLException {
        if (cachedLoweredGates != null) return cachedLoweredGates;
        var list = new ArrayList<Gate>();
        try (var q = s.sql("SELECT * FROM fort_gate WHERE hp>0 AND lowered=1"); var r = q.executeQuery()) {
            while (r.next()) list.add(readGate(r));
        }
        cachedLoweredGates = list;
        return list;
    }

    public boolean hasFortificationRegal(String titleId) throws SQLException {
        var t = s.title(titleId);
        if (t.parent() == null) return true;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feudal_contract'") != null
                && s.value("SELECT fief FROM feudal_contract WHERE fief=?", titleId) != null) {
            int rights = s.number("SELECT rights FROM feudal_contract WHERE fief=?", titleId);
            if ((rights & FeudalContracts.Right.FORTIFICATION.mask) != 0
                    || (rights & FeudalContracts.Right.MARCH.mask) != 0) {
                return true;
            }
        }
        return false;
    }

    public static int ramImpactDamage(int pusherCount, boolean ironGradeGate) {
        int clamped = Math.clamp(pusherCount, 1, 4);
        int raw = 14 * clamped + (clamped >= 2 ? 6 : 0);
        return ironGradeGate ? Math.max(8, raw * 80 / 100) : raw;
    }

    public static int bombardGateDamage(boolean steelShot, boolean ironGradeGate) {
        int base = steelShot ? 185 : 145;
        return ironGradeGate ? base : base + 35;
    }

    public static int ballistaBoltDamage(boolean flaxCordBoosted) {
        return flaxCordBoosted ? 22 : 17;
    }

    public static int petardGateDamage(boolean ironGradeGate) {
        return ironGradeGate ? 160 : 200;
    }

    public Gate registerPortcullis(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        Block winch = p.getTargetBlockExact(6);
        require(winch != null && (winch.getType() == Material.LEVER || winch.getType() == Material.GRINDSTONE),
                "请瞄准城门旁侧用于升降铁栅的绞盘（砂轮或拉杆）");
        String localTitle = s.owner(winch.getX() >> 4, winch.getZ() >> 4);
        require(localTitle != null && actor.equals(s.title(localTitle).seal()), "城防铁栅门须建在本领辖区内并由现任持印人验收");

        Block seed = null;
        for (int dx = -3; dx <= 3 && seed == null; dx++) {
            for (int dy = -2; dy <= 2 && seed == null; dy++) {
                for (int dz = -3; dz <= 3 && seed == null; dz++) {
                    Block cand = winch.getRelative(dx, dy, dz);
                    if (cand.getType() == Material.IRON_BARS || Tag.FENCES.isTagged(cand.getType())) {
                        seed = cand;
                    }
                }
            }
        }
        require(seed != null, "绞盘三格内须先砌好落下的铁栅栏（二级铁栅城门）或木栅栏（一级寨门）");
        boolean iron = seed.getType() == Material.IRON_BARS;
        if (iron) {
            require(hasFortificationRegal(localTitle),
                    "修筑二级铁栅城门须享有封君授予之「筑城特权 (Befestigungsregal)」或边侯特许；当前仅可修筑木栅寨门");
        }

        Material gateMat = seed.getType();
        int xMin = seed.getX(), xMax = seed.getX(), zMin = seed.getZ(), zMax = seed.getZ();
        while (xMax - xMin < 5 && realm.world.getBlockAt(xMin - 1, seed.getY(), seed.getZ()).getType() == gateMat) xMin--;
        while (xMax - xMin < 5 && realm.world.getBlockAt(xMax + 1, seed.getY(), seed.getZ()).getType() == gateMat) xMax++;
        while (zMax - zMin < 5 && realm.world.getBlockAt(seed.getX(), seed.getY(), zMin - 1).getType() == gateMat) zMin--;
        while (zMax - zMin < 5 && realm.world.getBlockAt(seed.getX(), seed.getY(), zMax + 1).getType() == gateMat) zMax++;

        boolean alongX = (xMax - xMin) >= (zMax - zMin);
        int minC = alongX ? xMin : zMin;
        int maxC = alongX ? xMax : zMax;
        int fixed = alongX ? seed.getZ() : seed.getX();
        require(maxC - minC >= 1 && maxC - minC <= 4, "铁栅城门净宽须为 2 至 5 格");

        int bottom = seed.getY(), top = seed.getY();
        while (top - bottom < 4 && gateBlock(alongX, minC, bottom - 1, fixed).getType() == gateMat) bottom--;
        while (top - bottom < 4 && gateBlock(alongX, minC, top + 1, fixed).getType() == gateMat) top++;
        require(top - bottom >= 1, "城门净高须至少 2 格");

        int maxHp = iron ? 240 : 120;
        String polity = s.politics.nation(localTitle) == null ? localTitle : s.politics.nation(localTitle);
        s.update("""
            INSERT OR REPLACE INTO fort_gate(polity,wx,wy,wz,min_c,max_c,bottom,top,fixed_coord,along_x,iron_grade,hp,max_hp,lowered)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,1)""",
                polity, winch.getX(), winch.getY(), winch.getZ(), minC, maxC, bottom, top, fixed, alongX ? 1 : 0, iron ? 1 : 0, maxHp, maxHp);
        invalidateGateCache();
        int id = s.number("SELECT id FROM fort_gate WHERE wx=? AND wy=? AND wz=?", winch.getX(), winch.getY(), winch.getZ());
        p.sendMessage("已登记" + (iron ? "二级铁栅城门" : "一级木栅寨门") + " #" + id + "（结构耐久 " + maxHp + "，区块城防分 +35）！右键绞盘即可升降闸门。");
        return gate(id);
    }

    private Block gateBlock(boolean alongX, int varCoord, int y, int fixedCoord) {
        return alongX ? realm.world.getBlockAt(varCoord, y, fixedCoord) : realm.world.getBlockAt(fixedCoord, y, varCoord);
    }

    public Gate gate(int id) throws SQLException {
        try (var q = s.sql("SELECT * FROM fort_gate WHERE id=?", id); var r = q.executeQuery()) {
            require(r.next(), "未知城门 #" + id);
            return readGate(r);
        }
    }

    private static Gate readGate(java.sql.ResultSet r) throws SQLException {
        return new Gate(r.getInt("id"), r.getString("polity"), r.getInt("wx"), r.getInt("wy"), r.getInt("wz"),
                r.getInt("min_c"), r.getInt("max_c"), r.getInt("bottom"), r.getInt("top"),
                r.getInt("fixed_coord"), r.getBoolean("along_x"), r.getBoolean("iron_grade"),
                r.getInt("hp"), r.getInt("max_hp"), r.getBoolean("lowered"));
    }

    private Gate gateAtBlock(Block b) throws SQLException {
        try (var q = s.sql("SELECT * FROM fort_gate WHERE bottom<=? AND top>=?", b.getY(), b.getY());
             var r = q.executeQuery()) {
            while (r.next()) {
                Gate g = readGate(r);
                int varC = g.alongX() ? b.getX() : b.getZ();
                int fixC = g.alongX() ? b.getZ() : b.getX();
                if (fixC == g.zFixed() && varC >= g.west() && varC <= g.east()) return g;
            }
        }
        return null;
    }

    public Location nearestHostileGate(Location from, String attackerActor, double radius) {
        try {
            Location best = null;
            double bestSq = radius * radius;
            for (Gate g : activeLoweredGates()) {
                String defenderSeal = s.title(g.polity()).seal();
                if (realm.retinues != null && !realm.retinues.areAtActiveWar(attackerActor, defenderSeal)) continue;
                int midC = (g.west() + g.east()) / 2;
                Location loc = g.alongX()
                        ? new Location(realm.world, midC + 0.5, g.bottom(), g.zFixed() + 0.5)
                        : new Location(realm.world, g.zFixed() + 0.5, g.bottom(), midC + 0.5);
                double d = loc.distanceSquared(from);
                if (d < bestSq) { bestSq = d; best = loc; }
            }
            return best;
        } catch (SQLException e) {
            return null;
        }
    }

    public void damageGateAt(Location loc, String attackerActor, int damage) {
        try {
            Gate g = gateAtBlock(loc.getBlock());
            if (g == null || g.hp() <= 0) return;
            String defenderSeal = s.title(g.polity()).seal();
            if (realm.retinues != null && !realm.retinues.areAtActiveWar(attackerActor, defenderSeal)) return;
            if (realm != null && realm.exploitGuard != null) {
                Player atkP = null;
                try { atkP = Bukkit.getPlayer(UUID.fromString(attackerActor)); } catch (Exception ignored) { }
                if (!realm.exploitGuard.checkLiveHeavySiegeAllowed(g.polity(), atkP)) return;
            }
            applyGateDamage(g, damage);
        } catch (SQLException ignored) { }
    }

    private void applyGateDamage(Gate g, int damage) throws SQLException {
        int nextHp = Math.max(0, g.hp() - damage);
        s.update("UPDATE fort_gate SET hp=?,lowered=? WHERE id=?", nextHp, nextHp > 0 ? 1 : 0, g.id());
        invalidateGateCache();
        int midC = (g.west() + g.east()) / 2;
        Location center = gateBlock(g.alongX(), midC, g.bottom() + 1, g.zFixed()).getLocation().add(0.5, 0.5, 0.5);
        realm.world.playSound(center, nextHp == 0 ? Sound.ENTITY_ZOMBIE_BREAK_WOODEN_DOOR : Sound.ENTITY_ZOMBIE_ATTACK_IRON_DOOR, 1.4f, 0.75f);
        realm.world.spawnParticle(Particle.BLOCK, center, 24, 0.6, 0.6, 0.6, Material.IRON_BARS.createBlockData());

        if (nextHp == 0) {
            for (int y = g.bottom(); y <= g.top(); y++) {
                for (int c = g.west(); c <= g.east(); c++) {
                    Block cell = gateBlock(g.alongX(), c, y, g.zFixed());
                    if (cell.getType() == Material.IRON_BARS || Tag.FENCES.isTagged(cell.getType())) {
                        cell.setType(Material.AIR);
                    }
                }
            }
            if (realm.campaigns != null) {
                realm.campaigns.recordGateBreach(g.polity(), g.wx() >> 4, g.wz() >> 4);
            }
            if (realm.captivity != null) {
                realm.captivity.applyMoraleShock(s.title(g.polity()).seal(), NobleCaptivityAndMorale.MoraleShock.GATE_SHATTERED);
            }
            Bukkit.broadcast(Component.text("◆ 破城通报：" + s.title(g.polity()).name() + " 之城门 #" + g.id()
                    + " 被攻城部队轰破洞开（攻方战役战果 +15，区块要塞锁钥解除）！", NamedTextColor.RED));
        }
    }

    private void toggleWinch(Player p, Gate g) throws SQLException {
        String actor = p.getUniqueId().toString();
        String seal = s.title(g.polity()).seal();
        boolean authorized = actor.equals(seal) || s.number("""
            SELECT count(*) FROM manor WHERE owner=? AND abs(x-?)<=48 AND abs(z-?)<=48""", actor, g.wx(), g.wz()) > 0;
        require(authorized, "仅本领守将或门楼庄主可操纵城门绞盘");
        require(g.hp() > 0, "城门已被攻城器械撞毁（耐久 0/" + g.maxHp() + "），须持桥路铁件或精锻钢锭右键绞盘修复");

        boolean nextLowered = !g.lowered();
        Material fill = g.ironGrade() ? Material.IRON_BARS : Material.SPRUCE_FENCE;
        for (int y = g.bottom(); y <= g.top(); y++) {
            if (!nextLowered && y == g.top()) continue;
            for (int c = g.west(); c <= g.east(); c++) {
                Block cell = gateBlock(g.alongX(), c, y, g.zFixed());
                if (nextLowered && cell.isEmpty()) cell.setType(fill);
                else if (!nextLowered && cell.getType() == fill) cell.setType(Material.AIR);
            }
        }
        s.update("UPDATE fort_gate SET lowered=? WHERE id=?", nextLowered ? 1 : 0, g.id());
        invalidateGateCache();
        realm.world.playSound(new Location(realm.world, g.wx() + 0.5, g.wy() + 0.5, g.wz() + 0.5),
                nextLowered ? Sound.BLOCK_IRON_DOOR_CLOSE : Sound.BLOCK_IRON_DOOR_OPEN, 1.2f, 0.7f);
        p.sendActionBar(Component.text((nextLowered ? "落下铁栅闸门（闭城死守）" : "绞起铁栅闸门（开城放行）") + " · 耐久 " + g.hp() + "/" + g.maxHp()));
    }

    private boolean isInsideActiveBelfry(Location loc) {
        long now = System.currentTimeMillis();
        activeBelfries.removeIf(t -> t.expiresAtMs() < now);
        for (BelfryTower t : activeBelfries) {
            if (Math.abs(loc.getX() - t.base().getX()) <= 2.2
                    && Math.abs(loc.getZ() - t.base().getZ()) <= 2.2
                    && loc.getY() >= t.base().getY() - 0.5 && loc.getY() <= t.base().getY() + 6.5) {
                return true;
            }
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onGatePickaxeGuard(BlockBreakEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world || e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        Block b = e.getBlock();
        if (b.getType() != Material.IRON_BARS && !Tag.FENCES.isTagged(b.getType())) return;
        try {
            Gate g = gateAtBlock(b);
            if (g != null && g.hp() > 0) {
                e.setCancelled(true);
                e.getPlayer().sendActionBar(Component.text("城门坚固（耐久 " + g.hp() + "/" + g.maxHp()
                        + "），普通镐斧无法凿穿，须架设轰城臼炮、攻城槌、爆破药箱或投石机破门！"));
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBattlementAndBelfryCover(EntityDamageByEntityEvent e) {
        if (realm == null || !(e.getEntity() instanceof LivingEntity target) || target.getWorld() != realm.world) return;

        // Torsion Ballista Bolt high-impact pierce & cavalry dismount!
        if (e.getDamager() instanceof AbstractArrow bolt && bolt.getPersistentDataContainer().has(ballistaBoltKey, PersistentDataType.BYTE)) {
            boolean flax = bolt.getPersistentDataContainer().getOrDefault(ballistaBoltKey, PersistentDataType.BYTE, (byte) 1) == 2;
            e.setDamage(ballistaBoltDamage(flax));
            if (target.getVehicle() instanceof AbstractHorse horse) {
                horse.removePassenger(target);
            }
        }

        if (!(e.getDamager() instanceof AbstractArrow arrow)) return;

        // 1. Mobile Siege Belfry (-70% arrow cover while climbing inside armored siege tower!)
        if (isInsideActiveBelfry(target.getLocation())) {
            e.setDamage(e.getDamage() * 0.30);
            if (target instanceof Player p) {
                p.sendActionBar(Component.text("移动攻城塔楼木盾掩护 · 箭矢伤害削减 70%！", NamedTextColor.GOLD));
            }
            return;
        }

        // 2. Castle Stone Battlement Parapet (-60% arrow cover)
        Vector incoming = arrow.getVelocity().clone().setY(0);
        if (incoming.lengthSquared() < 0.01) return;
        Vector towardShooter = incoming.normalize().multiply(-1.0);
        Block parapet = target.getLocation().add(towardShooter.getX(), 0.6, towardShooter.getZ()).getBlock();
        if (Tag.WALLS.isTagged(parapet.getType()) || Tag.STAIRS.isTagged(parapet.getType())
                || parapet.getType().name().contains("STONE_BRICK")) {
            e.setDamage(e.getDamage() * 0.40);
            if (target instanceof Player p) {
                p.sendActionBar(Component.text("雉堞垛口掩护 · 箭矢伤害削减 60%"));
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onWatchtowerBell(BellRingEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world) return;
        Location bellLoc = e.getBlock().getLocation().add(0.5, 0.5, 0.5);
        String owner = null;
        try { owner = s.owner(bellLoc.getBlockX() >> 4, bellLoc.getBlockZ() >> 4); } catch (SQLException ignored) { }
        if (owner == null) return;

        int hostiles = 0;
        try {
            String defenderSeal = s.title(owner).seal();
            for (Mannequin m : realm.world.getNearbyEntitiesByType(Mannequin.class, bellLoc, 96.0)) {
                String cmd = m.getPersistentDataContainer().get(new NamespacedKey(realm.plugin, "retinue_commander"), PersistentDataType.STRING);
                if (cmd != null && !cmd.equals(defenderSeal)) hostiles++;
            }
            for (Player p : realm.world.getNearbyPlayers(bellLoc, 96.0)) {
                if (!p.getUniqueId().toString().equals(defenderSeal) && realm.retinues != null
                        && realm.retinues.areAtActiveWar(p.getUniqueId().toString(), defenderSeal)) {
                    hostiles++;
                }
            }
            realm.world.spawnParticle(Particle.CAMPFIRE_SIGNAL_SMOKE, bellLoc.clone().add(0, 2.5, 0), 30, 0.4, 1.8, 0.4, 0.02);
            if (hostiles > 0) {
                Bukkit.broadcast(Component.text("◆ 烽燧警钟：" + s.title(owner).name() + " (" + bellLoc.getBlockX() + "," + bellLoc.getBlockZ()
                        + ") 鸣钟示警，九十六格内侦得敌军兵甲 " + hostiles + " 处！", NamedTextColor.GOLD));
            } else if (e.getEntity() instanceof Player ringer) {
                ringer.sendActionBar(Component.text("烽燧瞭望 · 方圆九十六格内四境安宁，未见敌军旌旗"));
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSiegeInteract(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        if (b.getWorld() != realm.world) return;
        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        ItemStack off = p.getInventory().getItemInOffHand();

        try {
            // 0. Defuse an enemy Sapping Petard fuse by dousing with Water Bucket or Sneak-Right-Clicking!
            ActivePetard petard = activePetards.remove(b.getLocation());
            if (petard != null && (held.getType() == Material.WATER_BUCKET || p.isSneaking())) {
                e.setCancelled(true);
                petard.detonationTask().cancel();
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_FIRE_EXTINGUISH, 1.2f, 1.1f);
                b.getWorld().spawnParticle(Particle.SPLASH, b.getLocation().add(0.5, 1.0, 0.5), 20, 0.3, 0.2, 0.3);
                Bukkit.broadcast(Component.text("◆ 守城拆雷：" + p.getName() + " 扑灭了城门下嘶嘶作响的工兵爆破药箱引信！", NamedTextColor.AQUA));
                return;
            }

            // 1. Portcullis Winch & Repair
            Integer gateId = null;
            try (var q = s.sql("SELECT id FROM fort_gate WHERE wx=? AND wy=? AND wz=?", b.getX(), b.getY(), b.getZ());
                 var r = q.executeQuery()) {
                if (r.next()) gateId = r.getInt(1);
            }
            if (gateId != null) {
                e.setCancelled(true);
                Gate g = gate(gateId);
                boolean brace = held.getType() == Material.IRON_INGOT && held.hasItemMeta()
                        && held.getItemMeta().getPersistentDataContainer().has(new NamespacedKey(realm.plugin, "bridge_brace"), PersistentDataType.BYTE);
                boolean steel = realm.resources != null && realm.resources.isSpecialty(held, RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL);
                if (brace || steel) {
                    if (g.hp() >= g.maxHp()) {
                        p.sendActionBar(Component.text("城门完好无损（" + g.hp() + "/" + g.maxHp() + "）"));
                        return;
                    }
                    held.subtract();
                    int repaired = Math.min(g.maxHp(), g.hp() + (steel ? 160 : 80));
                    s.update("UPDATE fort_gate SET hp=? WHERE id=?", repaired, g.id());
                    invalidateGateCache();
                    realm.world.playSound(b.getLocation(), Sound.BLOCK_ANVIL_USE, 0.9f, 1.0f);
                    p.sendActionBar(Component.text("耗" + (steel ? "精锻钢锭" : "桥路铁件") + "抢修城门 · 耐久恢复至 " + repaired + "/" + g.maxHp()));
                    return;
                }
                toggleWinch(p, g);
                return;
            }

            // 2. Boiling Pitch / Water Cauldron
            if ((b.getType() == Material.LAVA_CAULDRON || b.getType() == Material.WATER_CAULDRON)
                    && p.isSneaking() && held.isEmpty()) {
                Block below = b.getRelative(BlockFace.DOWN);
                boolean heated = b.getType() == Material.LAVA_CAULDRON || below.getType() == Material.MAGMA_BLOCK
                        || ((below.getType() == Material.CAMPFIRE || below.getType() == Material.SOUL_CAMPFIRE)
                        && below.getBlockData() instanceof Campfire cf && cf.isLit());
                if (heated) {
                    e.setCancelled(true);
                    long now = System.currentTimeMillis();
                    if (cauldronCooldowns.getOrDefault(b.getLocation(), 0L) > now) {
                        p.sendActionBar(Component.text("城头沸釜尚在蓄热熬煮中，请稍候倾倒"));
                        return;
                    }
                    cauldronCooldowns.put(b.getLocation(), now + 15_000L);
                    Vector dir = p.getLocation().getDirection().setY(0).normalize();
                    Location dropOrigin = b.getLocation().add(0.5 + dir.getX() * 1.5, -0.5, 0.5 + dir.getZ() * 1.5);
                    pourBoilingCauldron(p, b, dropOrigin, b.getType() == Material.LAVA_CAULDRON);
                    return;
                }
            }

            // 3. Engine #5: Black-Powder Siege Bombard (BLAST_FURNACE breech + adjacent ANVIL or IRON_BLOCK barrel)
            if (b.getType() == Material.BLAST_FURNACE && realm.resources != null
                    && realm.resources.isSpecialty(held, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX)
                    && held.getAmount() >= 2) {
                Block barrelBlock = findHorizontalBarrel(b);
                boolean steelShot = realm.resources.isSpecialty(off, RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL);
                boolean stoneShot = off.getType() == Material.COBBLESTONE && off.getAmount() >= 4;
                if (barrelBlock != null && (steelShot || stoneShot)) {
                    e.setCancelled(true);
                    fireSiegeBombard(p, b, barrelBlock, held, off, steelShot);
                    return;
                }
            }

            // 4. Engine #4: Torsion Ballista (FLETCHING_TABLE or DISPENSER on Fence/Wall post)
            if ((b.getType() == Material.FLETCHING_TABLE || b.getType() == Material.DISPENSER)
                    && (Tag.FENCES.isTagged(b.getRelative(BlockFace.DOWN).getType())
                    || Tag.WALLS.isTagged(b.getRelative(BlockFace.DOWN).getType()))) {
                boolean ironBolt = held.getType() == Material.IRON_INGOT && (realm.resources == null || realm.resources.identifySpecialty(held) == null);
                boolean arrowBundle = held.getType() == Material.ARROW && held.getAmount() >= 4;
                if (ironBolt || arrowBundle) {
                    e.setCancelled(true);
                    if (p.hasCooldown(Material.FLETCHING_TABLE)) return;
                    p.setCooldown(Material.FLETCHING_TABLE, 45);
                    held.setAmount(held.getAmount() - (ironBolt ? 1 : 4));
                    fireTorsionBallista(p, b, off);
                    return;
                }
            }

            // 5. Engine #3: Counterweight Trebuchet (GRINDSTONE on Fence)
            if (b.getType() == Material.GRINDSTONE && Tag.FENCES.isTagged(b.getRelative(BlockFace.DOWN).getType())) {
                if (held.getType() == Material.COBBLESTONE && held.getAmount() >= 4) {
                    e.setCancelled(true);
                    if (p.hasCooldown(Material.COBBLESTONE)) return;
                    p.setCooldown(Material.COBBLESTONE, 80);
                    held.setAmount(held.getAmount() - 4);
                    fireTrebuchetBoulder(p, b);
                    return;
                }
            }

            // 6. Engine #7a: Sapping Petard (Sneak near hostile gate holding 3x Saltpeter Flux)
            if (p.isSneaking() && realm.resources != null
                    && realm.resources.isSpecialty(held, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX)
                    && held.getAmount() >= 3) {
                Location nearGate = nearestHostileGate(b.getLocation(), p.getUniqueId().toString(), 4.0);
                if (nearGate != null) {
                    e.setCancelled(true);
                    plantSappingPetard(p, b, nearGate, held);
                    return;
                }
            }

            // 7. Engine #6: Mobile Siege Belfry (Holding Wainwright Kit near hostile wall)
            if (realm.resources != null && realm.resources.isSpecialty(held, RegionalResourceOverhaul.SpecialtyGood.WAINWRIGHT_KIT)
                    && e.getBlockFace() == BlockFace.UP && b.getType().isSolid()) {
                String wallOwner = findHostileTerritoryWithin(b, p.getUniqueId().toString());
                if (wallOwner != null) {
                    e.setCancelled(true);
                    erectMobileSiegeBelfry(p, b.getRelative(BlockFace.UP), held);
                    return;
                }
            }

            // 8. Engine #7b: Anti-Cavalry Iron Caltrops (Sneak + Right-Click ground with 4x non-coin IRON_NUGGET)
            if (p.isSneaking() && held.getType() == Material.IRON_NUGGET && held.getAmount() >= 4
                    && !held.isSimilar(TollCoin.SILVER.stack(1)) && e.getBlockFace() == BlockFace.UP && b.getType().isSolid()) {
                e.setCancelled(true);
                deployIronCaltrops(p, b.getRelative(BlockFace.UP), held);
                return;
            }

            // 9. Engine #1: Battering Ram
            if (Tag.LOGS.isTagged(b.getType())) {
                Location nearGate = nearestHostileGate(b.getLocation(), p.getUniqueId().toString(), 5.5);
                if (nearGate != null) {
                    e.setCancelled(true);
                    operateBatteringRam(p, b, nearGate);
                    return;
                }
            }

            // 10. Engine #2: Scaling Ladder & Halberd Push-off
            if (b.getType() == Material.LADDER && temporarySiegeLadders.contains(b)
                    && realm.armory != null && realm.armory.identify(held) == MedievalArmory.WeaponSpec.SWISS_HALBERD) {
                e.setCancelled(true);
                collapseScalingLadder(p, b);
                return;
            }

            if (held.getType() == Material.LADDER && held.getAmount() >= 4 && e.getBlockFace().getModY() == 0) {
                String wallOwner = s.owner(b.getX() >> 4, b.getZ() >> 4);
                if (wallOwner != null && realm.retinues != null
                        && realm.retinues.areAtActiveWar(p.getUniqueId().toString(), s.title(wallOwner).seal())) {
                    e.setCancelled(true);
                    erectScalingLadder(p, b, e.getBlockFace(), held);
                }
            }
        } catch (IllegalArgumentException | SQLException ex) {
            p.sendActionBar(Component.text(ex.getMessage(), NamedTextColor.RED));
        }
    }

    private Block findHorizontalBarrel(Block breech) {
        for (var face : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
            Block adj = breech.getRelative(face);
            if (Tag.ANVIL.isTagged(adj.getType()) || adj.getType() == Material.IRON_BLOCK) return adj;
        }
        return null;
    }

    private String findHostileTerritoryWithin(Block center, String attackerActor) throws SQLException {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                String owner = s.owner((center.getX() >> 4) + dx, (center.getZ() >> 4) + dz);
                if (owner != null && realm.retinues != null
                        && realm.retinues.areAtActiveWar(attackerActor, s.title(owner).seal())) {
                    return owner;
                }
            }
        }
        return null;
    }

    private void fireTorsionBallista(Player gunner, Block mount, ItemStack offHand) {
        boolean flax = realm.resources != null
                && realm.resources.isSpecialty(offHand, RegionalResourceOverhaul.SpecialtyGood.FLAX_CORDAGE);
        double speed = flax ? 4.1 : 3.2;
        Vector dir = gunner.getLocation().getDirection().clone().normalize().multiply(speed);
        Location muzzle = mount.getLocation().add(0.5, 1.25, 0.5).add(dir.clone().normalize().multiply(0.8));
        Arrow javelin = realm.world.spawnArrow(muzzle, dir, (float) speed, 0.5f);
        javelin.setShooter(gunner);
        javelin.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
        javelin.setPierceLevel(4);
        javelin.setCritical(true);
        javelin.getPersistentDataContainer().set(ballistaBoltKey, PersistentDataType.BYTE, (byte) (flax ? 2 : 1));
        realm.world.playSound(muzzle, Sound.ITEM_CROSSBOW_SHOOT, 1.35f, 0.55f);
        realm.world.spawnParticle(Particle.CRIT, muzzle, 16, 0.2, 0.2, 0.2, 0.15);
        gunner.sendActionBar(Component.text("◆ 扭力攻城床弩激射穿阵巨矢" + (flax ? "（亚麻强弦极速 +30%）" : "")
                + " · 可贯穿四敌并射落铁骑！", NamedTextColor.GOLD));
    }

    private void fireSiegeBombard(Player cannoneer, Block breech, Block barrel,
                                  ItemStack powderHand, ItemStack shotOffhand, boolean steelShot) {
        long now = System.currentTimeMillis();
        long coolUntil = bombardCoolUntilMs.getOrDefault(breech.getLocation(), 0L);
        if (coolUntil > now) {
            long sec = (coolUntil - now + 999) / 1000;
            cannoneer.sendActionBar(Component.text("轰城臼炮炮膛灼热（需湿刷退热冷却 " + sec + " 秒，强行装药恐致炸膛）！", NamedTextColor.RED));
            return;
        }
        bombardCoolUntilMs.put(breech.getLocation(), now + 20_000L);
        powderHand.setAmount(powderHand.getAmount() - 2);
        int shotConsume = steelShot ? 1 : 4;
        cannoneer.getInventory().setItemInOffHand(shotOffhand.getAmount() == shotConsume
                ? null : shotOffhand.asQuantity(shotOffhand.getAmount() - shotConsume));

        Vector barrelVec = barrel.getLocation().subtract(breech.getLocation()).toVector().setY(0).normalize();
        Vector aim = cannoneer.getLocation().getDirection().clone();
        Vector dir = barrelVec.multiply(0.65).add(aim.multiply(0.55)).normalize().multiply(2.15);
        dir.setY(Math.max(0.12, dir.getY()));

        Location muzzle = barrel.getLocation().add(0.5, 1.0, 0.5).add(dir.clone().normalize().multiply(0.8));
        realm.world.playSound(muzzle, Sound.ENTITY_GENERIC_EXPLODE, 2.0f, 0.55f);
        realm.world.spawnParticle(Particle.EXPLOSION, muzzle, 3, 0.25, 0.25, 0.25);
        realm.world.spawnParticle(Particle.CAMPFIRE_SIGNAL_SMOKE, muzzle, 26, 0.45, 0.35, 0.45, 0.03);

        final boolean isSteel = steelShot;
        realm.world.spawn(muzzle, FallingBlock.class, fb -> {
            fb.setBlockData((isSteel ? Material.IRON_BLOCK : Material.SMOOTH_BASALT).createBlockData());
            fb.setDropItem(false);
            fb.setHurtEntities(true);
            fb.setDamagePerBlock(isSteel ? 8.0f : 6.5f);
            fb.setMaxDamage(isSteel ? 56 : 44);
            fb.setVelocity(dir);
            fb.getPersistentDataContainer().set(bombardKey, PersistentDataType.STRING, cannoneer.getUniqueId().toString());
            if (isSteel) fb.getPersistentDataContainer().set(steelShotKey, PersistentDataType.BYTE, (byte) 1);
        });
        cannoneer.sendActionBar(Component.text("◆ 黑火药轰城臼炮怒吼开火！（发射"
                + (steelShot ? "【精锻钢实心炮弹 · 破门 185】" : "【玄武石弹 · 破门 145】") + "）", NamedTextColor.GOLD));
    }

    private void erectMobileSiegeBelfry(Player engineer, Block baseSpace, ItemStack wainwrightHand) {
        boolean usedScaffolding = engineer.getInventory().contains(Material.SCAFFOLDING, 5);
        boolean usedPlanks = !usedScaffolding && engineer.getInventory().contains(Material.OAK_PLANKS, 8);
        boolean usedSpruce = !usedScaffolding && !usedPlanks && engineer.getInventory().contains(Material.SPRUCE_PLANKS, 8);
        require(usedScaffolding || usedPlanks || usedSpruce,
                "架设【移动攻城塔楼】除主手【铁箍辎重车架 ×1】外，背包须备【脚手架 ×5】或【橡木/云杉木板 ×8】！");

        var placed = new ArrayList<Block>();
        BlockFace facing = engineer.getFacing();
        for (int dy = 0; dy < 5; dy++) {
            Block core = baseSpace.getRelative(0, dy, 0);
            if (!core.isEmpty()) break;
            core.setType(Material.SCAFFOLDING, false);
            placed.add(core);
            // Front armored timber mantlet facing the enemy wall!
            Block front = core.getRelative(facing);
            if (dy >= 1 && dy <= 3 && front.isEmpty()) {
                front.setType(Material.SPRUCE_PLANKS, false);
                placed.add(front);
            }
            if (dy == 4 && front.isEmpty()) {
                front.setType(Material.SPRUCE_SLAB, false); // Boarding gangplank!
                placed.add(front);
            }
        }
        require(placed.size() >= 3, "塔基上方空间受阻，无法立起五格高移动攻城塔楼");

        wainwrightHand.subtract();
        if (usedScaffolding) engineer.getInventory().removeItem(new ItemStack(Material.SCAFFOLDING, 5));
        else if (usedPlanks) engineer.getInventory().removeItem(new ItemStack(Material.OAK_PLANKS, 8));
        else engineer.getInventory().removeItem(new ItemStack(Material.SPRUCE_PLANKS, 8));

        BelfryTower tower = new BelfryTower(baseSpace.getLocation().add(0.5, 0.0, 0.5), placed, System.currentTimeMillis() + 360_000L);
        activeBelfries.add(tower);
        realm.world.playSound(baseSpace.getLocation(), Sound.BLOCK_WOOD_PLACE, 1.4f, 0.75f);
        Bukkit.broadcast(Component.text("◆ 攻城巨械：" + engineer.getName() + " 在城垣下推起五层装甲【移动攻城塔楼】（塔内攀登士卒受箭伤 -70%，守军须以火弹或沸油焚毁）！", NamedTextColor.GOLD));

        Bukkit.getScheduler().runTaskLater(realm.plugin, () -> dismantleBelfry(tower), 20L * 360);
    }

    private void dismantleBelfry(BelfryTower tower) {
        activeBelfries.remove(tower);
        for (Block b : tower.placedBlocks()) {
            if (b.getType() == Material.SCAFFOLDING || b.getType() == Material.SPRUCE_PLANKS || b.getType() == Material.SPRUCE_SLAB) {
                b.setType(Material.AIR);
            }
        }
    }

    private void plantSappingPetard(Player sapper, Block clickedBlock, Location gateLoc, ItemStack saltpeterHand) throws SQLException {
        Gate g = gateAtBlock(gateLoc.getBlock());
        require(g != null && g.hp() > 0, "目标城门已破");
        require(!activePetards.containsKey(clickedBlock.getLocation()), "此处已埋设正在燃芯的爆破药箱！");

        saltpeterHand.setAmount(saltpeterHand.getAmount() - 3);
        Location fuseLoc = clickedBlock.getLocation().add(0.5, 1.0, 0.5);
        realm.world.playSound(fuseLoc, Sound.ENTITY_TNT_PRIMED, 1.5f, 0.9f);
        realm.world.spawnParticle(Particle.LARGE_SMOKE, fuseLoc, 24, 0.3, 0.3, 0.3, 0.02);
        Bukkit.broadcast(Component.text("◆ 坑道爆破警报：攻城工兵在 " + s.title(g.polity()).name() + " 城门 #" + g.id()
                + " 下点燃了【黑火药爆破药箱】（6 秒后起爆！守军持水桶或潜行右键药位可紧急灭芯）！", NamedTextColor.RED));

        String attackerId = sapper.getUniqueId().toString();
        BukkitTask task = Bukkit.getScheduler().runTaskLater(realm.plugin, () -> {
            if (activePetards.remove(clickedBlock.getLocation()) == null) return;
            try {
                Gate current = gate(g.id());
                realm.world.playSound(fuseLoc, Sound.ENTITY_GENERIC_EXPLODE, 2.0f, 0.7f);
                realm.world.spawnParticle(Particle.EXPLOSION_EMITTER, fuseLoc, 2, 0.3, 0.3, 0.3);
                if (current.hp() > 0) {
                    applyGateDamage(current, petardGateDamage(current.ironGrade()));
                }
                if (realm.campaigns != null) {
                    realm.campaigns.inflictDevastation(clickedBlock.getX() >> 4, clickedBlock.getZ() >> 4, 10);
                }
                for (LivingEntity near : realm.world.getNearbyLivingEntities(fuseLoc, 3.5)) {
                    if (!near.getUniqueId().toString().equals(attackerId)) {
                        near.damage(12.0);
                    }
                }
            } catch (SQLException ignored) { }
        }, 120L);
        activePetards.put(clickedBlock.getLocation(), new ActivePetard(g.id(), attackerId, clickedBlock, task));
    }

    private void deployIronCaltrops(Player defender, Block groundSpace, ItemStack nuggets) {
        nuggets.setAmount(nuggets.getAmount() - 4);
        long key = (((long) (groundSpace.getX() >> 1)) << 32) | ((groundSpace.getZ() >> 1) & 0xFFFFFFFFL);
        caltropCells.put(key, new CaltropField(defender.getUniqueId().toString(), System.currentTimeMillis() + 600_000L));
        realm.world.playSound(groundSpace.getLocation(), Sound.BLOCK_CHAIN_PLACE, 1.1f, 1.2f);
        realm.world.spawnParticle(Particle.CRIT, groundSpace.getLocation().add(0.5, 0.2, 0.5), 18, 0.8, 0.1, 0.8, 0.02);
        defender.sendActionBar(Component.text("◆ 布设守城【铁蒺藜阵】（方圆2×2格维持10分钟；亦可立「木栅栏+滴水石锥」构筑永久反骑拒马鹿砦）！", NamedTextColor.AQUA));
    }

    /** Checks if an enemy warhorse hits either scattered Iron Caltrops or a physical Pointed-Dripstone/Fence Chevaux-de-frise! */
    public void checkCavalryBarricadeHazard(AbstractHorse horse, String riderCommander) {
        long now = System.currentTimeMillis();
        if (horseHazardImmunityUntil.getOrDefault(horse.getUniqueId(), 0L) > now) return;
        Location loc = horse.getLocation();
        Block feet = loc.getBlock();

        boolean hitBarricade = false;
        // 1. Physical Chevaux-de-frise (Pointed Dripstone adjacent to Fence, or Sweet Berry / Cobweb stake)
        if (feet.getType() == Material.POINTED_DRIPSTONE) {
            hitBarricade = true;
        } else {
            for (var face : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
                Block adj = feet.getRelative(face);
                if (adj.getType() == Material.POINTED_DRIPSTONE && Tag.FENCES.isTagged(adj.getRelative(BlockFace.DOWN).getType())) {
                    hitBarricade = true;
                    break;
                }
            }
        }
        // 2. Scattered Iron Caltrops cell
        if (!hitBarricade) {
            long cellKey = (((long) (loc.getBlockX() >> 1)) << 32) | ((loc.getBlockZ() >> 1) & 0xFFFFFFFFL);
            CaltropField field = caltropCells.get(cellKey);
            if (field != null) {
                if (field.expiresAtMs() < now) {
                    caltropCells.remove(cellKey);
                } else if (riderCommander == null || !riderCommander.equals(field.defenderOwner())) {
                    if (realm.retinues == null || riderCommander == null
                            || realm.retinues.areAtActiveWar(riderCommander, field.defenderOwner())) {
                        hitBarricade = true;
                    }
                }
            }
        }

        if (hitBarricade) {
            horseHazardImmunityUntil.put(horse.getUniqueId(), now + 4500L);
            boolean fast = horse.getVelocity().clone().setY(0).length() >= 0.14;
            horse.setVelocity(new Vector(0, 0, 0));
            horse.damage(10.0);
            horse.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 1, false, true, true));
            realm.world.playSound(loc, Sound.ENTITY_HORSE_HURT, 1.1f, 0.9f);
            realm.world.spawnParticle(Particle.CRIT, loc.clone().add(0, 0.5, 0), 16, 0.4, 0.2, 0.4, 0.1);
            if (fast && !horse.getPassengers().isEmpty()) {
                Entity rider = horse.getPassengers().getFirst();
                horse.removePassenger(rider);
                if (rider instanceof Player rp) {
                    rp.sendActionBar(Component.text("战马踏中守军铁蒺藜/拒马鹿砦，吃痛掀翻骑手！", NamedTextColor.RED));
                }
            }
        }
    }

    private void tickMountedPlayerBarricades() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getWorld() == realm.world && p.getVehicle() instanceof AbstractHorse horse) {
                checkCavalryBarricadeHazard(horse, p.getUniqueId().toString());
            }
        }
    }

    private void pourBoilingCauldron(Player defender, Block cauldron, Location dropOrigin, boolean boilingPitch) {
        if (cauldron.getType() == Material.WATER_CAULDRON && cauldron.getBlockData() instanceof Levelled lvl) {
            if (lvl.getLevel() <= 1) cauldron.setType(Material.CAULDRON);
            else { lvl.setLevel(lvl.getLevel() - 1); cauldron.setBlockData(lvl); }
        }
        realm.world.playSound(cauldron.getLocation(), Sound.ITEM_BUCKET_EMPTY_LAVA, 1.2f, 0.9f);
        int hitCount = 0;
        for (int dy = 0; dy >= -8; dy--) {
            Location cascade = dropOrigin.clone().add(0, dy, 0);
            realm.world.spawnParticle(boilingPitch ? Particle.LAVA : Particle.CLOUD, cascade, 10, 0.6, 0.3, 0.6, 0.03);
            if (boilingPitch) {
                // Boiling pitch burns down nearby enemy Mobile Siege Belfries!
                for (BelfryTower t : new ArrayList<>(activeBelfries)) {
                    if (t.base().distanceSquared(cascade) <= 12.0) {
                        dismantleBelfry(t);
                        Bukkit.broadcast(Component.text("◆ 烈火焚塔：守军倾泻滚油火釜，将城下敌军【移动攻城塔楼】焚毁坍塌！", NamedTextColor.RED));
                    }
                }
            }
            for (LivingEntity target : realm.world.getNearbyLivingEntities(cascade, 1.8)) {
                if (target == defender) continue;
                target.damage(boilingPitch ? 11.0 : 7.0, defender);
                if (boilingPitch) target.setFireTicks(80);
                hitCount++;
            }
            if (!cascade.getBlock().isPassable()) break;
        }
        defender.sendActionBar(Component.text("倾泻城头" + (boilingPitch ? "滚油火釜" : "沸水热汤") + " · 灼伤城下敌卒 " + hitCount + " 名！"));
    }

    private void operateBatteringRam(Player pusher, Block ramLog, Location gateLoc) throws SQLException {
        Gate g = gateAtBlock(gateLoc.getBlock());
        if (g == null || g.hp() <= 0) return;
        long now = realm.world.getGameTime();
        RamState state = activeRams.get(ramLog.getLocation());
        Set<UUID> crew = state == null || (now - state.lastPushTick() > 60) ? new HashSet<>() : new HashSet<>(state.recentPushers());
        crew.add(pusher.getUniqueId());
        if (state != null && now - state.lastPushTick() < 25) {
            activeRams.put(ramLog.getLocation(), new RamState(g.id(), ramLog.getLocation(), state.lastPushTick(), crew));
            pusher.sendActionBar(Component.text("合力蓄势推槌中（当前协力 " + crew.size() + " 人）…"));
            return;
        }
        activeRams.put(ramLog.getLocation(), new RamState(g.id(), ramLog.getLocation(), now, crew));
        int dmg = ramImpactDamage(crew.size(), g.ironGrade());
        pusher.swingMainHand();
        applyGateDamage(g, dmg);
        int left = Math.max(0, g.hp() - dmg);
        for (Player nearby : realm.world.getNearbyPlayers(ramLog.getLocation(), 12)) {
            nearby.sendActionBar(Component.text("◆ 攻城槌重撞城门！（" + crew.size() + " 人合力 · 破拆 -" + dmg + " · 城门余耐 " + left + "/" + g.maxHp() + "）", NamedTextColor.GOLD));
        }
    }

    private void erectScalingLadder(Player attacker, Block wallBase, BlockFace face, ItemStack ladderStack) {
        var placed = new ArrayList<Block>();
        for (int dy = 0; dy < 4; dy++) {
            Block space = wallBase.getRelative(0, dy, 0).getRelative(face);
            Block backing = wallBase.getRelative(0, dy, 0);
            if (!space.isEmpty() || !backing.getType().isSolid()) break;
            var data = (org.bukkit.block.data.type.Ladder) Material.LADDER.createBlockData();
            data.setFacing(face);
            space.setBlockData(data);
            temporarySiegeLadders.add(space);
            placed.add(space);
        }
        if (placed.isEmpty()) {
            attacker.sendActionBar(Component.text("墙面受阻，无法架设攀城云梯"));
            return;
        }
        ladderStack.setAmount(ladderStack.getAmount() - placed.size());
        realm.world.playSound(wallBase.getLocation(), Sound.BLOCK_LADDER_PLACE, 1.1f, 0.85f);
        attacker.sendActionBar(Component.text("架起攀城云梯（高 " + placed.size() + " 格）！守军可执瑞士长戟自城头推翻云梯！"));
        Bukkit.getScheduler().runTaskLater(realm.plugin, () -> {
            for (Block rung : placed) {
                if (temporarySiegeLadders.remove(rung) && rung.getType() == Material.LADDER) {
                    rung.setType(Material.AIR);
                }
            }
        }, 20L * 300);
    }

    private void collapseScalingLadder(Player defender, Block clickedRung) {
        int removed = 0;
        for (int dy = -4; dy <= 4; dy++) {
            Block rung = clickedRung.getRelative(0, dy, 0);
            if (temporarySiegeLadders.remove(rung) && rung.getType() == Material.LADDER) {
                rung.setType(Material.AIR);
                removed++;
            }
        }
        defender.swingMainHand();
        realm.world.playSound(clickedRung.getLocation(), Sound.ENTITY_ZOMBIE_BREAK_WOODEN_DOOR, 1.0f, 1.15f);
        defender.sendActionBar(Component.text("长戟叉杆发力 · 推翻城下攀城云梯（拆毁 " + removed + " 级）！"));
    }

    private void fireTrebuchetBoulder(Player crewman, Block axle) {
        ItemStack off = crewman.getInventory().getItemInOffHand();
        boolean flaxBoost = realm.resources != null
                && realm.resources.isSpecialty(off, RegionalResourceOverhaul.SpecialtyGood.FLAX_CORDAGE);
        boolean pitchFire = realm.resources != null
                && realm.resources.isSpecialty(off, RegionalResourceOverhaul.SpecialtyGood.PINE_PITCH);
        if (pitchFire) {
            crewman.getInventory().setItemInOffHand(off.getAmount() == 1 ? null : off.asQuantity(off.getAmount() - 1));
        }
        double speedMult = flaxBoost ? 1.82 : 1.45;
        Vector dir = crewman.getLocation().getDirection().clone();
        dir.setY(Math.max(0.42, dir.getY() + 0.35)).normalize().multiply(speedMult);
        Location launch = axle.getLocation().add(0.5, 1.6, 0.5);
        final boolean firePot = pitchFire;
        realm.world.spawn(launch, FallingBlock.class, fb -> {
            fb.setBlockData((firePot ? Material.MAGMA_BLOCK : Material.COBBLESTONE).createBlockData());
            fb.setDropItem(false);
            fb.setHurtEntities(true);
            fb.setDamagePerBlock(firePot ? 5.5f : 4.0f);
            fb.setMaxDamage(firePot ? 36 : 28);
            fb.setVelocity(dir);
            fb.getPersistentDataContainer().set(boulderKey, PersistentDataType.STRING, crewman.getUniqueId().toString());
            if (firePot) fb.getPersistentDataContainer().set(incendiaryKey, PersistentDataType.BYTE, (byte) 1);
        });
        realm.world.playSound(launch, Sound.ENTITY_WITHER_SHOOT, 0.9f, 0.6f);
        realm.world.spawnParticle(firePot ? Particle.LAVA : Particle.CLOUD, launch, 16, 0.3, 0.3, 0.3, 0.05);
        crewman.sendActionBar(Component.text("配重投石机呼啸抛射"
                + (firePot ? "【松脂沥青火弹】" : (flaxBoost ? "【亚麻强索远射石弹（射程 +25%）】" : "圆石弹")) + "！"));
    }

    @EventHandler(ignoreCancelled = true)
    public void onSiegeProjectileImpact(EntityChangeBlockEvent e) {
        if (realm == null || !(e.getEntity() instanceof FallingBlock fb)) return;
        String trebShooter = fb.getPersistentDataContainer().get(boulderKey, PersistentDataType.STRING);
        String bombardShooter = fb.getPersistentDataContainer().get(bombardKey, PersistentDataType.STRING);
        if (trebShooter == null && bombardShooter == null) return;

        e.setCancelled(true);
        Location hit = fb.getLocation();
        boolean isBombard = bombardShooter != null;
        String shooter = isBombard ? bombardShooter : trebShooter;
        boolean firePot = fb.getPersistentDataContainer().has(incendiaryKey, PersistentDataType.BYTE);
        boolean steelShot = fb.getPersistentDataContainer().has(steelShotKey, PersistentDataType.BYTE);
        fb.remove();

        realm.world.playSound(hit, Sound.ENTITY_GENERIC_EXPLODE, isBombard ? 1.8f : 1.1f, isBombard ? 0.65f : 0.85f);
        realm.world.spawnParticle(firePot ? Particle.LAVA : Particle.EXPLOSION, hit, firePot ? 24 : 5, 0.6, 0.4, 0.6);

        if (firePot) {
            for (BelfryTower t : new ArrayList<>(activeBelfries)) {
                if (t.base().distanceSquared(hit) <= 14.0) {
                    dismantleBelfry(t);
                    Bukkit.broadcast(Component.text("◆ 火弹焚塔：松脂沥青火弹命中【移动攻城塔楼】，木塔燃毁倒塌！", NamedTextColor.GOLD));
                }
            }
        }
        if (realm.campaigns != null) {
            try {
                int dev = isBombard ? 12 : (firePot ? 8 : 4);
                realm.campaigns.inflictDevastation(hit.getBlockX() >> 4, hit.getBlockZ() >> 4, dev);
            } catch (SQLException ignored) { }
        }
        for (int dx = -2; dx <= 2; dx++) for (int dy = -2; dy <= 2; dy++) for (int dz = -2; dz <= 2; dz++) {
            Block near = hit.getBlock().getRelative(dx, dy, dz);
            try {
                Gate g = gateAtBlock(near);
                if (g != null && g.hp() > 0) {
                    String defSeal = s.title(g.polity()).seal();
                    if (realm.retinues == null || realm.retinues.areAtActiveWar(shooter, defSeal)) {
                        int gateDmg = isBombard ? bombardGateDamage(steelShot, g.ironGrade()) : (firePot ? 95 : 65);
                        applyGateDamage(g, gateDmg);
                    }
                    return;
                }
            } catch (SQLException ignored) { }
        }
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        if (a.length == 2 && a[1].equals("gate")) {
            registerPortcullis(p);
        }
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("立体城防与七大物理攻城/反骑器械（全实地多方块交互，直通领土战役 3×3 要塞控制区 ZOC）："));
        body.add(text("1. 城垣与要塞：铁栅门(+35城防) + 海贝灰浆石墙(+36城防) ≥40 即激活 3×3 ZOC；垛口受箭 -60%，城头营火沸油釜可灼敌并焚毁敌军攻城塔！"));
        body.add(text("2. 传统三器：敌门旁合推原木「攻城槌」；贴敌墙架 4 级「攀城云梯」（守军长戟可推翻）；木桩砂轮抛射「配重投石机」（副手亚麻弦索远射，松脂沥青发火弹）。"));
        body.add(text("3. 重型新四器：\n"
                + "  · 【扭力攻城床弩】：栅栏/石墙上架制箭台或发射器，持铁锭×1(或箭×4)平射穿阵巨矢（贯4敌+射落敌骑）；\n"
                + "  · 【黑火药轰城臼炮】：高炉炮尾紧邻横向铁砧/铁块炮管，主手助熔硝石×2 + 副手精锻钢×1(或圆石×4)轰门（高达 185 破拆，20秒退热）；\n"
                + "  · 【移动攻城塔楼】：战区墙下主手持铁箍辎重车架×1(背包备脚手架×5或木板×8)推起五层装甲塔（塔内攀爬箭伤 -70%）；\n"
                + "  · 【坑道爆破药箱 & 铁蒺藜拒马】：敌门下潜行持助熔硝石×3埋雷（6秒起爆160破门，守军水桶/潜行可拆芯）；守军潜行持普通铁粒×4撒铁蒺藜或立「木栅+滴水石锥」废止敌骑冲锋！"));
        buttons.add(command("登记眼前城门绞盘", "realm siege gate"));
        buttons.add(command("领土战役与要塞控制区", "realm war"));
        buttons.add(command("九大兵种连队与军团", "realm retinue"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "筑城特权、要塞 ZOC 与七大攻城器械", body, List.of(), buttons, 2);
    }
}
