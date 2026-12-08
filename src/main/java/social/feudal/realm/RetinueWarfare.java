package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Vector;
import social.feudal.npc.NpcSkins;
import social.feudal.transport.FootNavigation;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * High-Performance Mass-Entity Pitched Battle Engine (Mount & Blade × HRE 9-Class Combined-Arms Warfare):
 * - Sustains 150-400+ real combat entities clashing simultaneously at 20.0 TPS via O(1) 4x4 `SpatialBattleGrid`,
 *   zero-SQL in-memory `ActiveTroop` roster, cached `WarMatrix`, and 2-phase staggered sub-ticking.
 * - 9 Differentiated Medieval Unit Classes deeply tied to regional resources & multi-block workshops:
 *   1. `SPEARMAN` (`庄户长矛兵` - anti-cavalry pike wall)
 *   2. `PAVISE_HALBERDIER` (`巨盾重戟卫士` - heavy line anchor, -55% incoming missile damage)
 *   3. `LANDSKNECHT` (`国土佣仆剑戟兵` - pike-breaker shock infantry)
 *   4. `CROSSBOWMAN` (`绞盘重弩手` - long-range volley)
 *   5. `HANDGONNER` (`黑火药火门枪手` - thunderous armor-piercing lead-shot volley ignoring shield brace)
 *   6. `MOUNTED_KNIGHT` (`重装骑枪骑士` - devastating flank shock cavalry)
 *   7. `MOUNTED_ARBALESTER` (`游骑弩手` - mobile horse-crossbow skirmisher that kites slow heavy infantry)
 *   8. `SAPPER` (`攻城工兵` - 3x portcullis gate demolition specialist)
 *   9. `FIELD_MEDIC` (`随军医侣` - battlefield salve healer & morale aura support)
 */
public final class RetinueWarfare implements Listener {
    public enum UnitClass {
        SPEARMAN("庄户长矛兵", 28.0, 5.5, 3.3, 1.0, "横阵枪墙对冲锋骑兵造成 2.4 倍反刺伤害并迫停战马"),
        PAVISE_HALBERDIER("巨盾重戟卫士", 42.0, 7.0, 3.2, 0.95, "背负硬木巨盾（受箭矢与远程投射伤害 -55%），守城与攻坚砥柱"),
        LANDSKNECHT("国土佣仆剑戟兵", 36.0, 7.5, 3.0, 1.05, "帝国精锐重步兵，克制长矛与巨盾方阵（伤害 1.5 倍）并劈盾"),
        CROSSBOWMAN("绞盘重弩手", 22.0, 3.0, 22.0, 0.95, "22 格后排齐射破甲，近战脆弱须长矛大盾掩护"),
        HANDGONNER("黑火药火门枪手", 24.0, 3.8, 19.0, 0.92, "19 格轰射破甲铅弹无视盾墙减伤并惊落无甲骑兵，需精钢与硝石维持"),
        MOUNTED_KNIGHT("重装骑枪骑士", 44.0, 8.5, 3.5, 1.75, "两翼披甲铁骑冲锋，对散兵、弩手与火铳手造成 2.1 倍毁灭冲击"),
        MOUNTED_ARBALESTER("游骑弩手", 30.0, 4.0, 20.0, 1.65, "高机动轻骑游射，敌步兵逼近时自动拉打风筝，畏惧密集步弩对射"),
        SAPPER("攻城工兵", 26.0, 4.5, 2.8, 1.0, "携铁镐与铁件，奉「集火攻门」令时对铁栅城门造成 3 倍破拆"),
        FIELD_MEDIC("随军医侣", 26.0, 3.2, 2.6, 1.02, "修院随军司铎，会战中周期性为八格内受伤友军疗伤 +4.5 并提振士气");

        public final String label;
        public final double maxHp;
        public final double baseDamage;
        public final double attackRange;
        public final double moveSpeed;
        public final String roleNote;

        UnitClass(String label, double maxHp, double baseDamage, double attackRange, double moveSpeed, String roleNote) {
            this.label = label;
            this.maxHp = maxHp;
            this.baseDamage = baseDamage;
            this.attackRange = attackRange;
            this.moveSpeed = moveSpeed;
            this.roleNote = roleNote;
        }

        public boolean isMountedClass() {
            return this == MOUNTED_KNIGHT || this == MOUNTED_ARBALESTER;
        }

        public boolean isRangedClass() {
            return this == CROSSBOWMAN || this == HANDGONNER || this == MOUNTED_ARBALESTER;
        }

        public static UnitClass parse(String raw) {
            for (var u : values()) if (u.name().equalsIgnoreCase(raw) || u.label.equals(raw)) return u;
            throw new IllegalArgumentException("未知兵种：" + raw);
        }
    }

    public enum Order {
        FOLLOW_CHARGE("楔形冲锋", "重骑与剑戟兵居中成楔形突击阵，游骑护翼随主将破阵追击"),
        HOLD_SHIELDWALL("横阵枪墙", "前排巨盾与长矛列严整拒马墙，火铳与重弩居后排齐射，医侣居中救护"),
        VOLLEY_STAND("散兵齐射", "弩手、火门枪手与游骑列棋盘宽阵轮番轰射压制，步兵列前哨线"),
        ASSAULT_GATE("集火攻门", "巨盾卫士掩护攻城工兵结纵队直扑敌军铁栅城门与要塞");

        public final String label;
        public final String summary;
        Order(String label, String summary) {
            this.label = label;
            this.summary = summary;
        }
        public Order next() {
            Order[] all = values();
            return all[(ordinal() + 1) % all.length];
        }
    }

    /**
     * Pure O(1) 4x4-block Spatial Hash Grid for mass multi-entity battle target & wounded-ally acquisition.
     */
    public static final class SpatialBattleGrid<T> {
        public record Entry<T>(int id, String commanderId, double x, double y, double z, T payload) {}

        private final Map<Long, List<Entry<T>>> buckets = new HashMap<>(256);

        public static long cellKey(int cellX, int cellZ) {
            return (((long) cellX) << 32) | (cellZ & 0xFFFFFFFFL);
        }

        public void clear() {
            buckets.clear();
        }

        public void insert(int id, String commanderId, double x, double y, double z, T payload) {
            int cx = ((int) Math.floor(x)) >> 2;
            int cz = ((int) Math.floor(z)) >> 2;
            buckets.computeIfAbsent(cellKey(cx, cz), k -> new ArrayList<>(4))
                    .add(new Entry<>(id, commanderId, x, y, z, payload));
        }

        public Entry<T> findNearestHostile(double selfX, double selfY, double selfZ,
                                           int selfId, String selfCommander, double maxRadius,
                                           BiPredicate<String, String> warPredicate) {
            int centerCx = ((int) Math.floor(selfX)) >> 2;
            int centerCz = ((int) Math.floor(selfZ)) >> 2;
            int cellRadius = ((int) Math.ceil(maxRadius)) >> 2;
            double bestDistSq = maxRadius * maxRadius;
            Entry<T> best = null;

            for (int r = 0; r <= cellRadius; r++) {
                if (best != null && r > 1) {
                    double minRingDist = (r - 1) * 4.0;
                    if (minRingDist * minRingDist > bestDistSq) break;
                }
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                        var cell = buckets.get(cellKey(centerCx + dx, centerCz + dz));
                        if (cell == null) continue;
                        for (int i = 0, n = cell.size(); i < n; i++) {
                            Entry<T> cand = cell.get(i);
                            if (cand.id == selfId) continue;
                            if (selfCommander.equals(cand.commanderId)) continue;
                            if (!warPredicate.test(selfCommander, cand.commanderId)) continue;
                            double ddx = cand.x - selfX, ddy = cand.y - selfY, ddz = cand.z - selfZ;
                            double distSq = ddx * ddx + ddy * ddy + ddz * ddz;
                            if (distSq < bestDistSq) {
                                bestDistSq = distSq;
                                best = cand;
                            }
                        }
                    }
                }
            }
            return best;
        }

        public Entry<T> findNearestWoundedAlly(double selfX, double selfY, double selfZ,
                                               int selfId, String selfCommander, double maxRadius,
                                               Predicate<T> isWounded) {
            int centerCx = ((int) Math.floor(selfX)) >> 2;
            int centerCz = ((int) Math.floor(selfZ)) >> 2;
            int cellRadius = ((int) Math.ceil(maxRadius)) >> 2;
            double bestDistSq = maxRadius * maxRadius;
            Entry<T> best = null;
            for (int dx = -cellRadius; dx <= cellRadius; dx++) {
                for (int dz = -cellRadius; dz <= cellRadius; dz++) {
                    var cell = buckets.get(cellKey(centerCx + dx, centerCz + dz));
                    if (cell == null) continue;
                    for (int i = 0, n = cell.size(); i < n; i++) {
                        Entry<T> cand = cell.get(i);
                        if (cand.id == selfId || !selfCommander.equals(cand.commanderId)) continue;
                        if (!isWounded.test(cand.payload)) continue;
                        double ddx = cand.x - selfX, ddy = cand.y - selfY, ddz = cand.z - selfZ;
                        double distSq = ddx * ddx + ddy * ddy + ddz * ddz;
                        if (distSq < bestDistSq) {
                            bestDistSq = distSq;
                            best = cand;
                        }
                    }
                }
            }
            return best;
        }
    }

    private record ActiveTroop(int id, String commander, String manor, String polity,
                               UnitClass unitClass, UUID entityUuid, UUID mountUuid, boolean isLevy) {}

    public static final int RESIDENTS_PER_SOLDIER = 10;
    public static final int COMPANY_BANNER_SIZE = 4;

    private final RealmStore s;
    private final RealmService realm;
    private final FootNavigation navigation;
    private final NamespacedKey troopIdKey, commanderKey, unitClassKey, boltOwnerKey;
    private final Map<UUID, Order> activeOrders = new HashMap<>();
    private final Map<UUID, Location> rallyAnchors = new HashMap<>();
    private final Map<Integer, Long> moraleBoostUntil = new HashMap<>();

    private final Map<Integer, ActiveTroop> rosterCache = new LinkedHashMap<>();
    private boolean rosterLoaded = false;
    private final SpatialBattleGrid<LivingEntity> battleGrid = new SpatialBattleGrid<>();
    private final Set<String> warPairCache = new HashSet<>();
    private long warCacheValidUntil = 0L;
    private int battleSubTick = 0;

    public RetinueWarfare(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        this.navigation = realm == null ? null : new FootNavigation(realm.plugin);
        this.troopIdKey = realm == null ? new NamespacedKey("feudalsurvey", "retinue_id") : new NamespacedKey(realm.plugin, "retinue_id");
        this.commanderKey = realm == null ? new NamespacedKey("feudalsurvey", "retinue_commander") : new NamespacedKey(realm.plugin, "retinue_commander");
        this.unitClassKey = realm == null ? new NamespacedKey("feudalsurvey", "retinue_class") : new NamespacedKey(realm.plugin, "retinue_class");
        this.boltOwnerKey = realm == null ? new NamespacedKey("feudalsurvey", "retinue_bolt_owner") : new NamespacedKey(realm.plugin, "retinue_bolt_owner");

        s.update("""
            CREATE TABLE IF NOT EXISTS barracks(
              manor TEXT PRIMARY KEY REFERENCES manor(id),
              x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
              UNIQUE(x, y, z))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS retinue_troop(
              id INTEGER PRIMARY KEY,
              commander TEXT NOT NULL,
              manor TEXT NOT NULL REFERENCES manor(id),
              polity TEXT,
              unit_class TEXT NOT NULL,
              entity_uuid TEXT,
              mount_uuid TEXT,
              alive INTEGER NOT NULL DEFAULT 1,
              is_levy INTEGER NOT NULL DEFAULT 0)""");
        try (var q = s.sql("PRAGMA table_info(retinue_troop)"); var r = q.executeQuery()) {
            boolean hasLevy = false;
            while (r.next()) if ("is_levy".equalsIgnoreCase(r.getString("name"))) hasLevy = true;
            if (!hasLevy) s.update("ALTER TABLE retinue_troop ADD COLUMN is_levy INTEGER NOT NULL DEFAULT 0");
        }

        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
            Bukkit.getScheduler().runTaskTimer(realm.plugin, this::tickBattlefield, 30L, 5L);
        }
    }

    public void invalidateWarCache() {
        warCacheValidUntil = 0L;
    }

    public static double computeTacticalDamage(UnitClass attacker, UnitClass defender,
                                               boolean defenderMounted, boolean defenderBraced,
                                               boolean attackerCharging, boolean attackerMoraleHigh) {
        double dmg = attacker.baseDamage;
        if (attacker == UnitClass.MOUNTED_KNIGHT && attackerCharging) {
            if ((defender == UnitClass.SPEARMAN || defender == UnitClass.PAVISE_HALBERDIER) && defenderBraced) {
                dmg *= 0.45;
            } else if (defender.isRangedClass() || !defenderBraced) {
                dmg *= 2.1;
            }
        } else if ((attacker == UnitClass.SPEARMAN || attacker == UnitClass.PAVISE_HALBERDIER)
                && (defenderMounted || defender.isMountedClass())) {
            dmg *= defenderBraced ? 2.4 : 1.7;
        } else if (attacker == UnitClass.LANDSKNECHT
                && (defender == UnitClass.SPEARMAN || defender == UnitClass.PAVISE_HALBERDIER)) {
            dmg *= 1.5;
        } else if (attacker == UnitClass.CROSSBOWMAN) {
            double raw = 6.5 * (defenderBraced ? 0.75 : 1.25);
            if (defender == UnitClass.MOUNTED_ARBALESTER) raw *= 1.35; // Foot crossbows out-trade light horse archers
            if (defender == UnitClass.PAVISE_HALBERDIER) raw *= 0.45; // Pavise shield blocks 55% of bolts!
            dmg = raw;
        } else if (attacker == UnitClass.MOUNTED_ARBALESTER) {
            double raw = 5.8 * (defender == UnitClass.PAVISE_HALBERDIER ? 0.45 : 1.15);
            dmg = raw;
        } else if (attacker == UnitClass.HANDGONNER) {
            // Black-powder lead ball punches right through armor and ignores shieldwall bracing!
            double raw = 11.5;
            if (defender == UnitClass.PAVISE_HALBERDIER) raw *= 0.65;
            else if (defender == UnitClass.MOUNTED_KNIGHT || defender == UnitClass.LANDSKNECHT) raw *= 1.25;
            dmg = raw;
        }

        if (defenderBraced && attacker != UnitClass.LANDSKNECHT && attacker != UnitClass.HANDGONNER) {
            dmg *= 0.82;
        }
        if (attackerMoraleHigh) {
            dmg *= 1.15;
        }
        return Math.max(1.0, dmg);
    }

    /**
     * Pure geometric formation offset `{dx, dz}` oriented along the commander's yaw across all 9 unit classes!
     */
    public static double[] computeFormationOffset(Order order, UnitClass unit, int classIndex, double yawDegrees) {
        double rad = Math.toRadians(yawDegrees);
        double fwdX = -Math.sin(rad), fwdZ = Math.cos(rad);
        double rightX = -fwdZ, rightZ = fwdX;

        double forward, lateral;
        switch (order) {
            case HOLD_SHIELDWALL -> {
                switch (unit) {
                    case PAVISE_HALBERDIER, SPEARMAN, LANDSKNECHT -> {
                        int col = classIndex % 8;
                        int row = classIndex / 8;
                        forward = 2.8 - row * 1.5;
                        lateral = (col - 3.5) * 1.45;
                    }
                    case HANDGONNER, CROSSBOWMAN -> {
                        int col = classIndex % 8;
                        int row = classIndex / 8;
                        forward = -1.2 - row * 1.6;
                        lateral = (col - 3.5) * 1.55;
                    }
                    case FIELD_MEDIC -> {
                        forward = -0.3 - (classIndex / 4) * 1.4;
                        lateral = ((classIndex % 4) - 1.5) * 2.2;
                    }
                    case MOUNTED_KNIGHT, MOUNTED_ARBALESTER -> {
                        int wingSide = (classIndex % 2 == 0) ? -1 : 1;
                        int wingPos = classIndex / 2;
                        double extraOut = unit == UnitClass.MOUNTED_ARBALESTER ? 3.2 : 0.0;
                        forward = 0.8 - (wingPos / 3) * 2.2;
                        lateral = wingSide * (6.8 + extraOut + (wingPos % 3) * 1.9);
                    }
                    default -> {
                        forward = -3.0 - (classIndex / 6) * 1.5;
                        lateral = ((classIndex % 6) - 2.5) * 1.5;
                    }
                }
            }
            case VOLLEY_STAND -> {
                if (unit.isRangedClass()) {
                    int col = classIndex % 10;
                    int row = classIndex / 10;
                    forward = 1.4 - row * 1.8;
                    lateral = (col - 4.5) * 1.9 + (row % 2 == 1 ? 0.95 : 0.0);
                } else if (unit == UnitClass.FIELD_MEDIC) {
                    forward = -1.5;
                    lateral = ((classIndex % 4) - 1.5) * 2.5;
                } else {
                    int col = classIndex % 8;
                    int row = classIndex / 8;
                    forward = 3.6 - row * 1.5;
                    lateral = (col - 3.5) * 1.6;
                }
            }
            default -> {
                int rank = (int) Math.floor((Math.sqrt(1 + 8.0 * classIndex) - 1) / 2.0);
                int posInRank = classIndex - rank * (rank + 1) / 2;
                forward = -1.8 - rank * 1.55;
                lateral = (posInRank - rank * 0.5) * 1.65;
            }
        }
        return new double[]{fwdX * forward + rightX * lateral, fwdZ * forward + rightZ * lateral};
    }

    public int maxRetinueCap(String actor) throws SQLException {
        int cap = 4;
        for (var t : s.titles()) {
            if (!actor.equals(t.seal())) continue;
            int rankCap = switch (t.rank()) {
                case "皇帝", "国王" -> 16;
                case "公爵", "边侯", "方伯", "行宫伯爵" -> 12;
                case "主教亲王", "修院亲王" -> 10;
                case "伯爵", "城伯", "修院", "自由市", "城市" -> 8;
                case "男爵", "自由公社" -> 7;
                default -> 6;
            };
            boolean hasContractTbl = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feudal_contract'") != null;
            if (hasContractTbl && t.parent() != null && s.value("SELECT fief FROM feudal_contract WHERE fief=?", t.id()) != null) {
                int levy = s.number("SELECT levy_tier FROM feudal_contract WHERE fief=?", t.id());
                int rights = s.number("SELECT rights FROM feudal_contract WHERE fief=?", t.id());
                rankCap += (levy - 2);
                if ((rights & FeudalContracts.Right.MARCH.mask) != 0) rankCap += 4;
            }
            cap = Math.max(cap, rankCap);
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='court_office'") != null) {
            ImperialBureaucracy bur = realm != null && realm.bureaucracy != null ? realm.bureaucracy : new ImperialBureaucracy(s, null);
            cap += bur.marshalRetinueBonus(actor);
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='polity_ecology'") != null) {
            ImperialEcologies eco = realm != null && realm.ecologies != null ? realm.ecologies : new ImperialEcologies(s, null);
            cap += eco.extraKnightRetinueCap(actor);
        }
        return Math.clamp(cap, 2, 24);
    }

    public static int computeManorMilitiaQuota(int residents, boolean hasBarracks, int sealedGranaries, int controlPercent) {
        if (!hasBarracks || residents < 100) return 0;
        int base = Math.min(10, residents / 40) + Math.min(4, sealedGranaries * 2);
        int scaled = base * Math.clamp(controlPercent, 25, 100) / 100;
        return Math.clamp(scaled, 2, 14);
    }

    public int maxFieldArmyCap(String actor) throws SQLException {
        int total = maxRetinueCap(actor) * 2;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
            boolean hasGranaryTbl = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='granary_cellar'") != null;
            try (var q = s.sql("SELECT id, residents, x, z FROM manor WHERE owner=?", actor); var r = q.executeQuery()) {
                while (r.next()) {
                    String mId = r.getString(1);
                    int res = r.getInt(2), mx = r.getInt(3), mz = r.getInt(4);
                    boolean hasBar = s.number("SELECT count(*) FROM barracks WHERE manor=?", mId) > 0;
                    int grans = hasGranaryTbl ? s.number("SELECT count(*) FROM granary_cellar WHERE manor=?", mId) : 0;
                    String ownerTitle = s.owner(mx >> 4, mz >> 4);
                    int ctrl = (ownerTitle != null && realm != null && realm.proximity != null)
                            ? realm.proximity.chunkControl(ownerTitle, mx >> 4, mz >> 4) : 80;
                    total += computeManorMilitiaQuota(res, hasBar, grans, ctrl);
                    if (hasBar && realm != null && realm.economy != null) {
                        total += EconomicInfrastructure.extraMilitiaForDevelopment(
                                realm.economy.effectiveDevelopmentAt(mx >> 4, mz >> 4));
                    }
                }
            }
        }
        return Math.clamp(total, 8, 72);
    }

    public boolean isCommanderInAnyActiveWar(String actor) throws SQLException {
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='campaign_war'") != null) {
            int inCamp = s.number("""
                SELECT count(*) FROM campaign_war w
                JOIN campaign_ally a ON a.war_id=w.id
                JOIN title t ON (t.id=a.polity OR t.parent=a.polity)
                WHERE w.state='交战中' AND t.seal=?""", actor);
            if (inCamp > 0) return true;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feud'") != null) {
            return s.number("""
                SELECT count(*) FROM feud f
                WHERE f.state IN ('争夺中','反向诉求','待开场','预告')
                AND (EXISTS(SELECT 1 FROM title t WHERE (t.id=f.attacker OR t.id=f.defender OR t.parent=f.attacker OR t.parent=f.defender) AND t.seal=?)
                     OR EXISTS(SELECT 1 FROM levy l WHERE l.feud=f.id AND l.actor=?))""", actor, actor) > 0;
        }
        return false;
    }

    public int activeCount(String commander) throws SQLException {
        return s.number("SELECT count(*) FROM retinue_troop WHERE commander=? AND alive=1", commander);
    }

    public int activeStandingCount(String commander) throws SQLException {
        return s.number("SELECT count(*) FROM retinue_troop WHERE commander=? AND alive=1 AND is_levy=0", commander);
    }

    private void ensureRosterLoaded() throws SQLException {
        if (rosterLoaded) return;
        rosterCache.clear();
        try (var q = s.sql("SELECT id,commander,manor,polity,unit_class,entity_uuid,mount_uuid,is_levy FROM retinue_troop WHERE alive=1 ORDER BY id");
             var r = q.executeQuery()) {
            while (r.next()) {
                String entStr = r.getString(6);
                if (entStr == null) continue;
                String mntStr = r.getString(7);
                rosterCache.put(r.getInt(1), new ActiveTroop(
                        r.getInt(1), r.getString(2), r.getString(3), r.getString(4),
                        UnitClass.parse(r.getString(5)), UUID.fromString(entStr),
                        mntStr == null ? null : UUID.fromString(mntStr), r.getInt(8) != 0));
            }
        }
        rosterLoaded = true;
    }

    public void registerBarracks(Player p, String manorId) throws SQLException {
        var m = realm.manors.register.manor(manorId);
        require(realm.manors.register.manages(m, p.getUniqueId().toString()), "须由庄主或公产持印人设立庄园兵营军械库");
        Block b = p.getTargetBlockExact(6);
        require(b != null && b.getType() == Material.BARREL && m.estate().contains(b.getX(), b.getZ()), "请瞄准本庄围界内的军械木桶");
        boolean hasBanner = Tag.BANNERS.isTagged(b.getRelative(BlockFace.UP).getType());
        if (!hasBanner) {
            for (var face : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
                if (Tag.BANNERS.isTagged(b.getRelative(face).getType())) { hasBanner = true; break; }
            }
        }
        require(hasBanner, "军械木桶上方或紧邻一侧须竖立家族纹章旗帜，作为连队集结点");
        s.update("INSERT OR REPLACE INTO barracks VALUES(?,?,?,?)", manorId, b.getX(), b.getY(), b.getZ());
        p.sendMessage("已核验设立【" + m.name() + " · 兵营军械桶】（区块城防分 +15，战时可在此整编九大兵种连队与动员庄园民兵）！");
    }

    private Barrel armoryBarrel(String manorId) throws SQLException {
        try (var q = s.sql("SELECT x,y,z FROM barracks WHERE manor=?", manorId); var r = q.executeQuery()) {
            require(r.next(), "请先在本庄军械桶旁挂旗登记兵营（/realm retinue 庄园 设营）");
            int x = r.getInt(1), y = r.getInt(2), z = r.getInt(3);
            require(realm.world.isChunkLoaded(x >> 4, z >> 4) && realm.world.getBlockAt(x, y, z).getState() instanceof Barrel,
                    "请走近庄园兵营军械桶办理");
            return (Barrel) realm.world.getBlockAt(x, y, z).getState();
        }
    }

    private static boolean consumeFirstMatching(Inventory inv, Predicate<ItemStack> pred, int amountNeeded) {
        int available = 0;
        for (var st : inv.getContents()) if (st != null && !st.isEmpty() && pred.test(st)) available += st.getAmount();
        if (available < amountNeeded) return false;
        int left = amountNeeded;
        for (int i = 0; i < inv.getSize() && left > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (st == null || st.isEmpty() || !pred.test(st)) continue;
            int take = Math.min(left, st.getAmount());
            inv.setItem(i, st.getAmount() == take ? null : st.asQuantity(st.getAmount() - take));
            left -= take;
        }
        return true;
    }

    public int recruit(Player p, String manorId, UnitClass unitClass) throws SQLException {
        return recruitInternal(p, manorId, unitClass, false, true);
    }

    public int recruitCompany(Player p, String manorId, UnitClass unitClass) throws SQLException {
        int spawned = 0;
        for (int i = 0; i < COMPANY_BANNER_SIZE; i++) {
            try {
                recruitInternal(p, manorId, unitClass, i == 0, false);
                spawned++;
            } catch (IllegalArgumentException ex) {
                if (spawned == 0) throw ex;
                p.sendMessage(Component.text("连队募集至第 " + spawned + " 卒时止：" + ex.getMessage(), NamedTextColor.YELLOW));
                break;
            }
        }
        p.sendMessage(Component.text("◆ 战旗成军：已整编【" + unitClass.label + "】连队（" + spawned + " 卒，含连队旗手）！", NamedTextColor.GOLD));
        return spawned;
    }

    public int mobilizeEmergencyMilitia(Player p, String manorId) throws SQLException {
        String actor = p.getUniqueId().toString();
        require(isCommanderInAnyActiveWar(actor), "唯有领邦处于正式交战状态时，方可敲响庄钟动员战时民兵（Landsturm）");
        var m = realm.manors.register.manor(manorId);
        require(realm.manors.register.manages(m, actor), "须由本庄庄主或持印人动员庄园民兵");
        Barrel armory = armoryBarrel(manorId);
        require(p.getLocation().distanceSquared(armory.getLocation().add(0.5, 0.5, 0.5)) <= 64, "请到兵营军械桶八格内集结庄丁");

        int cellars = s.number("SELECT count(*) FROM granary_cellar WHERE manor=?", manorId);
        String localTitle = s.owner(m.x() >> 4, m.z() >> 4);
        int ctrl = (localTitle != null && realm.proximity != null) ? realm.proximity.chunkControl(localTitle, m.x() >> 4, m.z() >> 4) : 80;
        int devBonus = realm.economy != null ? EconomicInfrastructure.extraMilitiaForDevelopment(
                realm.economy.effectiveDevelopmentAt(m.x() >> 4, m.z() >> 4)) : 0;
        int quota = computeManorMilitiaQuota(m.residents(), true, cellars, ctrl) + devBonus;
        int alreadyLevy = s.number("SELECT count(*) FROM retinue_troop WHERE manor=? AND alive=1 AND is_levy=1", manorId);
        require(alreadyLevy < quota, "本庄战时民兵已满额动员（" + alreadyLevy + "/" + quota + " 卒；增建密封粮窖、提升开发度与人口可扩充动员额）");

        String polity = localTitle == null ? null : (s.politics.nation(localTitle) == null ? "crown" : s.politics.nation(localTitle));
        ImperialEcologies.Ecology eco = (realm.ecologies != null && polity != null)
                ? realm.ecologies.ecologyOf(polity) : ImperialEcologies.Ecology.PRINCELY_MARCH;
        UnitClass militiaClass = eco == ImperialEcologies.Ecology.FREE_IMPERIAL_CITY ? UnitClass.CROSSBOWMAN : UnitClass.SPEARMAN;

        Inventory inv = armory.getInventory();
        Predicate<ItemStack> rationPred = st -> st.getType() == Material.BREAD
                || (realm.climate != null && realm.climate.isPreservedRation(st));

        int toMobilize = Math.min(quota - alreadyLevy, maxFieldArmyCap(actor) - activeCount(actor));
        require(toMobilize > 0, "麾下野战总兵团已达统帅上限（" + maxFieldArmyCap(actor) + " 卒）");

        int mobilized = 0;
        ensureRosterLoaded();
        Location spawnAt = findPassableSpawn(armory);
        for (int i = 0; i < toMobilize; i++) {
            if (!consumeFirstMatching(inv, rationPred, 2)) {
                if (mobilized == 0) throw new IllegalArgumentException("动员战时民兵须在兵营木桶内为每名庄丁备妥口粮 ×2");
                break;
            }
            int troopId = s.atomic(() -> {
                s.update("INSERT INTO retinue_troop(commander,manor,polity,unit_class,alive,is_levy) VALUES(?,?,?,?,1,1)",
                        actor, manorId, polity, militiaClass.name());
                return s.number("SELECT last_insert_rowid()");
            });
            Mannequin soldier = spawnSoldierEntity(spawnAt, troopId, actor, polity, militiaClass, i == 0, true);
            s.update("UPDATE retinue_troop SET entity_uuid=? WHERE id=?", soldier.getUniqueId().toString(), troopId);
            rosterCache.put(troopId, new ActiveTroop(troopId, actor, manorId, polity, militiaClass, soldier.getUniqueId(), null, true));
            mobilized++;
        }
        realm.changed();
        realm.world.playSound(spawnAt, Sound.BLOCK_BELL_USE, 1.4f, 0.95f);
        p.sendMessage(Component.text("◆ 庄钟急鸣 · 自 " + m.name() + " 紧急动员战时民兵【" + militiaClass.label + "】×"
                + mobilized + "（议和后幸存民兵自动归耕，阵亡者每卒折损庄丁 5 人）！", NamedTextColor.GOLD));
        return mobilized;
    }

    public void demobilizeAllEmergencyLevies() {
        try {
            ensureRosterLoaded();
            var toRemove = new ArrayList<Integer>();
            for (var entry : rosterCache.entrySet()) {
                ActiveTroop tr = entry.getValue();
                if (!tr.isLevy()) continue;
                if (isCommanderInAnyActiveWar(tr.commander())) continue;
                Entity ent = Bukkit.getEntity(tr.entityUuid());
                if (ent != null) ent.remove();
                toRemove.add(tr.id());
            }
            for (int id : toRemove) {
                rosterCache.remove(id);
                s.update("UPDATE retinue_troop SET alive=0 WHERE id=?", id);
            }
        } catch (SQLException ignored) { }
    }

    private Location findPassableSpawn(Barrel armory) {
        Location spawnAt = armory.getLocation().add(0.5, 1.0, 0.5);
        for (var face : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
            Block adj = armory.getBlock().getRelative(face);
            if (adj.isPassable() && adj.getRelative(BlockFace.UP).isPassable()) {
                return adj.getLocation().add(0.5, 0.0, 0.5);
            }
        }
        return spawnAt;
    }

    private int recruitInternal(Player p, String manorId, UnitClass unitClass, boolean standardBearer, boolean announceEach) throws SQLException {
        String actor = p.getUniqueId().toString();
        var m = realm.manors.register.manor(manorId);
        require(realm.manors.register.manages(m, actor), "须由庄主或持印人从本庄募兵");
        boolean wartime = isCommanderInAnyActiveWar(actor);
        int cap = wartime ? maxFieldArmyCap(actor) : maxRetinueCap(actor);
        int cur = wartime ? activeCount(actor) : activeStandingCount(actor);
        require(cur < cap, "麾下兵力已达" + (wartime ? "战时野战军团" : "平时常备亲卫") + "上限（" + cap + " 卒）");
        require(m.residents() >= 100 + RESIDENTS_PER_SOLDIER, "庄园须保留至少 100 名基础农夫，余丁满 10 人方可抽募 1 卒");

        String localTitle = s.owner(m.x() >> 4, m.z() >> 4);
        String polity = localTitle == null ? null : (s.politics.nation(localTitle) == null ? "crown" : s.politics.nation(localTitle));
        if (unitClass == UnitClass.MOUNTED_KNIGHT && realm.ecologies != null && realm.ecologies.forbidsFeudalHeavyCavalry(polity)) {
            throw new IllegalArgumentException("【帝国自由市】奉行市民公社兵制，不征募世袭封建重装骑兵（可募游骑弩手或火门枪手）");
        }
        if (realm.workshops != null) {
            var sus = realm.workshops.evaluateUnitSustainment(actor, manorId, unitClass);
            require(sus.canRecruit(), sus.note());
        }

        Barrel armory = armoryBarrel(manorId);
        require(p.getLocation().distanceSquared(armory.getLocation().add(0.5, 0.5, 0.5)) <= 64, "请到兵营军械桶八格内点验兵甲募兵");
        Inventory inv = armory.getInventory();

        Horse warhorse = null;
        if (unitClass.isMountedClass()) {
            warhorse = realm.world.getNearbyEntitiesByType(Horse.class, armory.getLocation().add(0.5, 0.5, 0.5), 11.0).stream()
                    .filter(h -> h.isTamed() && h.isAdult() && h.getPassengers().isEmpty()
                            && !h.getPersistentDataContainer().has(troopIdKey, PersistentDataType.INTEGER))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("募骑乘兵种须在兵营十一格内备妥已驯服的成年战马（旱塬/河谷良驹）"));
        }

        checkAndConsumeLoadout(inv, unitClass, polity);

        final Horse assignedHorse = warhorse;
        int troopId = s.atomic(() -> {
            require(s.update("UPDATE manor SET residents=residents-? WHERE id=? AND residents>=?",
                    RESIDENTS_PER_SOLDIER, manorId, 100 + RESIDENTS_PER_SOLDIER) == 1, "庄园丁口不足");
            s.update("INSERT INTO retinue_troop(commander,manor,polity,unit_class,alive,is_levy) VALUES(?,?,?,?,1,0)",
                    actor, manorId, polity, unitClass.name());
            return s.number("SELECT last_insert_rowid()");
        });

        ensureRosterLoaded();
        Location spawnAt = findPassableSpawn(armory);
        Mannequin soldier = spawnSoldierEntity(spawnAt, troopId, actor, polity, unitClass, standardBearer, false);
        UUID mountUuid = null;
        if (assignedHorse != null) {
            assignedHorse.getPersistentDataContainer().set(troopIdKey, PersistentDataType.INTEGER, troopId);
            if (assignedHorse.getInventory().getSaddle() == null) {
                assignedHorse.getInventory().setSaddle(new ItemStack(Material.SADDLE));
            }
            if (assignedHorse.getInventory().getArmor() == null) {
                assignedHorse.getInventory().setArmor(new ItemStack(
                        unitClass == UnitClass.MOUNTED_KNIGHT ? Material.IRON_HORSE_ARMOR : Material.LEATHER_HORSE_ARMOR));
            }
            assignedHorse.addPassenger(soldier);
            mountUuid = assignedHorse.getUniqueId();
        }
        s.update("UPDATE retinue_troop SET entity_uuid=?,mount_uuid=? WHERE id=?",
                soldier.getUniqueId().toString(), mountUuid == null ? null : mountUuid.toString(), troopId);
        rosterCache.put(troopId, new ActiveTroop(troopId, actor, manorId, polity, unitClass, soldier.getUniqueId(), mountUuid, false));
        realm.changed();
        realm.world.playSound(spawnAt, Sound.ITEM_ARMOR_EQUIP_IRON, 1.0f, 1.0f);
        if (announceEach) {
            p.sendMessage("已自 " + m.name() + " 抽丁 10 户募得【" + unitClass.label + "】(#" + troopId + ")！");
        }
        return troopId;
    }

    private void checkAndConsumeLoadout(Inventory inv, UnitClass unit, String polity) throws SQLException {
        Predicate<ItemStack> rationPred = st -> st.getType() == Material.BREAD
                || (realm != null && realm.climate != null && realm.climate.isPreservedRation(st));
        ImperialEcologies.Ecology eco = (realm != null && realm.ecologies != null && polity != null)
                ? realm.ecologies.ecologyOf(polity) : ImperialEcologies.Ecology.PRINCELY_MARCH;
        int rationsNeeded = switch (unit) {
            case MOUNTED_KNIGHT -> eco == ImperialEcologies.Ecology.PRINCELY_MARCH ? 3 : 4;
            case MOUNTED_ARBALESTER, LANDSKNECHT, PAVISE_HALBERDIER -> 3;
            case CROSSBOWMAN -> eco == ImperialEcologies.Ecology.FREE_IMPERIAL_CITY ? 1 : 2;
            default -> 2;
        };
        int arrowsNeeded = (unit == UnitClass.CROSSBOWMAN && eco == ImperialEcologies.Ecology.FREE_IMPERIAL_CITY) ? 11 : 14;

        Predicate<ItemStack> gunPred = st -> (realm.armory != null && realm.armory.identify(st) == MedievalArmory.WeaponSpec.ARQUEBUS_HANDGONNE)
                || (realm.resources != null && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL));
        Predicate<ItemStack> powderPred = st -> realm.resources != null
                && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX);
        Predicate<ItemStack> paviseBackingPred = st -> (realm.resources != null
                && (realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.STRUCTURAL_HEARTWOOD)
                || realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.BROADCLOTH_TEXTILE)))
                || Tag.PLANKS.isTagged(st.getType());
        Predicate<ItemStack> salvePred = st -> realm.resources != null
                && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.MONASTIC_SALVE);

        boolean ok = switch (unit) {
            case SPEARMAN -> hasCount(inv, st -> st.getType() == Material.IRON_SWORD || st.getType() == Material.STONE_SWORD
                    || (realm.armory != null && realm.armory.identify(st) == MedievalArmory.WeaponSpec.SWISS_HALBERD), 1)
                    && hasCount(inv, st -> st.getType() == Material.SHIELD, 1)
                    && hasCount(inv, st -> st.getType() == Material.LEATHER_CHESTPLATE || st.getType() == Material.CHAINMAIL_CHESTPLATE
                    || st.getType() == Material.IRON_CHESTPLATE
                    || (realm.resources != null && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.HEAVY_LEATHER)), 1)
                    && hasCount(inv, rationPred, rationsNeeded);
            case PAVISE_HALBERDIER -> hasCount(inv, st -> st.getType() == Material.IRON_AXE || st.getType() == Material.IRON_SWORD
                    || (realm.armory != null && realm.armory.identify(st) == MedievalArmory.WeaponSpec.SWISS_HALBERD), 1)
                    && hasCount(inv, st -> st.getType() == Material.SHIELD, 1)
                    && hasCount(inv, st -> st.getType() == Material.IRON_CHESTPLATE || st.getType() == Material.CHAINMAIL_CHESTPLATE, 1)
                    && hasCount(inv, paviseBackingPred, 1)
                    && hasCount(inv, rationPred, rationsNeeded);
            case CROSSBOWMAN -> hasCount(inv, st -> st.getType() == Material.CROSSBOW, 1)
                    && hasCount(inv, st -> st.getType() == Material.ARROW, arrowsNeeded)
                    && hasCount(inv, st -> st.getType() == Material.IRON_HELMET || st.getType() == Material.LEATHER_HELMET, 1)
                    && hasCount(inv, rationPred, rationsNeeded);
            case HANDGONNER -> hasCount(inv, gunPred, 1)
                    && hasCount(inv, powderPred, 2)
                    && hasCount(inv, st -> st.getType() == Material.IRON_HELMET || st.getType() == Material.CHAINMAIL_HELMET, 1)
                    && hasCount(inv, rationPred, rationsNeeded);
            case LANDSKNECHT -> hasCount(inv, st -> st.getType() == Material.IRON_AXE || st.getType() == Material.IRON_SWORD || st.getType() == Material.DIAMOND_SWORD, 1)
                    && hasCount(inv, st -> st.getType() == Material.IRON_CHESTPLATE, 1)
                    && hasCount(inv, st -> st.getType() == Material.SHIELD, 1)
                    && hasCount(inv, rationPred, rationsNeeded);
            case MOUNTED_KNIGHT -> hasCount(inv, st -> st.getType() == Material.IRON_SWORD || st.getType() == Material.DIAMOND_SWORD, 1)
                    && hasCount(inv, st -> st.getType() == Material.IRON_CHESTPLATE || st.getType() == Material.DIAMOND_CHESTPLATE, 1)
                    && hasCount(inv, st -> st.getType() == Material.IRON_HELMET || st.getType() == Material.DIAMOND_HELMET, 1)
                    && hasCount(inv, rationPred, rationsNeeded);
            case MOUNTED_ARBALESTER -> hasCount(inv, st -> st.getType() == Material.CROSSBOW, 1)
                    && hasCount(inv, st -> st.getType() == Material.ARROW, 12)
                    && hasCount(inv, st -> st.getType() == Material.LEATHER_CHESTPLATE || st.getType() == Material.CHAINMAIL_CHESTPLATE
                    || (realm.resources != null && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.HEAVY_LEATHER)), 1)
                    && hasCount(inv, rationPred, rationsNeeded);
            case SAPPER -> hasCount(inv, st -> st.getType() == Material.IRON_PICKAXE, 1)
                    && hasCount(inv, st -> st.getType() == Material.IRON_INGOT, 1)
                    && hasCount(inv, rationPred, rationsNeeded);
            case FIELD_MEDIC -> hasCount(inv, salvePred, 2)
                    && hasCount(inv, st -> st.getType() == Material.LEATHER_CHESTPLATE
                    || (realm.resources != null && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.BROADCLOTH_TEXTILE)), 1)
                    && hasCount(inv, rationPred, rationsNeeded);
        };
        if (!ok) {
            throw new IllegalArgumentException("军械桶物资不足：" + loadoutHint(unit));
        }

        switch (unit) {
            case SPEARMAN -> {
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_SWORD || st.getType() == Material.STONE_SWORD
                        || (realm.armory != null && realm.armory.identify(st) == MedievalArmory.WeaponSpec.SWISS_HALBERD), 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.SHIELD, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.LEATHER_CHESTPLATE || st.getType() == Material.CHAINMAIL_CHESTPLATE
                        || st.getType() == Material.IRON_CHESTPLATE
                        || (realm.resources != null && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.HEAVY_LEATHER)), 1);
            }
            case PAVISE_HALBERDIER -> {
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_AXE || st.getType() == Material.IRON_SWORD
                        || (realm.armory != null && realm.armory.identify(st) == MedievalArmory.WeaponSpec.SWISS_HALBERD), 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.SHIELD, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_CHESTPLATE || st.getType() == Material.CHAINMAIL_CHESTPLATE, 1);
                consumeFirstMatching(inv, paviseBackingPred, 1);
            }
            case CROSSBOWMAN -> {
                consumeFirstMatching(inv, st -> st.getType() == Material.CROSSBOW, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.ARROW, arrowsNeeded);
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_HELMET || st.getType() == Material.LEATHER_HELMET, 1);
            }
            case HANDGONNER -> {
                consumeFirstMatching(inv, gunPred, 1);
                consumeFirstMatching(inv, powderPred, 2);
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_HELMET || st.getType() == Material.CHAINMAIL_HELMET, 1);
            }
            case LANDSKNECHT -> {
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_AXE || st.getType() == Material.IRON_SWORD || st.getType() == Material.DIAMOND_SWORD, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_CHESTPLATE, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.SHIELD, 1);
            }
            case MOUNTED_KNIGHT -> {
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_SWORD || st.getType() == Material.DIAMOND_SWORD, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_CHESTPLATE || st.getType() == Material.DIAMOND_CHESTPLATE, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_HELMET || st.getType() == Material.DIAMOND_HELMET, 1);
            }
            case MOUNTED_ARBALESTER -> {
                consumeFirstMatching(inv, st -> st.getType() == Material.CROSSBOW, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.ARROW, 12);
                consumeFirstMatching(inv, st -> st.getType() == Material.LEATHER_CHESTPLATE || st.getType() == Material.CHAINMAIL_CHESTPLATE
                        || (realm.resources != null && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.HEAVY_LEATHER)), 1);
            }
            case SAPPER -> {
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_PICKAXE, 1);
                consumeFirstMatching(inv, st -> st.getType() == Material.IRON_INGOT, 1);
            }
            case FIELD_MEDIC -> {
                consumeFirstMatching(inv, salvePred, 2);
                consumeFirstMatching(inv, st -> st.getType() == Material.LEATHER_CHESTPLATE
                        || (realm.resources != null && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.BROADCLOTH_TEXTILE)), 1);
            }
        }
        consumeFirstMatching(inv, rationPred, rationsNeeded);
    }

    private static boolean hasCount(Inventory inv, Predicate<ItemStack> pred, int needed) {
        int found = 0;
        for (var st : inv.getContents()) if (st != null && !st.isEmpty() && pred.test(st)) found += st.getAmount();
        return found >= needed;
    }

    public static String loadoutHint(UnitClass u) {
        return switch (u) {
            case SPEARMAN -> "长戟/铁剑 ×1、盾牌 ×1、重鞣熟革/皮锁甲 ×1、口粮 ×2";
            case PAVISE_HALBERDIER -> "瑞士长戟/铁斧 ×1、巨盾(盾牌) ×1、铁胸甲 ×1、栋梁硬木/精纺呢绒 ×1、口粮 ×3";
            case CROSSBOWMAN -> "绞盘重弩/弩 ×1、箭矢 ×14（自由市 ×11）、铁盔/皮盔 ×1、口粮 ×2（自由市 ×1）";
            case HANDGONNER -> "黑火药火门钩铳(或精锻钢锭) ×1、助熔硝石 ×2、铁头盔 ×1、口粮 ×2";
            case LANDSKNECHT -> "瑞士长戟/铁斧/铁剑 ×1、高地铁胸甲 ×1、盾牌 ×1、口粮 ×3";
            case MOUNTED_KNIGHT -> "驯服战马 1 匹 + 骑枪/铁剑 ×1、铁胸甲 ×1、铁头盔 ×1、口粮 ×4（诸侯边领 ×3）";
            case MOUNTED_ARBALESTER -> "驯服轻马 1 匹 + 弩 ×1、箭矢 ×12、重鞣熟革/皮甲 ×1、口粮 ×3";
            case SAPPER -> "铁镐 ×1、桥路铁件/铁锭 ×1、口粮 ×2";
            case FIELD_MEDIC -> "修院草药膏 ×2、精纺呢绒/皮胸甲 ×1、口粮 ×2";
        };
    }

    private Mannequin spawnSoldierEntity(Location loc, int troopId, String commander, String polity,
                                         UnitClass unitClass, boolean standardBearer, boolean isLevy) throws SQLException {
        String heraldry = polity == null ? realm.display(commander) : s.safeTitleName(polity, realm.display(commander));
        double hpMult = (realm != null && realm.ecologies != null) ? realm.ecologies.unitHpMultiplier(polity, unitClass) : 1.0;
        if (isLevy) hpMult *= 0.85;
        double effectiveMaxHp = Math.round(unitClass.maxHp * hpMult * 10.0) / 10.0;
        String rankTag = isLevy ? "民兵·" : (standardBearer ? "旗手·" : "");
        return realm.world.spawn(loc, Mannequin.class, e -> {
            e.setPersistent(true);
            e.setImmovable(false);
            e.setInvulnerable(false);
            e.setCollidable(true);
            e.setDescription(null);
            e.customName(Component.text("[" + heraldry + "] " + rankTag + unitClass.label,
                    standardBearer ? NamedTextColor.GOLD : (isLevy ? NamedTextColor.GREEN : NamedTextColor.AQUA)));
            e.setCustomNameVisible(standardBearer);
            NpcSkins.apply(e, unitClass == UnitClass.MOUNTED_KNIGHT || unitClass == UnitClass.LANDSKNECHT
                    || unitClass == UnitClass.PAVISE_HALBERDIER ? "steward" : "freight");
            var hp = e.getAttribute(Attribute.MAX_HEALTH);
            if (hp != null) hp.setBaseValue(effectiveMaxHp);
            e.setHealth(effectiveMaxHp);
            var pdc = e.getPersistentDataContainer();
            pdc.set(troopIdKey, PersistentDataType.INTEGER, troopId);
            pdc.set(commanderKey, PersistentDataType.STRING, commander);
            pdc.set(unitClassKey, PersistentDataType.STRING, unitClass.name());
            equipVisualGear(e, unitClass, standardBearer);
        });
    }

    private void equipVisualGear(Mannequin e, UnitClass unitClass, boolean standardBearer) {
        var eq = e.getEquipment();
        switch (unitClass) {
            case SPEARMAN -> {
                eq.setItemInMainHand(realm.armory != null ? realm.armory.createWeapon(MedievalArmory.WeaponSpec.SWISS_HALBERD) : new ItemStack(Material.IRON_SWORD));
                eq.setItemInOffHand(new ItemStack(Material.SHIELD));
                eq.setChestplate(new ItemStack(Material.CHAINMAIL_CHESTPLATE));
                eq.setHelmet(new ItemStack(standardBearer ? GOLDEN_BANNERS_SAFE() : Material.LEATHER_HELMET));
            }
            case PAVISE_HALBERDIER -> {
                eq.setItemInMainHand(realm.armory != null ? realm.armory.createWeapon(MedievalArmory.WeaponSpec.SWISS_HALBERD) : new ItemStack(Material.IRON_AXE));
                eq.setItemInOffHand(new ItemStack(Material.SHIELD));
                eq.setHelmet(new ItemStack(standardBearer ? GOLDEN_BANNERS_SAFE() : Material.IRON_HELMET));
                eq.setChestplate(new ItemStack(Material.IRON_CHESTPLATE));
                eq.setLeggings(new ItemStack(Material.CHAINMAIL_LEGGINGS));
                eq.setBoots(new ItemStack(Material.IRON_BOOTS));
            }
            case CROSSBOWMAN -> {
                eq.setItemInMainHand(realm.armory != null ? realm.armory.createWeapon(MedievalArmory.WeaponSpec.WINDLASS_ARBALEST) : new ItemStack(Material.CROSSBOW));
                eq.setHelmet(new ItemStack(standardBearer ? GOLDEN_BANNERS_SAFE() : Material.IRON_HELMET));
                eq.setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
            }
            case HANDGONNER -> {
                eq.setItemInMainHand(realm.armory != null ? realm.armory.createWeapon(MedievalArmory.WeaponSpec.ARQUEBUS_HANDGONNE) : new ItemStack(Material.SPYGLASS));
                eq.setHelmet(new ItemStack(standardBearer ? GOLDEN_BANNERS_SAFE() : Material.IRON_HELMET));
                eq.setChestplate(new ItemStack(Material.CHAINMAIL_CHESTPLATE));
            }
            case LANDSKNECHT -> {
                eq.setItemInMainHand(realm.armory != null ? realm.armory.createWeapon(MedievalArmory.WeaponSpec.SWISS_HALBERD) : new ItemStack(Material.IRON_AXE));
                eq.setItemInOffHand(new ItemStack(Material.SHIELD));
                eq.setHelmet(new ItemStack(standardBearer ? GOLDEN_BANNERS_SAFE() : Material.IRON_HELMET));
                eq.setChestplate(new ItemStack(Material.IRON_CHESTPLATE));
                eq.setBoots(new ItemStack(Material.IRON_BOOTS));
            }
            case MOUNTED_KNIGHT -> {
                eq.setItemInMainHand(realm.armory != null ? realm.armory.createWeapon(MedievalArmory.WeaponSpec.COUCHED_LANCE) : new ItemStack(Material.DIAMOND_SWORD));
                eq.setItemInOffHand(new ItemStack(Material.SHIELD));
                eq.setHelmet(new ItemStack(standardBearer ? GOLDEN_BANNERS_SAFE() : Material.IRON_HELMET));
                eq.setChestplate(new ItemStack(Material.IRON_CHESTPLATE));
                eq.setLeggings(new ItemStack(Material.IRON_LEGGINGS));
                eq.setBoots(new ItemStack(Material.IRON_BOOTS));
            }
            case MOUNTED_ARBALESTER -> {
                eq.setItemInMainHand(new ItemStack(Material.CROSSBOW));
                eq.setHelmet(new ItemStack(standardBearer ? GOLDEN_BANNERS_SAFE() : Material.CHAINMAIL_HELMET));
                eq.setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
                eq.setBoots(new ItemStack(Material.LEATHER_BOOTS));
            }
            case SAPPER -> {
                eq.setItemInMainHand(new ItemStack(Material.IRON_PICKAXE));
                eq.setHelmet(new ItemStack(Material.IRON_HELMET));
                eq.setChestplate(new ItemStack(Material.CHAINMAIL_CHESTPLATE));
            }
            case FIELD_MEDIC -> {
                eq.setItemInMainHand(new ItemStack(Material.GLISTERING_MELON_SLICE));
                eq.setItemInOffHand(new ItemStack(Material.SHIELD));
                eq.setHelmet(new ItemStack(standardBearer ? GOLDEN_BANNERS_SAFE() : Material.GOLDEN_HELMET));
                eq.setChestplate(new ItemStack(Material.LEATHER_CHESTPLATE));
            }
        }
    }

    private static Material GOLDEN_BANNERS_SAFE() {
        return Material.YELLOW_BANNER;
    }

    public void boostNearbyMorale(Location center, double radius) {
        long until = System.currentTimeMillis() + 180_000L;
        for (Mannequin m : center.getWorld().getNearbyEntitiesByType(Mannequin.class, center, radius)) {
            Integer id = m.getPersistentDataContainer().get(troopIdKey, PersistentDataType.INTEGER);
            if (id != null) {
                moraleBoostUntil.put(id, until);
                m.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, m.getLocation().add(0, 1.5, 0), 4, 0.25, 0.25, 0.25);
            }
        }
    }

    public void cycleOrder(Player p) {
        Order next = activeOrders.getOrDefault(p.getUniqueId(), Order.FOLLOW_CHARGE).next();
        activeOrders.put(p.getUniqueId(), next);
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.3f);
        p.sendActionBar(Component.text("军号预选阵法：【" + next.label + "】 —— " + next.summary + "（右键吹响布阵）", NamedTextColor.GOLD));
    }

    public String commanderOfEntity(Entity e) {
        if (e == null) return null;
        if (e instanceof Projectile proj && proj.getPersistentDataContainer().has(boltOwnerKey, PersistentDataType.STRING)) {
            return proj.getPersistentDataContainer().get(boltOwnerKey, PersistentDataType.STRING);
        }
        return e.getPersistentDataContainer().get(commanderKey, PersistentDataType.STRING);
    }

    public void blowCommandHorn(Player p) {
        if (p.hasCooldown(Material.GOAT_HORN)) return;
        p.setCooldown(Material.GOAT_HORN, 35);
        Order order = activeOrders.computeIfAbsent(p.getUniqueId(), k -> Order.FOLLOW_CHARGE);
        rallyAnchors.put(p.getUniqueId(), p.getLocation().clone());
        boostNearbyMorale(p.getLocation(), 24.0);
        int ralliedMorale = 100;
        if (realm != null && realm.captivity != null) {
            ralliedMorale = realm.captivity.applyMoraleShock(p.getUniqueId().toString(), NobleCaptivityAndMorale.MoraleShock.WARHORN_RALLY);
        }
        p.getWorld().playSound(p.getLocation(), Sound.ITEM_GOAT_HORN_SOUND_2, 1.8f, 1.0f);
        p.getWorld().spawnParticle(Particle.NOTE, p.getLocation().add(0, 1.9, 0), 14, 0.4, 0.3, 0.4);
        try {
            int count = activeCount(p.getUniqueId().toString());
            p.sendActionBar(Component.text("◆ 号角震野 · 麾下 " + count + " 卒变阵：【" + order.label + "】（战地士气 " + ralliedMorale + "/100）！", NamedTextColor.GOLD));
        } catch (SQLException ignored) { }
    }

    private static String pairKey(String a, String b) {
        return a.compareTo(b) <= 0 ? (a + "|" + b) : (b + "|" + a);
    }

    private void refreshWarMatrixIfNeeded() {
        long now = System.currentTimeMillis();
        if (now < warCacheValidUntil) return;
        warCacheValidUntil = now + 2500L;
        warPairCache.clear();
        try {
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='campaign_war'") != null) {
                try (var q = s.sql("""
                    SELECT DISTINCT ta.seal, tb.seal
                    FROM campaign_war w
                    JOIN campaign_ally aa ON aa.war_id=w.id
                    JOIN campaign_ally ab ON ab.war_id=w.id
                    JOIN title ta ON (ta.id=aa.polity OR ta.parent=aa.polity)
                    JOIN title tb ON (tb.id=ab.polity OR tb.parent=ab.polity)
                    WHERE w.state='交战中' AND aa.side<>ab.side AND ta.seal IS NOT NULL AND tb.seal IS NOT NULL""");
                     var r = q.executeQuery()) {
                    while (r.next()) {
                        String a = r.getString(1), b = r.getString(2);
                        if (!a.equals(b)) warPairCache.add(pairKey(a, b));
                    }
                }
            }
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feud'") != null) {
                try (var q = s.sql("""
                    SELECT DISTINCT ta.seal, tb.seal FROM feud f
                    JOIN title ta ON (ta.id=f.attacker OR ta.parent=f.attacker)
                    JOIN title tb ON (tb.id=f.defender OR tb.parent=f.defender)
                    WHERE f.state IN ('争夺中','反向诉求','待开场','预告') AND ta.seal IS NOT NULL AND tb.seal IS NOT NULL""");
                     var r = q.executeQuery()) {
                    while (r.next()) {
                        String a = r.getString(1), b = r.getString(2);
                        if (!a.equals(b)) warPairCache.add(pairKey(a, b));
                    }
                }
                try (var q = s.sql("""
                    SELECT DISTINCT la.actor, lb.actor FROM feud f
                    JOIN levy la ON la.feud=f.id JOIN levy lb ON lb.feud=f.id
                    WHERE f.state IN ('争夺中','反向诉求','待开场','预告') AND la.side<>lb.side""");
                     var r = q.executeQuery()) {
                    while (r.next()) {
                        String a = r.getString(1), b = r.getString(2);
                        if (a != null && b != null && !a.equals(b)) warPairCache.add(pairKey(a, b));
                    }
                }
            }
        } catch (SQLException ignored) { }
    }

    public boolean areAtActiveWar(String cmdA, String cmdB) {
        if (cmdA == null || cmdB == null || cmdA.equals(cmdB)) return false;
        if (realm == null) {
            warCacheValidUntil = 0L;
        }
        refreshWarMatrixIfNeeded();
        return warPairCache.contains(pairKey(cmdA, cmdB));
    }

    private void tickBattlefield() {
        if (Bukkit.getOnlinePlayers().isEmpty()) return;
        try {
            if (!s.ready()) return;
            ensureRosterLoaded();
            if (rosterCache.isEmpty()) return;
            refreshWarMatrixIfNeeded();

            battleSubTick++;
            int phase = battleSubTick & 1;

            battleGrid.clear();
            record ResolvedSoldier(ActiveTroop troop, Mannequin entity, int classIndex) {}
            var resolved = new ArrayList<ResolvedSoldier>(rosterCache.size());
            var classCounters = new HashMap<String, Integer>();

            for (ActiveTroop tr : rosterCache.values()) {
                Entity ent = Bukkit.getEntity(tr.entityUuid());
                if (!(ent instanceof Mannequin soldier) || !soldier.isValid()) continue;
                Location loc = soldier.getLocation();
                battleGrid.insert(tr.id(), tr.commander(), loc.getX(), loc.getY(), loc.getZ(), soldier);
                String cKey = tr.commander() + ":" + tr.unitClass().ordinal();
                int cIdx = classCounters.merge(cKey, 1, Integer::sum) - 1;
                if ((tr.id() & 1) == phase) {
                    resolved.add(new ResolvedSoldier(tr, soldier, cIdx));
                }
            }

            int syntheticPlayerId = -1;
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.getWorld() != realm.world || online.isDead()) continue;
                if (online.getGameMode() != GameMode.SURVIVAL && online.getGameMode() != GameMode.ADVENTURE) continue;
                Location pl = online.getLocation();
                battleGrid.insert(syntheticPlayerId--, online.getUniqueId().toString(), pl.getX(), pl.getY(), pl.getZ(), online);
            }

            for (int i = 0, n = resolved.size(); i < n; i++) {
                var rs = resolved.get(i);
                stepSoldier(rs.troop(), rs.classIndex(), rs.entity());
            }
        } catch (Exception ex) {
            realm.plugin.getLogger().log(Level.FINE, "大规模军阵步进跳过", ex);
        }
    }

    private void stepSoldier(ActiveTroop tr, int classIndex, Mannequin soldier) {
        UUID cmdUuid;
        try { cmdUuid = UUID.fromString(tr.commander()); } catch (IllegalArgumentException e) { return; }
        Player cmd = Bukkit.getPlayer(cmdUuid);
        Order order = activeOrders.getOrDefault(cmdUuid, Order.FOLLOW_CHARGE);
        Location anchor = rallyAnchors.get(cmdUuid);
        if (order == Order.FOLLOW_CHARGE && cmd != null && cmd.getWorld() == realm.world) {
            anchor = cmd.getLocation();
        }
        LivingEntity mover = soldier.getVehicle() instanceof LivingEntity mount ? mount : soldier;
        UnitClass unit = tr.unitClass();
        Location curLoc = soldier.getLocation();

        double supplyMult = realm.campaigns != null
                ? realm.campaigns.supplyCombatMultiplier(tr.commander(), curLoc.getBlockX() >> 4, curLoc.getBlockZ() >> 4)
                : 1.0;
        double effectiveSpeed = supplyMult < 1.0 ? unit.moveSpeed * 0.78 : unit.moveSpeed;

        // Check anti-cavalry caltrops / chevaux-de-frise hazard for mounted soldiers!
        if (mover instanceof AbstractHorse horse && realm.siege != null) {
            realm.siege.checkCavalryBarricadeHazard(horse, tr.commander());
        }

        // Field Medic O(1) battlefield triage & morale aura
        if (unit == UnitClass.FIELD_MEDIC && ((battleSubTick >> 1) + tr.id()) % 4 == 0) {
            var wounded = battleGrid.findNearestWoundedAlly(curLoc.getX(), curLoc.getY(), curLoc.getZ(),
                    tr.id(), tr.commander(), 8.5, ally -> {
                        var attr = ally.getAttribute(Attribute.MAX_HEALTH);
                        double max = attr == null ? 20.0 : attr.getValue();
                        return !ally.isDead() && ally.getHealth() < max - 1.5;
                    });
            if (wounded != null) {
                LivingEntity patient = wounded.payload();
                var attr = patient.getAttribute(Attribute.MAX_HEALTH);
                double max = attr == null ? 20.0 : attr.getValue();
                soldier.swingMainHand();
                patient.setHealth(Math.min(max, patient.getHealth() + 4.5 * supplyMult));
                if (wounded.id() > 0) {
                    moraleBoostUntil.put(wounded.id(), System.currentTimeMillis() + 45_000L);
                }
                realm.world.spawnParticle(Particle.HEART, patient.getLocation().add(0, 1.5, 0), 3, 0.25, 0.2, 0.25);
                realm.world.playSound(curLoc, Sound.ITEM_HONEY_BOTTLE_DRINK, 0.65f, 1.2f);
            }
        }

        if (order == Order.ASSAULT_GATE && realm.siege != null && unit != UnitClass.FIELD_MEDIC) {
            Location gateLoc = realm.siege.nearestHostileGate(curLoc, tr.commander(), 26.0);
            if (gateLoc != null) {
                double distSq = mover.getLocation().distanceSquared(gateLoc);
                if (distSq > 6.25) {
                    navigation.toward(mover, gateLoc, effectiveSpeed);
                } else {
                    soldier.swingMainHand();
                    int baseBreak = unit == UnitClass.SAPPER ? 15 : (unit == UnitClass.PAVISE_HALBERDIER ? 7 : 5);
                    int dmg = (int) Math.round(baseBreak * supplyMult);
                    realm.siege.damageGateAt(gateLoc, tr.commander(), Math.max(1, dmg));
                }
                return;
            }
        }

        double scanRadius = unit.isRangedClass() ? 24.0 : 18.0;
        var hit = battleGrid.findNearestHostile(curLoc.getX(), curLoc.getY(), curLoc.getZ(),
                tr.id(), tr.commander(), scanRadius, this::areAtActiveWar);
        LivingEntity target = hit != null ? hit.payload() : null;

        if (target != null && !target.isDead()) {
            double dist = curLoc.distance(target.getLocation());
            Vector aim = target.getEyeLocation().subtract(soldier.getEyeLocation()).toVector();
            Location look = curLoc.clone().setDirection(aim);
            soldier.setRotation(look.getYaw(), look.getPitch());

            // 1. Mounted Arbalester kiting maneuver: pull back while firing if slow melee infantry closes within 7 blocks!
            if (unit == UnitClass.MOUNTED_ARBALESTER && dist <= unit.attackRange) {
                if (dist < 7.0 && !(target.getVehicle() instanceof AbstractHorse)) {
                    Vector retreat = curLoc.toVector().subtract(target.getLocation().toVector()).setY(0);
                    if (retreat.lengthSquared() > 0.01) {
                        retreat.normalize().multiply(5.0);
                        navigation.toward(mover, curLoc.clone().add(retreat), effectiveSpeed);
                    }
                }
                if (dist >= 2.8 && ((battleSubTick >> 1) + tr.id()) % 4 == 0) {
                    soldier.swingMainHand();
                    Arrow bolt = soldier.launchProjectile(Arrow.class, aim.normalize().multiply(2.2));
                    bolt.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
                    bolt.setDamage(bolt.getDamage() * 0.92 * supplyMult);
                    bolt.getPersistentDataContainer().set(boltOwnerKey, PersistentDataType.STRING, tr.commander());
                    realm.world.playSound(curLoc, Sound.ITEM_CROSSBOW_SHOOT, 0.7f, 1.05f);
                }
                return;
            }

            // 2. Foot Crossbowman volley
            if (unit == UnitClass.CROSSBOWMAN && dist <= unit.attackRange && dist >= 3.2) {
                if (((battleSubTick >> 1) + tr.id()) % 4 == 0) {
                    soldier.swingMainHand();
                    Arrow bolt = soldier.launchProjectile(Arrow.class, aim.normalize().multiply(2.35));
                    bolt.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
                    bolt.setPierceLevel(1);
                    bolt.setDamage(bolt.getDamage() * supplyMult);
                    bolt.getPersistentDataContainer().set(boltOwnerKey, PersistentDataType.STRING, tr.commander());
                    realm.world.playSound(curLoc, Sound.ITEM_CROSSBOW_SHOOT, 0.75f, 0.85f);
                }
                return;
            }

            // 3. Black-Powder Handgonner thunderous armor-piercing volley
            if (unit == UnitClass.HANDGONNER && dist <= unit.attackRange && dist >= 3.0) {
                if (((battleSubTick >> 1) + tr.id()) % 6 == 0) {
                    soldier.swingMainHand();
                    Location muzzle = soldier.getEyeLocation().add(aim.clone().normalize().multiply(0.7));
                    realm.world.playSound(muzzle, Sound.ENTITY_GENERIC_EXPLODE, 0.9f, 1.5f);
                    realm.world.spawnParticle(Particle.FLAME, muzzle, 8, 0.1, 0.1, 0.1, 0.02);
                    realm.world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, muzzle, 12, 0.2, 0.15, 0.2, 0.015);
                    executeHandgonneShot(tr, soldier, target, supplyMult);
                }
                return;
            }

            if (dist <= unit.attackRange) {
                executeMeleeClash(tr, order, soldier, mover, target, supplyMult);
                return;
            }

            if (order != Order.HOLD_SHIELDWALL && order != Order.VOLLEY_STAND && unit != UnitClass.FIELD_MEDIC) {
                navigation.toward(mover, target.getLocation(), effectiveSpeed);
                return;
            }
        }

        if (anchor != null && anchor.getWorld() == realm.world) {
            double[] offset = computeFormationOffset(order, unit, classIndex, anchor.getYaw());
            Location slot = anchor.clone().add(offset[0], 0, offset[1]);
            double dSq = mover.getLocation().distanceSquared(slot);
            if (dSq > 1.8 && dSq < 3600) {
                navigation.toward(mover, slot, effectiveSpeed);
            }
        }
    }

    private void executeHandgonneShot(ActiveTroop tr, Mannequin shooter, LivingEntity target, double supplyMult) {
        UnitClass defClass = resolveTargetUnitClass(target);
        boolean defMounted = target.getVehicle() instanceof AbstractHorse;
        boolean highMorale = moraleBoostUntil.getOrDefault(tr.id(), 0L) > System.currentTimeMillis();
        double dmg = computeTacticalDamage(UnitClass.HANDGONNER, defClass, defMounted, false, false, highMorale) * supplyMult;
        if (realm != null && realm.ecologies != null && tr.polity() != null) {
            try { dmg *= realm.ecologies.unitDamageMultiplier(tr.polity(), UnitClass.HANDGONNER); } catch (SQLException ignored) { }
        }
        target.damage(dmg, shooter);
        if (target.getVehicle() instanceof Horse horse && horse.getInventory().getArmor() == null) {
            horse.removePassenger(target);
        }
    }

    private UnitClass resolveTargetUnitClass(LivingEntity target) {
        if (target instanceof Mannequin other) {
            String rawCls = other.getPersistentDataContainer().get(unitClassKey, PersistentDataType.STRING);
            if (rawCls != null) return UnitClass.parse(rawCls);
        }
        return UnitClass.LANDSKNECHT;
    }

    private void executeMeleeClash(ActiveTroop tr, Order order, Mannequin soldier,
                                   LivingEntity mover, LivingEntity target, double supplyMult) {
        UnitClass attackerClass = tr.unitClass();
        UnitClass defenderClass = resolveTargetUnitClass(target);
        boolean defenderBraced = false;
        if (target instanceof Mannequin other) {
            String otherCmd = other.getPersistentDataContainer().get(commanderKey, PersistentDataType.STRING);
            if (otherCmd != null) {
                try {
                    defenderBraced = activeOrders.get(UUID.fromString(otherCmd)) == Order.HOLD_SHIELDWALL;
                } catch (IllegalArgumentException ignored) { }
            }
        } else if (target instanceof Player vp) {
            defenderBraced = vp.isBlocking();
        }
        boolean defenderMounted = target.getVehicle() instanceof AbstractHorse;
        boolean attackerCharging = attackerClass == UnitClass.MOUNTED_KNIGHT
                && soldier.getVehicle() instanceof AbstractHorse
                && mover.getVelocity().clone().setY(0).length() >= 0.12;
        boolean highMorale = moraleBoostUntil.getOrDefault(tr.id(), 0L) > System.currentTimeMillis();

        double dmg = computeTacticalDamage(attackerClass, defenderClass, defenderMounted, defenderBraced, attackerCharging, highMorale)
                * supplyMult;
        if (realm != null && realm.ecologies != null && tr.polity() != null) {
            try { dmg *= realm.ecologies.unitDamageMultiplier(tr.polity(), attackerClass); } catch (SQLException ignored) { }
        }
        if (realm != null && realm.workshops != null) {
            try { dmg *= realm.workshops.evaluateUnitSustainment(tr.commander(), tr.manor(), attackerClass).combatMultiplier(); }
            catch (SQLException ignored) { }
        }
        soldier.swingMainHand();
        target.damage(dmg, soldier);

        if ((attackerClass == UnitClass.SPEARMAN || attackerClass == UnitClass.PAVISE_HALBERDIER)
                && order == Order.HOLD_SHIELDWALL && defenderMounted) {
            Entity mount = target.getVehicle();
            if (mount != null) {
                mount.setVelocity(new Vector(0, 0, 0));
                if (dmg >= 11.0) mount.removePassenger(target);
            }
            realm.world.playSound(target.getLocation(), Sound.ITEM_TRIDENT_HIT, 0.9f, 0.9f);
        } else {
            realm.world.playSound(soldier.getLocation(), Sound.ENTITY_PLAYER_ATTACK_STRONG, 0.65f, 1.0f);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onFriendlyFireAndPaviseShield(EntityDamageByEntityEvent e) {
        if (realm == null || e.getEntity().getWorld() != realm.world) return;
        String victimCmd = null;
        UnitClass victimClass = null;
        if (e.getEntity() instanceof Mannequin m) {
            victimCmd = m.getPersistentDataContainer().get(commanderKey, PersistentDataType.STRING);
            String cls = m.getPersistentDataContainer().get(unitClassKey, PersistentDataType.STRING);
            if (cls != null) victimClass = UnitClass.parse(cls);
        } else if (e.getEntity() instanceof Player p) {
            victimCmd = p.getUniqueId().toString();
        }
        if (victimCmd == null) return;

        String attackerCmd = null;
        if (e.getDamager() instanceof Player ap) {
            attackerCmd = ap.getUniqueId().toString();
        } else if (e.getDamager() instanceof Mannequin am) {
            attackerCmd = am.getPersistentDataContainer().get(commanderKey, PersistentDataType.STRING);
        } else if (e.getDamager() instanceof Projectile proj) {
            attackerCmd = proj.getPersistentDataContainer().get(boltOwnerKey, PersistentDataType.STRING);
        }
        if (attackerCmd != null && attackerCmd.equals(victimCmd)) {
            e.setCancelled(true);
            return;
        }
        // Pavise Halberdier great-shield absorbs 55% of all incoming projectile/arrow fire!
        if (victimClass == UnitClass.PAVISE_HALBERDIER && e.getDamager() instanceof Projectile) {
            e.setDamage(e.getDamage() * 0.45);
            e.getEntity().getWorld().playSound(e.getEntity().getLocation(), Sound.ITEM_SHIELD_BLOCK, 0.7f, 1.1f);
        }
    }

    @EventHandler
    public void onSoldierFallen(EntityDeathEvent e) {
        if (realm == null || !(e.getEntity() instanceof Mannequin m)) return;
        Integer troopId = m.getPersistentDataContainer().get(troopIdKey, PersistentDataType.INTEGER);
        if (troopId == null) return;
        e.getDrops().clear();
        e.setDroppedExp(0);
        try {
            ActiveTroop cached = rosterCache.remove(troopId);
            String cmd = cached != null ? cached.commander() : s.value("SELECT commander FROM retinue_troop WHERE id=?", troopId);
            String manor = cached != null ? cached.manor() : s.value("SELECT manor FROM retinue_troop WHERE id=?", troopId);
            UnitClass cls = cached != null ? cached.unitClass() : UnitClass.parse(s.value("SELECT unit_class FROM retinue_troop WHERE id=?", troopId));
            boolean isLevy = cached != null ? cached.isLevy() : s.number("SELECT is_levy FROM retinue_troop WHERE id=?", troopId) != 0;

            s.update("UPDATE retinue_troop SET alive=0 WHERE id=?", troopId);
            if (isLevy && manor != null) {
                s.update("UPDATE manor SET residents=max(60, residents-5) WHERE id=?", manor);
            }
            moraleBoostUntil.remove(troopId);

            if (realm.campaigns != null) {
                String killerCmd = null;
                Entity lastDamager = m.getLastDamageCause() instanceof EntityDamageByEntityEvent ede ? ede.getDamager() : e.getEntity().getKiller();
                if (lastDamager instanceof Player kp) killerCmd = kp.getUniqueId().toString();
                else if (lastDamager instanceof Mannequin km) killerCmd = km.getPersistentDataContainer().get(commanderKey, PersistentDataType.STRING);
                else if (lastDamager instanceof Projectile proj) killerCmd = proj.getPersistentDataContainer().get(boltOwnerKey, PersistentDataType.STRING);
                Location dl = m.getLocation();
                realm.campaigns.recordBattleCasualty(killerCmd, cmd, cls, dl.getBlockX() >> 4, dl.getBlockZ() >> 4);
            }

            if (cmd != null) {
                Player p = Bukkit.getPlayer(UUID.fromString(cmd));
                if (p != null) {
                    p.sendActionBar(Component.text("◆ 阵亡通报：麾下【" + (isLevy ? "民兵·" : "") + cls.label + "】(#" + troopId
                            + ") 战死沙场！", NamedTextColor.RED));
                }
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(ignoreCancelled = true)
    public void onSoldierInteract(PlayerInteractEntityEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || !(e.getRightClicked() instanceof Mannequin soldier)) return;
        Integer troopId = soldier.getPersistentDataContainer().get(troopIdKey, PersistentDataType.INTEGER);
        if (troopId == null) return;
        Player p = e.getPlayer();
        String cmd = soldier.getPersistentDataContainer().get(commanderKey, PersistentDataType.STRING);
        if (!p.getUniqueId().toString().equals(cmd)) return;
        e.setCancelled(true);

        ItemStack held = p.getInventory().getItemInMainHand();
        boolean preserved = realm.climate != null && realm.climate.isPreservedRation(held);
        if (held.getType() == Material.BREAD || preserved) {
            var maxAttr = soldier.getAttribute(Attribute.MAX_HEALTH);
            double max = maxAttr == null ? 28.0 : maxAttr.getValue();
            if (soldier.getHealth() >= max - 0.1) {
                p.sendActionBar(Component.text("该士卒体力充沛（" + Math.round(soldier.getHealth()) + "/" + Math.round(max) + "）"));
                return;
            }
            held.subtract();
            soldier.setHealth(Math.min(max, soldier.getHealth() + (preserved ? 18.0 : 9.0)));
            if (preserved) moraleBoostUntil.put(troopId, System.currentTimeMillis() + 60_000L);
            realm.world.playSound(soldier.getLocation(), Sound.ENTITY_GENERIC_EAT, 0.9f, 1.0f);
            p.sendActionBar(Component.text("犒军进食 · 士卒体力恢复至 " + Math.round(soldier.getHealth()) + "/" + Math.round(max)
                    + (preserved ? "（盐腌军粮提振士气 60 秒）" : "")));
            return;
        }

        if (p.isSneaking() && held.isEmpty()) {
            try {
                String manorId = s.value("SELECT manor FROM retinue_troop WHERE id=? AND alive=1", troopId);
                if (manorId == null) return;
                boolean isLevy = s.number("SELECT is_levy FROM retinue_troop WHERE id=?", troopId) != 0;
                var m = realm.manors.register.manor(manorId);
                if (!m.estate().contains(soldier.getLocation().getBlockX(), soldier.getLocation().getBlockZ())) {
                    p.sendActionBar(Component.text("须将士卒带回原籍【" + m.name() + "】院界内，方可解甲归田"));
                    return;
                }
                s.atomic(() -> {
                    s.update("UPDATE retinue_troop SET alive=0 WHERE id=?", troopId);
                    if (!isLevy) {
                        s.update("UPDATE manor SET residents=residents+? WHERE id=?", RESIDENTS_PER_SOLDIER, manorId);
                    }
                    return null;
                });
                rosterCache.remove(troopId);
                if (soldier.getVehicle() != null) soldier.getVehicle().getPersistentDataContainer().remove(troopIdKey);
                soldier.remove();
                realm.changed();
                p.sendActionBar(Component.text("士卒 #" + troopId + " 已解甲归田，重归 " + m.name() + " 耕作"));
            } catch (SQLException ex) {
                p.sendActionBar(Component.text("解甲归田核账失败"));
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBarracksBannerInspect(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();
        if (b.getWorld() != realm.world || !Tag.BANNERS.isTagged(b.getType())) return;
        Block barrel = b.getRelative(BlockFace.DOWN).getType() == Material.BARREL ? b.getRelative(BlockFace.DOWN) : null;
        if (barrel == null) return;
        try {
            String manor = s.value("SELECT manor FROM barracks WHERE x=? AND y=? AND z=?", barrel.getX(), barrel.getY(), barrel.getZ());
            if (manor != null) {
                e.setCancelled(true);
                openBarracksDialog(e.getPlayer(), manor);
            }
        } catch (SQLException ignored) { }
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        if (a.length == 1) {
            String manor = realm.solePersonalManor(p);
            if (manor != null) openBarracksDialog(p, manor);
            else openGeneralRoster(p);
            return;
        }
        String manorId = a[1];
        if (a.length == 3 && a[2].equals("设营")) {
            registerBarracks(p, manorId);
            openBarracksDialog(p, manorId);
            return;
        }
        if (a.length == 3 && a[2].equals("动员民兵")) {
            mobilizeEmergencyMilitia(p, manorId);
            openBarracksDialog(p, manorId);
            return;
        }
        if (a.length == 4 && a[2].equals("募兵")) {
            recruit(p, manorId, UnitClass.parse(a[3]));
            openBarracksDialog(p, manorId);
            return;
        }
        if (a.length == 4 && a[2].equals("连队")) {
            recruitCompany(p, manorId, UnitClass.parse(a[3]));
            openBarracksDialog(p, manorId);
            return;
        }
        openBarracksDialog(p, manorId);
    }

    private void openGeneralRoster(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("麾下平时常备亲卫　" + activeStandingCount(actor) + " / " + maxRetinueCap(actor)
                + " 卒　｜　战时野战总军团上限　" + activeCount(actor) + " / " + maxFieldArmyCap(actor) + " 卒"));
        body.add(text("九大中世纪合成兵种与百人会战：采用 4×4 空间哈希战场网格支撑数百实体同屏 20 TPS 会战！涵盖长矛、巨盾重戟、国土佣仆、重弩、黑火药火门枪、重装骑士、游骑弩手、攻城工兵与随军医侣！"));
        for (String home : realm.diplomacy.column("SELECT id FROM manor WHERE owner=? ORDER BY id", actor)) {
            buttons.add(command("庄园兵营 · " + realm.manors.register.manor(home).name(), "realm retinue " + home));
        }
        buttons.add(command("领土战役与粮道", "realm war"));
        buttons.add(command("七大攻城与城防器械", "realm siege"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "九大兵种连队、军阵与战时总动员", body, List.of(), buttons, 2);
    }

    private void openBarracksDialog(Player p, String manorId) throws SQLException {
        String actor = p.getUniqueId().toString();
        var m = realm.manors.register.manor(manorId);
        boolean hasBar = s.number("SELECT count(*) FROM barracks WHERE manor=?", manorId) > 0;
        int cellars = s.number("SELECT count(*) FROM granary_cellar WHERE manor=?", manorId);
        String localTitle = s.owner(m.x() >> 4, m.z() >> 4);
        int ctrl = (localTitle != null && realm.proximity != null) ? realm.proximity.chunkControl(localTitle, m.x() >> 4, m.z() >> 4) : 80;
        int devBonus = realm.economy != null ? EconomicInfrastructure.extraMilitiaForDevelopment(
                realm.economy.effectiveDevelopmentAt(m.x() >> 4, m.z() >> 4)) : 0;
        int militiaQuota = computeManorMilitiaQuota(m.residents(), hasBar, cellars, ctrl) + (hasBar ? devBonus : 0);

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text(m.name() + "　庄丁人口 " + m.residents() + " 人　｜　常备亲卫 "
                + activeStandingCount(actor) + "/" + maxRetinueCap(actor) + " · 战时野战上限 " + activeCount(actor) + "/" + maxFieldArmyCap(actor) + " 卒"));
        body.add(text("建设耦合战时民兵额（Landsturm）：" + militiaQuota + " 卒（人口 + 兵营 + 密封粮窖 " + cellars + " 座 + 控制度 " + ctrl + "% + 开发度加成）"));
        if (!hasBar) {
            body.add(text("尚未设立兵营：请在本庄围界内放置一只木桶，上方或侧面挂上纹章旗帜，瞄准木桶点击「设立兵营军械桶」。"));
            buttons.add(command("设立眼前兵营军械桶", "realm retinue " + manorId + " 设营"));
        } else {
            for (UnitClass u : UnitClass.values()) {
                String susTag = "";
                if (realm.workshops != null) {
                    var sr = realm.workshops.evaluateUnitSustainment(actor, manorId, u);
                    susTag = " ｜ 地域维持：" + (sr.canRecruit() ? "可维持(" + Math.round(sr.combatMultiplier() * 100) + "%)" : "受限 - " + sr.note());
                }
                body.add(text("· " + u.label + "：" + loadoutHint(u) + susTag));
                buttons.add(command("单募 · " + u.label, "realm retinue " + manorId + " 募兵 " + u.name()));
                buttons.add(command("四卒连队 · " + u.label, "realm retinue " + manorId + " 连队 " + u.name()));
            }
            buttons.add(command("战时紧急动员本庄民兵 (" + militiaQuota + "卒)", "realm retinue " + manorId + " 动员民兵"));
            buttons.add(command("迁移重设兵营木桶", "realm retinue " + manorId + " 设营"));
        }
        buttons.add(command("领土战役与粮道", "realm war"));
        buttons.add(command("军团总览", "realm retinue"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "庄园兵营、九大兵种连队与民兵 · " + m.name(), body, List.of(), buttons, 2);
    }
}
