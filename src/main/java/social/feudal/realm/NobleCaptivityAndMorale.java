package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * CK3 x Mount & Blade Battlefield Noble Captivity, Physical Iron-Bar Castle Dungeons,
 * Silver/Wechselbrief Ransom vs Strong-Hook Release, and 9-Class Cohort Battlefield Morale & Routing.
 */
public final class NobleCaptivityAndMorale implements Listener {
    public static final long MAX_CAPTIVITY_SECONDS = 900L; // 15 real minutes auto-parole cap against griefing
    public static final int ROUTING_MORALE_THRESHOLD = 25;
    public static final int RALLY_MORALE_THRESHOLD = 35;

    public enum MoraleShock {
        ALLY_FALLEN(-7, "同袍阵亡"),
        CAVALRY_LANCE_CHARGE(-12, "重骑铁蹄冲锋震慑"),
        BLACK_POWDER_VOLLEY(-14, "黑火药火铳轰鸣惊骇"),
        GATE_SHATTERED(-18, "要塞城门崩塌"),
        COMMANDER_CAPTURED(-35, "主将坠马被擒"),
        WARHORN_RALLY(+24, "吹响指挥军号重整军心"),
        MEDIC_SALVE_HEAL(+6, "随军医侣战地救治"),
        ROYAL_WORKSHOP_AURA(+10, "皇家特许巨坊军工鼓舞");

        public final int delta;
        public final String label;
        MoraleShock(int delta, String label) {
            this.delta = delta;
            this.label = label;
        }
    }

    public record DungeonAudit(boolean valid, int ironBars, int masonry, boolean hasDoorOrChain, String diagnostic) {}

    public record CaptiveRecord(int id, int warId, String captorPolity, String captorActor,
                                String captiveActor, String captiveTitle, int ransomSilver,
                                long capturedEpoch, long paroleEpoch, String state) {}

    private final RealmStore s;
    private final RealmService realm;
    private final Map<String, Integer> commanderMorale = new HashMap<>();

    public NobleCaptivityAndMorale(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        initTables();
        if (realm != null && realm.plugin != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    private void initTables() throws SQLException {
        s.update("""
            CREATE TABLE IF NOT EXISTS castle_dungeon(
              polity TEXT PRIMARY KEY,
              owner TEXT NOT NULL,
              x INTEGER NOT NULL,
              y INTEGER NOT NULL,
              z INTEGER NOT NULL)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS noble_captive(
              id INTEGER PRIMARY KEY,
              war_id INTEGER NOT NULL,
              captor_polity TEXT NOT NULL,
              captor_actor TEXT NOT NULL,
              captive_actor TEXT NOT NULL,
              captive_title TEXT NOT NULL,
              ransom_silver INTEGER NOT NULL,
              captured_epoch INTEGER NOT NULL,
              parole_epoch INTEGER NOT NULL,
              state TEXT NOT NULL)""");
    }

    // =========================================================================
    // PART 1: COHORT BATTLEFIELD MORALE (0-100) & ROUTING
    // =========================================================================
    public int cohortMorale(String commanderActor) {
        return commanderMorale.getOrDefault(commanderActor, 82);
    }

    public void resetCohortMorale(String commanderActor, boolean hasRoyalWorkshopAura) {
        commanderMorale.put(commanderActor, hasRoyalWorkshopAura ? 92 : 82);
    }

    public int applyMoraleShock(String commanderActor, MoraleShock shock) {
        int cur = cohortMorale(commanderActor);
        int next = Math.max(0, Math.min(100, cur + shock.delta));
        commanderMorale.put(commanderActor, next);
        return next;
    }

    public boolean isCohortRouting(String commanderActor) {
        return cohortMorale(commanderActor) < ROUTING_MORALE_THRESHOLD;
    }

    /** Routing troops take +35% pursuit damage and deal -50% feeble counter-damage until rallied! */
    public double moraleCombatMultiplier(String attackerCommander, String defenderCommander) {
        double mult = 1.0;
        if (isCohortRouting(attackerCommander)) mult *= 0.50;
        if (isCohortRouting(defenderCommander)) mult *= 1.35;
        return mult;
    }

    // =========================================================================
    // PART 2: PHYSICAL CASTLE DUNGEON & NOBLE BATTLEFIELD CAPTURE
    // =========================================================================
    public static DungeonAudit auditDungeonCell(Block centerFloor) {
        if (centerFloor == null) return new DungeonAudit(false, 0, 0, false, "请站在拟登记的铁栅地牢囚室内");
        int bars = 0, masonry = 0;
        boolean doorOrChain = false;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -1; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    Material m = centerFloor.getRelative(dx, dy, dz).getType();
                    if (m == Material.AIR || m == Material.CAVE_AIR || m == Material.VOID_AIR) continue;
                    if (m == Material.IRON_BARS) bars++;
                    if (m == Material.IRON_DOOR || m == Material.IRON_TRAPDOOR || m.name().equals("CHAIN")) doorOrChain = true;
                    String n = m.name();
                    if (n.contains("STONE_BRICK") || n.contains("DEEPSLATE_BRICK") || m == Material.COBBLESTONE || m == Material.MOSSY_COBBLESTONE) {
                        masonry++;
                    }
                }
            }
        }
        boolean ok = bars >= 6 && masonry >= 16 && doorOrChain;
        String msg = ok ? "城堡铁栅地牢查验通过"
                : String.format("地牢结构不足（7×5×7内须含铁栅栏≥6[%d]、石砖牢墙≥16[%d]及铁门/铁链）", bars, masonry);
        return new DungeonAudit(ok, bars, masonry, doorOrChain, msg);
    }

    public void registerDungeon(String actor, String polity, int x, int y, int z) throws SQLException {
        require(actor.equals(s.title(polity).seal()), "须由本领持印君主登记城堡地牢");
        s.update("INSERT OR REPLACE INTO castle_dungeon(polity,owner,x,y,z) VALUES(?,?,?,?,?)",
                polity, actor, x, y, z);
    }

    public CaptiveRecord activeCaptivityOf(String captiveActor, long nowEpoch) throws SQLException {
        // Auto-parole expired captives first
        s.update("UPDATE noble_captive SET state='刑满假释' WHERE state='在押' AND parole_epoch <= ?", nowEpoch);
        try (var q = s.sql("""
                SELECT id,war_id,captor_polity,captor_actor,captive_actor,captive_title,
                       ransom_silver,captured_epoch,parole_epoch,state
                FROM noble_captive WHERE captive_actor=? AND state='在押' ORDER BY id DESC LIMIT 1""", captiveActor);
             var r = q.executeQuery()) {
            if (!r.next()) return null;
            return new CaptiveRecord(r.getInt(1), r.getInt(2), r.getString(3), r.getString(4),
                    r.getString(5), r.getString(6), r.getInt(7), r.getLong(8), r.getLong(9), r.getString(10));
        }
    }

    public int captureNobleInBattle(int warId, String captorPolity, String captorActor,
                                    String captiveActor, String captiveTitle, int defaultRansomSilver,
                                    long nowEpoch) throws SQLException {
        require(!captorActor.equals(captiveActor), "不可俘虏自身");
        if (activeCaptivityOf(captiveActor, nowEpoch) != null) {
            return activeCaptivityOf(captiveActor, nowEpoch).id();
        }
        int ransom = Math.max(24, defaultRansomSilver);
        long parole = nowEpoch + MAX_CAPTIVITY_SECONDS;
        s.update("""
            INSERT INTO noble_captive(war_id,captor_polity,captor_actor,captive_actor,captive_title,
                                      ransom_silver,captured_epoch,parole_epoch,state)
            VALUES(?,?,?,?,?,?,?,?, '在押')""",
                warId, captorPolity, captorActor, captiveActor, captiveTitle, ransom, nowEpoch, parole);
        int capId = s.number("SELECT last_insert_rowid()");

        // Inflict commander capture morale collapse (-35) on captive's retinue cohort!
        applyMoraleShock(captiveActor, MoraleShock.COMMANDER_CAPTURED);

        // Award Warscore (+35 if enemy sovereign ruler, +15 if vassal baron/knight)
        var titleObj = s.title(captiveTitle);
        boolean isSovereign = titleObj.parent() == null || "crown".equals(titleObj.parent());
        int wsGain = isSovereign ? 35 : 15;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='campaign_war'") != null) {
            String warAttacker = s.value("SELECT attacker FROM campaign_war WHERE id=?", warId);
            int signedDelta = captorPolity.equals(warAttacker) ? wsGain : -wsGain;
            s.update("UPDATE campaign_war SET warscore = max(-100, min(100, warscore + ?)) WHERE id=?", signedDelta, warId);
        }
        return capId;
    }

    public void ransomWithSilver(int captiveId, String payerActor, int paidSilver) throws SQLException {
        int needed = s.number("SELECT ransom_silver FROM noble_captive WHERE id=? AND state='在押'", captiveId);
        require(needed > 0, "该贵族不在押或已获释");
        require(paidSilver >= needed, "赎金不足，需足额支付 " + needed + " 枚银币（或等额承兑汇票）");
        s.update("UPDATE noble_captive SET state='已付赎金获释' WHERE id=?", captiveId);
    }

    public int releaseForStrongHook(int captiveId, String captorActor, FeudalContracts contracts) throws SQLException {
        String dbCaptor = s.value("SELECT captor_actor FROM noble_captive WHERE id=? AND state='在押'", captiveId);
        String captive = s.value("SELECT captive_actor FROM noble_captive WHERE id=? AND state='在押'", captiveId);
        require(dbCaptor != null && captive != null, "该战俘记录不存在或已结案");
        require(captorActor.equals(dbCaptor), "仅主俘领主可准许立誓换取强把柄");
        int hookId = contracts.grantHook(captorActor, captive, true, "地牢释囚效忠强把柄 (#" + captiveId + ")");
        s.update("UPDATE noble_captive SET state='立下强把柄获释' WHERE id=?", captiveId);
        return hookId;
    }

    /** Intercepts lethal battlefield damage on enemy titled nobles and escorts them to the Castle Dungeon! */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLethalNobleBattleBlow(EntityDamageByEntityEvent e) {
        if (realm == null || !(e.getEntity() instanceof Player victim)) return;
        if (victim.getWorld() != realm.world) return;
        if (victim.getHealth() - e.getFinalDamage() > 0.0) return;

        String victimId = victim.getUniqueId().toString();
        String attackerCommander = null;
        if (e.getDamager() instanceof Player atkP) {
            attackerCommander = atkP.getUniqueId().toString();
        } else if (realm.retinues != null) {
            attackerCommander = realm.retinues.commanderOfEntity(e.getDamager());
        }
        if (attackerCommander == null || attackerCommander.equals(victimId)) return;

        try {
            if (realm.retinues == null || !realm.retinues.areAtActiveWar(attackerCommander, victimId)) return;
            String victimTitle = s.value("SELECT id FROM title WHERE seal=? ORDER BY parent NULLS FIRST LIMIT 1", victimId);
            String captorTitle = s.value("SELECT id FROM title WHERE seal=? ORDER BY parent NULLS FIRST LIMIT 1", attackerCommander);
            if (victimTitle == null || captorTitle == null) return;

            String captorPolity = s.politics.nation(captorTitle) == null ? captorTitle : s.politics.nation(captorTitle);
            String victimPolity = s.politics.nation(victimTitle) == null ? victimTitle : s.politics.nation(victimTitle);
            int warId = realm.campaigns != null ? realm.campaigns.findActiveWarBetween(captorPolity, victimPolity) : 0;
            if (warId <= 0) return;

            // Intercept vanilla death & respawn! Capture alive!
            e.setCancelled(true);
            var mh = victim.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            victim.setHealth(Math.min(mh != null ? mh.getValue() : 20.0, 6.0));
            victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 120, 2));
            victim.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 60, 0));

            int heerschild = Charters.heerschild(s.title(victimTitle).rank());
            int autoRansom = Math.max(48, (8 - heerschild) * 60);
            captureNobleInBattle(warId, captorPolity, attackerCommander, victimId, victimTitle, autoRansom, Instant.now().getEpochSecond());

            // Teleport to captor's Castle Dungeon if registered, else polity capital seat!
            Integer dx = null, dy = null, dz = null;
            try (var q = s.sql("SELECT x,y,z FROM castle_dungeon WHERE polity=?", captorPolity); var r = q.executeQuery()) {
                if (r.next()) { dx = r.getInt(1); dy = r.getInt(2); dz = r.getInt(3); }
            }
            if (dx != null) {
                victim.teleport(new Location(realm.world, dx + 0.5, dy, dz + 0.5));
            } else {
                var capSeat = s.title(captorPolity);
                Location seatLoc = realm.world.getHighestBlockAt(capSeat.x() * 16 + 8, capSeat.z() * 16 + 8).getLocation().add(0.5, 1.0, 0.5);
                victim.teleport(seatLoc);
            }

            Bukkit.broadcast(Component.text("◆ 战俘捷报：【" + s.title(victimTitle).name() + "】持印贵族 "
                    + victim.getName() + " 在战阵中重伤坠马被【" + s.title(captorPolity).name()
                    + "】生擒押入铁栅地牢！（敌军连队士气大溃 -35，赎金定额 " + autoRansom + " 银）", NamedTextColor.GOLD));
        } catch (SQLException ignored) { }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCaptiveEscapeAttempt(PlayerMoveEvent e) {
        if (realm == null || e.getTo() == null || e.getPlayer().getWorld() != realm.world) return;
        if (e.getFrom().getBlockX() == e.getTo().getBlockX() && e.getFrom().getBlockZ() == e.getTo().getBlockZ()) return;
        Player p = e.getPlayer();
        try {
            CaptiveRecord rec = activeCaptivityOf(p.getUniqueId().toString(), Instant.now().getEpochSecond());
            if (rec == null) return;
            try (var q = s.sql("SELECT x,y,z FROM castle_dungeon WHERE polity=?", rec.captorPolity()); var r = q.executeQuery()) {
                if (r.next()) {
                    int dx = r.getInt(1), dy = r.getInt(2), dz = r.getInt(3);
                    if (Math.abs(e.getTo().getBlockX() - dx) > 3 || Math.abs(e.getTo().getBlockZ() - dz) > 3) {
                        e.setTo(new Location(realm.world, dx + 0.5, dy, dz + 0.5, e.getTo().getYaw(), e.getTo().getPitch()));
                        long remSec = Math.max(0L, rec.paroleEpoch() - Instant.now().getEpochSecond());
                        p.sendActionBar(Component.text("身陷【" + s.title(rec.captorPolity()).name()
                                + "】铁栅地牢！需缴纳赎金 " + rec.ransomSilver() + " 银、立下把柄誓书，或待 "
                                + remSec + " 秒后自动假释 (/realm ransom)", NamedTextColor.RED));
                    }
                }
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCaptiveTeleportBlock(PlayerTeleportEvent e) {
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN) return;
        try {
            if (activeCaptivityOf(e.getPlayer().getUniqueId().toString(), Instant.now().getEpochSecond()) != null) {
                e.setCancelled(true);
            }
        } catch (SQLException ignored) { }
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        if (a.length >= 2 && a[1].equalsIgnoreCase("dungeon")) {
            int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
            String owner = s.owner(cx, cz);
            require(owner != null, "请站在本邦城堡地牢内登记");
            String polity = s.politics.nation(owner) == null ? owner : s.politics.nation(owner);
            DungeonAudit audit = auditDungeonCell(p.getLocation().getBlock());
            require(audit.valid(), audit.diagnostic());
            registerDungeon(actor, polity, p.getLocation().getBlockX(), p.getLocation().getBlockY(), p.getLocation().getBlockZ());
            p.sendMessage(Component.text("◆ 已登记【" + s.title(polity).name() + " · 城堡铁栅地牢】！战时生擒敌邦贵族将自动押解至此。", NamedTextColor.GOLD));
            return;
        }
        if (a.length >= 3 && a[1].equalsIgnoreCase("hookrelease")) {
            int capId = Integer.parseInt(a[2]);
            releaseForStrongHook(capId, actor, realm.contracts);
            p.sendMessage(Component.text("◆ 已准许在押贵族 #" + capId + " 立下效忠强把柄誓书，开牢释放！", NamedTextColor.GREEN));
            return;
        }
        openRansomDialog(p);
    }

    public void openRansomDialog(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        long now = Instant.now().getEpochSecond();
        CaptiveRecord myCap = activeCaptivityOf(actor, now);
        int morale = cohortMorale(actor);

        var body = new ArrayList<DialogBody>();
        body.add(text("麾下连队当前战地士气：" + morale + " / 100"
                + (morale < ROUTING_MORALE_THRESHOLD ? " 【溃逃中！速吹指挥军号重整】" : "（军心稳固）")));
        if (myCap != null) {
            body.add(text("【当前身陷敌牢】关押方：" + s.title(myCap.captorPolity()).name()
                    + "　｜　议定赎金：" + myCap.ransomSilver() + " 银　｜　距自动假释：" + Math.max(0L, myCap.paroleEpoch() - now) + " 秒"));
        } else {
            body.add(text("当前人身自由。战时若敌方持印领主或贵族代表在交战中重伤倒地，将免于回床复活而直接生擒押入本邦【铁栅地牢】（主帅被擒立增 +35 战争分）！"));
        }

        var buttons = new ArrayList<ActionButton>();
        try (var q = s.sql("SELECT id,captive_title,ransom_silver FROM noble_captive WHERE captor_actor=? AND state='在押'", actor);
             var r = q.executeQuery()) {
            while (r.next()) {
                int cid = r.getInt(1);
                String tName = s.title(r.getString(2)).name();
                buttons.add(command("换取【" + tName + "】强把柄并释囚", "realm ransom hookrelease " + cid));
            }
        }
        buttons.add(command("将脚下囚室登记为【城堡铁栅地牢】", "realm ransom dungeon"));
        buttons.add(command("九大兵种连队与军号", "realm retinue"));
        buttons.add(command("领土战役与城下之盟", "realm war"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "贵族战俘、铁栅地牢赎金与战地士气", body, List.of(), buttons, 2);
    }
}
