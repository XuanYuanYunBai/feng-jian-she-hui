package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * CK3-inspired bilateral Feudal Contracts, Hooks (Weak/Strong), Crown Authority (I-IV),
 * Tyranny, Breach Grievances, Prime-Time Muster Beacons and Lawful Diffidatio,
 * cross-linked with HRE Wahlkapitulation, Reichsacht, Gottesfrieden Sanctuary & Court Officers.
 */
public final class FeudalContracts {
    public enum TaxTier {
        EXEMPT("免赋", 0, -2),
        LOW("轻赋", 50, -1),
        NORMAL("常赋", 100, 0),
        HIGH("重赋", 140, 1),
        EXTORTIONATE("苛赋", 180, 2);

        public final String label;
        public final int percent;
        public final int liegeWeight;
        TaxTier(String label, int percent, int liegeWeight) {
            this.label = label;
            this.percent = percent;
            this.liegeWeight = liegeWeight;
        }
        public static TaxTier of(int level) {
            return values()[Math.clamp(level, 0, values().length - 1)];
        }
    }

    public enum LevyTier {
        EXEMPT("免役", 0, -2),
        LOW("轻役", 1, -1),
        NORMAL("常役", 2, 0),
        HIGH("重役", 3, 1),
        MASS("竭泽", 4, 2);

        public final String label;
        public final int units;
        public final int liegeWeight;
        LevyTier(String label, int units, int liegeWeight) {
            this.label = label;
            this.units = units;
            this.liegeWeight = liegeWeight;
        }
        public static LevyTier of(int level) {
            return values()[Math.clamp(level, 0, values().length - 1)];
        }
    }

    public enum Right {
        COINAGE(1, "铸币特权", "准许本领铸造通行银币，本地控制度 +10%"),
        FORTIFICATION(2, "筑城特权", "准许修筑设防关津，赋税折减 15%"),
        MARCH(4, "边侯特许", "边疆藩屏，赋税减半，守土进度 +30%"),
        COUNCIL(8, "参议席位", "保障宗主公议表决权重 +1，禁绝无故罢黜"),
        WAR_RIGHT(16, "自主开战", "高等王权下仍可对外发起合法桥税照会");

        public final int mask;
        public final String label;
        public final String summary;
        Right(int mask, String label, String summary) {
            this.mask = mask;
            this.label = label;
            this.summary = summary;
        }

        public static Right parse(String input) {
            for (var r : values()) {
                if (r.name().equalsIgnoreCase(input) || r.label.equals(input)) return r;
            }
            throw new IllegalArgumentException("未知封契特权：" + input);
        }

        public static int countBits(int mask) {
            return Integer.bitCount(mask & 31);
        }

        public static String formatMask(int mask) {
            if (mask == 0) return "无特许";
            var names = new ArrayList<String>();
            for (var r : values()) if ((mask & r.mask) != 0) names.add(r.label);
            return String.join("、", names);
        }
    }

    public enum CrownLevel {
        AUTONOMOUS(1, "自治封邦", "控制度 -5%，贵族满意度 +10，封臣可自由兴兵"),
        LIMITED(2, "有限王权", "基准均衡，帝内争端依议会调停"),
        HIGH(3, "高等王权", "控制度 +10%，禁绝无特许封臣私战，贵族满意度 -10"),
        ABSOLUTE(4, "绝对王权", "控制度 +20%，赋税 +15%，严禁私战，贵族满意度 -25");

        public final int level;
        public final String label;
        public final String summary;
        CrownLevel(int level, String label, String summary) {
            this.level = level;
            this.label = label;
            this.summary = summary;
        }
        public static CrownLevel of(int lv) {
            return values()[Math.clamp(lv, 1, 4) - 1];
        }
    }

    public record Contract(String fief, TaxTier tax, LevyTier levy, int rights, int grievance, int modifiedSeason) {
        public boolean has(Right r) { return (rights & r.mask) != 0; }
        public int effectiveTaxPercent() {
            int pct = tax.percent;
            if (has(Right.MARCH)) pct /= 2;
            if (has(Right.FORTIFICATION)) pct = pct * 85 / 100;
            return pct;
        }
        public int liegeScore() {
            return tax.liegeWeight + levy.liegeWeight - Right.countBits(rights);
        }
    }

    public record Hook(int id, String holder, String target, boolean strong, String reason, int expiresSeason, int lastUsedSeason) {}

    private final RealmStore s;
    private final RealmService realm;

    public FeudalContracts(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        s.update("""
            CREATE TABLE IF NOT EXISTS feudal_contract(
              fief TEXT PRIMARY KEY REFERENCES title(id),
              tax_tier INTEGER NOT NULL DEFAULT 2,
              levy_tier INTEGER NOT NULL DEFAULT 2,
              rights INTEGER NOT NULL DEFAULT 0,
              grievance INTEGER NOT NULL DEFAULT 0,
              modified_season INTEGER NOT NULL DEFAULT -1,
              modified_ruler TEXT)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS feudal_hook(
              id INTEGER PRIMARY KEY,
              holder TEXT NOT NULL,
              target TEXT NOT NULL,
              strong INTEGER NOT NULL DEFAULT 0,
              reason TEXT NOT NULL,
              expires_season INTEGER NOT NULL,
              last_used_season INTEGER NOT NULL DEFAULT -10,
              consumed INTEGER NOT NULL DEFAULT 0)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS crown_authority(
              polity TEXT PRIMARY KEY REFERENCES title(id),
              level INTEGER NOT NULL DEFAULT 2,
              changed_season INTEGER NOT NULL DEFAULT -1)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS ruler_tyranny(
              polity TEXT PRIMARY KEY REFERENCES title(id),
              tyranny INTEGER NOT NULL DEFAULT 0)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS feudal_grievance_log(
              id INTEGER PRIMARY KEY,
              fief TEXT NOT NULL REFERENCES title(id),
              delta INTEGER NOT NULL,
              reason TEXT NOT NULL,
              season INTEGER NOT NULL)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS muster_beacon(
              id INTEGER PRIMARY KEY,
              polity TEXT NOT NULL REFERENCES title(id),
              feud INTEGER NOT NULL,
              season INTEGER NOT NULL,
              opened_at INTEGER NOT NULL,
              state TEXT NOT NULL DEFAULT '集结中')""");
        s.update("""
            CREATE TABLE IF NOT EXISTS muster_attendance(
              beacon INTEGER REFERENCES muster_beacon(id),
              fief TEXT REFERENCES title(id),
              actor TEXT NOT NULL,
              PRIMARY KEY(beacon, fief))""");
    }

    public int currentSeason() throws SQLException {
        return s.number("SELECT v FROM setting WHERE k='season'");
    }

    public Contract contract(String fief) throws SQLException {
        var t = s.title(fief);
        require(t.parent() != null, "最高主权头衔无上级封契");
        ensureContractRow(t);
        try (var q = s.sql("SELECT tax_tier,levy_tier,rights,grievance,modified_season FROM feudal_contract WHERE fief=?", fief);
             var r = q.executeQuery()) {
            r.next();
            return new Contract(fief, TaxTier.of(r.getInt(1)), LevyTier.of(r.getInt(2)),
                    r.getInt(3), r.getInt(4), r.getInt(5));
        }
    }

    private void ensureContractRow(RealmStore.Title t) throws SQLException {
        if (s.value("SELECT fief FROM feudal_contract WHERE fief=?", t.id()) != null) return;
        int defaultRights = "march".equals(t.id()) ? Right.MARCH.mask : ("abbey".equals(t.id()) ? Right.COUNCIL.mask : 0);
        int defaultLevy = "abbey".equals(t.id()) ? 1 : 2;
        s.update("INSERT OR IGNORE INTO feudal_contract(fief,tax_tier,levy_tier,rights) VALUES(?,?,?,?)",
                t.id(), 2, defaultLevy, defaultRights);
    }

    public CrownLevel crownAuthority(String polity) throws SQLException {
        String raw = s.value("SELECT level FROM crown_authority WHERE polity=?", polity);
        return CrownLevel.of(raw == null ? 2 : Integer.parseInt(raw));
    }

    public void setCrownAuthority(String polity, String actor, int targetLevel) throws SQLException {
        require(targetLevel >= 1 && targetLevel <= 4, "王权等级须为 1–4");
        s.atomic(() -> {
            var root = s.title(polity);
            require(root.parent() == null || s.value("SELECT id FROM nation WHERE id=?", polity) != null, "仅独立领邦或帝国可颁行王权法");
            require(root.seal().equals(actor) && root.lawful().equals(actor), "须由在任法定君主颁布王权法");
            int season = currentSeason();
            String changedRaw = s.value("SELECT changed_season FROM crown_authority WHERE polity=?", polity);
            int lastChanged = changedRaw == null ? -1 : Integer.parseInt(changedRaw);
            require(lastChanged < season, "每季仅可调整一次王权法");
            CrownLevel current = crownAuthority(polity);
            require(Math.abs(targetLevel - current.level) == 1, "王权法每次仅能递进或退让一级");
            s.update("INSERT OR REPLACE INTO crown_authority VALUES(?,?,?)", polity, targetLevel, season);
            if (targetLevel > current.level && realm != null && realm.estates != null) {
                realm.estates.adjustSatisfaction(polity, EstatesLedger.Estate.NOBILITY, -10);
            }
            if ("crown".equals(polity) && targetLevel == 4
                    && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='active_wahlkapitulation'") != null) {
                ImperialEcologies eco = realm != null && realm.ecologies != null ? realm.ecologies : new ImperialEcologies(s, realm);
                eco.checkCapitulationBreach(actor, targetLevel);
            }
            s.politics.log(polity.equals("crown") ? Politics.EMPIRE : null, polity.equals("crown") ? null : polity,
                    "颁布" + CrownLevel.of(targetLevel).label);
            return null;
        });
    }

    public int tyranny(String polity) throws SQLException {
        return s.number("SELECT tyranny FROM ruler_tyranny WHERE polity=?", polity);
    }

    public void addTyranny(String polity, int delta) throws SQLException {
        int next = Math.clamp(tyranny(polity) + delta, 0, 200);
        s.update("INSERT OR REPLACE INTO ruler_tyranny VALUES(?,?)", polity, next);
    }

    public int grantHook(String holderActor, String targetActor, boolean strong, String reason) throws SQLException {
        require(holderActor != null && targetActor != null && !holderActor.equals(targetActor), "牵制双方不能为同一人");
        int season = currentSeason();
        int expires = season + (strong ? 40 : 20);
        s.update("INSERT INTO feudal_hook(holder,target,strong,reason,expires_season) VALUES(?,?,?,?,?)",
                holderActor, targetActor, strong ? 1 : 0, reason, expires);
        return s.number("SELECT last_insert_rowid()");
    }

    public List<Hook> activeHooks(String holderActor, String targetActor) throws SQLException {
        int season = currentSeason();
        var list = new ArrayList<Hook>();
        try (var q = s.sql("""
                SELECT id,holder,target,strong,reason,expires_season,last_used_season
                FROM feudal_hook WHERE holder=? AND (? IS NULL OR target=?)
                AND consumed=0 AND expires_season>? AND (strong=0 OR last_used_season+4<=?)
                ORDER BY strong DESC, id ASC""", holderActor, targetActor, targetActor, season, season);
             var r = q.executeQuery()) {
            while (r.next()) {
                list.add(new Hook(r.getInt(1), r.getString(2), r.getString(3), r.getBoolean(4),
                        r.getString(5), r.getInt(6), r.getInt(7)));
            }
        }
        return list;
    }

    public boolean consumeHook(String holderActor, String targetActor) throws SQLException {
        var hooks = activeHooks(holderActor, targetActor);
        if (hooks.isEmpty()) return false;
        var h = hooks.getFirst();
        int season = currentSeason();
        if (h.strong()) {
            s.update("UPDATE feudal_hook SET last_used_season=? WHERE id=?", season, h.id());
        } else {
            s.update("UPDATE feudal_hook SET consumed=1,last_used_season=? WHERE id=?", season, h.id());
        }
        return true;
    }

    public int claimLoanDefaultHook(String creditorActor, int loanId) throws SQLException {
        return s.atomic(() -> {
            require(s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='family_loan'") != null, "尚无家族借贷账");
            int season = currentSeason();
            String borrowerAccount = s.value("""
                SELECT bf.account FROM family_loan l
                JOIN family lf ON lf.id=l.lender AND lf.ended IS NULL
                JOIN family bf ON bf.id=l.borrower AND bf.ended IS NULL
                WHERE l.id=? AND l.state='在借' AND l.due<? AND lf.account=?""", loanId, season, creditorActor);
            require(borrowerAccount != null, "该借据尚未逾期或并非你家放贷");
            String tag = "借据逾期 #" + loanId;
            require(s.number("SELECT count(*) FROM feudal_hook WHERE holder=? AND target=? AND reason=? AND consumed=0",
                    creditorActor, borrowerAccount, tag) == 0, "已凭此逾期借据登记强牵制");
            return grantHook(creditorActor, borrowerAccount, true, tag);
        });
    }

    public Contract modifyContract(String fiefId, String actor, int newTax, int newLevy, int newRights, boolean useHook) throws SQLException {
        require(newTax >= 0 && newTax <= 4 && newLevy >= 0 && newLevy <= 4, "赋税与军役档位须在 0–4 之间");
        return s.atomic(() -> {
            var fief = s.title(fiefId);
            require(fief.parent() != null, "最高头衔无上级契书");
            var liege = s.title(fief.parent());
            boolean byLiege = actor.equals(liege.seal()) && liege.lawful().equals(liege.seal());
            boolean byVassal = actor.equals(fief.seal()) && fief.lawful().equals(fief.seal());
            require(byLiege || byVassal, "须由直属封君或封臣持印人修订封契");

            Contract before = contract(fiefId);
            int season = currentSeason();
            String rulerStamp = liege.seal() + "@" + season;
            require(!rulerStamp.equals(s.value("SELECT modified_ruler FROM feudal_contract WHERE fief=?", fiefId)),
                    "本季已修订过该份封契，须待下季再议");

            Contract proposed = new Contract(fiefId, TaxTier.of(newTax), LevyTier.of(newLevy), newRights & 31, before.grievance(), season);
            int deltaForLiege = proposed.liegeScore() - before.liegeScore();
            require(Math.abs(newTax - before.tax().ordinal()) + Math.abs(newLevy - before.levy().ordinal())
                    + Integer.bitCount(before.rights() ^ (newRights & 31)) <= 3, "单次修约最多变动三项条款");

            String polity = liege.parent() == null ? liege.id() : (s.politics.nation(liege.id()) == null ? "crown" : s.politics.nation(liege.id()));
            if (byVassal) {
                if (deltaForLiege < 0) {
                    require(useHook && consumeHook(actor, liege.seal()), "封臣单方减赋或索取特权须消耗对封君的有效把柄或恩义");
                    require(deltaForLiege >= -1, "凭单份把柄最多向封君争取一档让步");
                }
            } else {
                if (deltaForLiege > 0) {
                    boolean covered = useHook && consumeHook(actor, fief.seal());
                    int uncovered = covered ? Math.max(0, deltaForLiege - 1) : deltaForLiege;
                    if (uncovered > 0) {
                        addTyranny(polity, 20 * uncovered);
                        int grievanceGain = 30 * uncovered;
                        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='court_office'") != null
                                && s.number("SELECT count(*) FROM court_office WHERE polity=? AND role='CHANCELLOR'", polity) > 0) {
                            grievanceGain = grievanceGain * 80 / 100; // Court Chancellor smooths contract friction (-20%)
                        }
                        recordGrievance(fiefId, grievanceGain, "封君无补偿单方加征（暴政 +" + (20 * uncovered) + "）");
                        if (realm != null && realm.estates != null) {
                            realm.estates.adjustSatisfaction(polity, EstatesLedger.Estate.NOBILITY, -8 * uncovered);
                        }
                    }
                }
            }

            s.update("UPDATE feudal_contract SET tax_tier=?,levy_tier=?,rights=?,modified_season=?,modified_ruler=? WHERE fief=?",
                    newTax, newLevy, newRights & 31, season, rulerStamp, fiefId);
            s.update("INSERT INTO instrument(title,period,event) VALUES(?,coalesce((SELECT v FROM setting WHERE k='period'),1),?)",
                    fiefId, "修订封契：" + proposed.tax().label + "、" + proposed.levy().label + " · " + Right.formatMask(proposed.rights()));
            return contract(fiefId);
        });
    }

    public void recordGrievance(String fiefId, int delta, String reason) throws SQLException {
        if (s.title(fiefId).parent() == null) return;
        ensureContractRow(s.title(fiefId));
        int next = Math.clamp(s.number("SELECT grievance FROM feudal_contract WHERE fief=?", fiefId) + delta, 0, 200);
        s.update("UPDATE feudal_contract SET grievance=? WHERE fief=?", next, fiefId);
        s.update("INSERT INTO feudal_grievance_log(fief,delta,reason,season) VALUES(?,?,?,?)",
                fiefId, delta, reason, currentSeason());
    }

    /** Check whether Crown Authority, Reichsacht, Gottesfrieden & Hooks permit an internal war declaration. */
    public void verifyWarPermission(String attackerNation, String defenderNation, String actor) throws SQLException {
        boolean defenderBanned = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='reichsacht_ban'") != null
                && s.number("SELECT count(*) FROM reichsacht_ban WHERE target_polity=?", defenderNation) > 0;
        if (!defenderBanned && s.politics.member(Politics.EMPIRE, attackerNation) && s.politics.member(Politics.EMPIRE, defenderNation)) {
            CrownLevel imperialCrown = crownAuthority("crown");
            if (imperialCrown.level >= 3) {
                boolean hasWarRight = s.value("SELECT fief FROM feudal_contract WHERE fief=?", attackerNation) != null
                        && (s.number("SELECT rights FROM feudal_contract WHERE fief=?", attackerNation) & Right.WAR_RIGHT.mask) != 0;
                boolean hasHookOnEmperor = consumeHook(actor, s.title("crown").seal());
                require(hasWarRight || hasHookOnEmperor,
                        "帝国现行" + imperialCrown.label + "（永久帝国和平令），封邦私战须持有「自主开战」特权、目标处于帝国禁令（Reichsacht）之下，或对皇帝动用把柄");
            }
        }
        for (var h : activeHooks(s.title(defenderNation).seal(), actor)) {
            require(!h.strong(), "守方持有对你的强把柄（" + h.reason() + "），有效期内不得对其兴兵");
        }
        if (!defenderBanned) {
            ImperialEcologies eco = realm != null && realm.ecologies != null ? realm.ecologies : new ImperialEcologies(s, realm);
            eco.checkSanctuaryViolation(attackerNation, defenderNation);
        }
    }

    public void diffidatio(String fiefId, String actor) throws SQLException {
        s.atomic(() -> {
            var fief = s.title(fiefId);
            require(fief.parent() != null, "该领已是最高独立政体");
            require(fief.seal().equals(actor) && fief.lawful().equals(actor), "须由现任合法持印封臣本人宣告撤誓");
            require(!Set.of("流官", "收益封契").contains(fief.charter()), "流官与纯收益封契无独立撤誓权");
            var liege = s.title(fief.parent());
            String liegePolity = liege.parent() == null ? liege.id() : (s.politics.nation(liege.id()) == null ? "crown" : s.politics.nation(liege.id()));
            Contract c = contract(fiefId);
            int liegeTyranny = tyranny(liegePolity);
            require(c.grievance() >= 100 || liegeTyranny >= 60,
                    "合法撤誓须封君违约怨情达 100（现 " + c.grievance() + "）或封君暴政达 60（现 " + liegeTyranny + "）");

            String newParent = liege.parent();
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='fealty'") != null) {
                s.update("UPDATE fealty SET state='已终止' WHERE fief=? AND state<>'已终止'", fiefId);
            }
            s.update("UPDATE title SET parent=?,charter='建领公议' WHERE id=?", newParent, fiefId);
            if (s.value("SELECT title FROM fief_term WHERE title=?", fiefId) != null) {
                s.update("UPDATE fief_term SET state='合法撤誓',until=NULL WHERE title=?", fiefId);
            }
            if (newParent == null && s.value("SELECT id FROM nation WHERE id=?", fiefId) == null) {
                s.update("INSERT INTO nation VALUES(?)", fiefId);
                s.update("INSERT OR REPLACE INTO affiliation VALUES(?,?)", fiefId, fiefId);
            } else if ("crown".equals(newParent) && s.value("SELECT id FROM nation WHERE id=?", fiefId) == null) {
                s.politics.newNation(fiefId, true, false);
            }
            s.update("UPDATE feudal_contract SET grievance=0 WHERE fief=?", fiefId);
            s.update("INSERT INTO instrument(title,period,event) VALUES(?,coalesce((SELECT v FROM setting WHERE k='period'),1),?)",
                    fiefId, "因封君违约失职依法宣告撤誓（Diffidatio），解除对 " + liege.name() + " 之臣服");
            s.politics.log(Politics.EMPIRE, s.politics.nation(fiefId), fief.name() + " 凭违约怨情对 " + liege.name() + " 行使合法撤誓（Diffidatio）");
            return null;
        });
    }

    public int lightMusterBeacon(String polity, String actor, int feudId, long nowEpochSec) throws SQLException {
        return s.atomic(() -> {
            var lord = s.title(polity);
            boolean isMarshal = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='court_office'") != null
                    && actor.equals(s.value("SELECT holder FROM court_office WHERE polity=? AND role='MARSHAL'", polity));
            require((lord.seal().equals(actor) && lord.lawful().equals(actor)) || isMarshal,
                    "须由宗主国在任持印人或本邦军务元帅（Marschall）点燃守土烽火");
            String state = s.value("SELECT state FROM feud WHERE id=? AND (attacker=? OR defender=?)", feudId, polity, polity);
            require(state != null && !Set.of("结案", "和解").contains(state), "本国在该照会中无在途战事");
            int season = currentSeason();
            require(s.number("SELECT count(*) FROM muster_beacon WHERE polity=? AND feud=? AND season=?", polity, feudId, season) == 0,
                    "本季已为该战事点燃过守土烽火");
            s.update("INSERT INTO muster_beacon(polity,feud,season,opened_at) VALUES(?,?,?,?)", polity, feudId, season, nowEpochSec);
            int id = s.number("SELECT last_insert_rowid()");
            s.politics.log(null, polity, "点燃守土烽火 #" + id + "（照会 #" + feudId + "），召集各封臣依约勤王");
            return id;
        });
    }

    public void answerMusterBeacon(int beaconId, String fiefId, String actor) throws SQLException {
        s.atomic(() -> {
            String polity = s.value("SELECT polity FROM muster_beacon WHERE id=? AND state='集结中'", beaconId);
            require(polity != null, "该烽火集结令已结束或不存在");
            var fief = s.title(fiefId);
            require(polity.equals(fief.parent()) || polity.equals(s.politics.nation(fiefId)), "本领并非该宗主麾下封臣");
            require(fief.seal().equals(actor), "须由封臣持印人本人应召");
            require(s.update("INSERT OR IGNORE INTO muster_attendance VALUES(?,?,?)", beaconId, fiefId, actor) == 1, "本领已登记应召");
            recordGrievance(fiefId, -15, "响应守土烽火 #" + beaconId + "，君臣互信回升");
            return null;
        });
    }

    public void onSeasonAdvance(int newSeason) throws SQLException {
        for (var t : s.titles()) {
            if (t.parent() == null) continue;
            var liege = s.title(t.parent());
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
                int starving = s.number("""
                    SELECT count(*) FROM manor m JOIN land l ON l.x=(m.x>>4) AND l.z=(m.z>>4)
                    WHERE l.title=? AND m.shortages>=2""", t.id());
                if (starving > 0) {
                    int openRelief = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='relief'") == null ? 0
                            : s.number("SELECT count(*) FROM relief WHERE title=? AND stage=0", t.id());
                    if (openRelief > 0) {
                        recordGrievance(t.id(), 50, "辖内连季饥荒而封君 " + liege.name() + " 未予赈济或减征");
                    }
                }
            }
        }
        for (var root : s.titles()) {
            if (tyranny(root.id()) > 0) addTyranny(root.id(), -2);
        }
        try (var q = s.sql("SELECT id,polity FROM muster_beacon WHERE state='集结中' AND season<?", newSeason);
             var r = q.executeQuery()) {
            var expired = new ArrayList<int[]>();
            var polities = new ArrayList<String>();
            while (r.next()) {
                expired.add(new int[]{r.getInt(1)});
                polities.add(r.getString(2));
            }
            for (int i = 0; i < expired.size(); i++) {
                int bid = expired.get(i)[0];
                String pol = polities.get(i);
                String liegeSeal = s.title(pol).seal();
                for (var sub : s.titles()) {
                    if (!pol.equals(sub.parent()) || !Succession.isPlayer(sub.seal())) continue;
                    Contract c = contract(sub.id());
                    if (c.levy().units >= 2 && s.number("SELECT count(*) FROM muster_attendance WHERE beacon=? AND fief=?", bid, sub.id()) == 0) {
                        if (!liegeSeal.equals(sub.seal())) {
                            grantHook(liegeSeal, sub.seal(), false, "违抗烽火征召 #" + bid);
                        }
                    }
                }
                s.update("UPDATE muster_beacon SET state='已结' WHERE id=?", bid);
            }
        }
    }

    public static boolean isInPrimeWindow(long epochSec, int startUtcHour, int endUtcHour) {
        int hour = Instant.ofEpochSecond(epochSec).atOffset(ZoneOffset.UTC).getHour();
        if (startUtcHour <= endUtcHour) return hour >= startUtcHour && hour < endUtcHour;
        return hour >= startUtcHour || hour < endUtcHour;
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        String sub = a[0];
        switch (sub) {
            case "contract" -> {
                if (a.length == 1) { openContractDirectory(p); return; }
                if (a[1].equals("hookloan")) {
                    RealmService.usage(a.length == 3, "contract hookloan 逾期借据号");
                    int hid = claimLoanDefaultHook(actor, Integer.parseInt(a[2]));
                    p.sendMessage("已凭逾期借据登记强把柄 #" + hid + "，可用于强制修订封契或阻却敌对诉讼。");
                    openContractDirectory(p);
                    return;
                }
                if (a[1].equals("set")) {
                    RealmService.usage(a.length == 7, "contract set 封邑ID 税档(0-4) 役档(0-4) 特权掩码(0-31) 是否用把柄(0|1)");
                    modifyContract(a[2], actor, Integer.parseInt(a[3]), Integer.parseInt(a[4]),
                            Integer.parseInt(a[5]), "1".equals(a[6]) || "是".equals(a[6]));
                    if (realm != null) realm.changed();
                    openContractPage(p, a[2]);
                    return;
                }
                if (a[1].equals("toggle")) {
                    RealmService.usage(a.length == 5, "contract toggle 封邑ID 特权代号 是否用把柄(0|1)");
                    Contract cur = contract(a[2]);
                    Right right = Right.parse(a[3]);
                    int nextMask = cur.rights() ^ right.mask;
                    modifyContract(a[2], actor, cur.tax().ordinal(), cur.levy().ordinal(), nextMask, "1".equals(a[4]));
                    if (realm != null) realm.changed();
                    openContractPage(p, a[2]);
                    return;
                }
                if (a[1].equals("step")) {
                    RealmService.usage(a.length == 6, "contract step 封邑ID tax|levy +1|-1 是否用把柄(0|1)");
                    Contract cur = contract(a[2]);
                    int delta = Integer.parseInt(a[4]);
                    int nt = a[3].equals("tax") ? Math.clamp(cur.tax().ordinal() + delta, 0, 4) : cur.tax().ordinal();
                    int nl = a[3].equals("levy") ? Math.clamp(cur.levy().ordinal() + delta, 0, 4) : cur.levy().ordinal();
                    modifyContract(a[2], actor, nt, nl, cur.rights(), "1".equals(a[5]));
                    if (realm != null) realm.changed();
                    openContractPage(p, a[2]);
                    return;
                }
                openContractPage(p, a[1]);
            }
            case "diffidatio" -> {
                RealmService.usage(a.length == 2, "diffidatio 封邑头衔ID");
                diffidatio(a[1], actor);
                if (realm != null) realm.changed();
                Bukkit.broadcast(net.kyori.adventure.text.Component.text("◆ 宪制通告：" + s.title(a[1]).name() + " 凭违约怨情依法宣告撤誓（Diffidatio）！"));
                if (realm != null) realm.dialogs.brief(p, s.title(a[1]));
            }
            case "crownlaw" -> {
                RealmService.usage(a.length == 3, "crownlaw 领邦或crown 王权等级(1-4)");
                setCrownAuthority(a[1], actor, Integer.parseInt(a[2]));
                if (realm != null) {
                    realm.changed();
                    if (realm.estates != null) realm.estates.openDietDialog(p, a[1]);
                }
            }
            case "hooks" -> openHooksDialog(p);
            case "beacon" -> {
                if (a.length == 1) { openBeaconDialog(p); return; }
                if (a[1].equals("light")) {
                    RealmService.usage(a.length == 4, "beacon light 宗主国代号 照会号");
                    int id = lightMusterBeacon(a[2], actor, Integer.parseInt(a[3]), Instant.now().getEpochSecond());
                    Bukkit.broadcast(net.kyori.adventure.text.Component.text("◆ 守土烽火 #" + id + "：" + s.title(a[2]).name() + " 召集封臣履行军役契书！(/realm beacon)"));
                    openBeaconDialog(p);
                    return;
                }
                if (a[1].equals("answer")) {
                    RealmService.usage(a.length == 4, "beacon answer 烽火号 封邑代号");
                    answerMusterBeacon(Integer.parseInt(a[2]), a[3], actor);
                    p.sendMessage("已响应守土烽火 #" + a[2] + "，军役履约已记录。");
                    openBeaconDialog(p);
                }
            }
        }
    }

    private void openContractDirectory(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("双向封建契书规定赋税（免赋至苛赋五档）、军役（免役至竭泽五档）与五项特许权。封君无补偿单方加征将招致暴政与违约怨情；怨情满 100 时封臣可行使合法撤誓（Diffidatio）。"));
        for (var t : s.titles()) {
            if (t.parent() == null) continue;
            var liege = s.title(t.parent());
            if (actor.equals(t.seal()) || actor.equals(liege.seal())) {
                Contract c = contract(t.id());
                buttons.add(command(t.name() + " · " + c.tax().label + "/" + c.levy().label + " · 怨" + c.grievance(),
                        "realm contract " + t.id()));
            }
        }
        buttons.add(command("我的把柄与恩义", "realm hooks"));
        buttons.add(command("守土烽火集结", "realm beacon"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "封建契书与君臣义务", body, List.of(), buttons, 2);
    }

    private void openContractPage(Player p, String fiefId) throws SQLException {
        String actor = p.getUniqueId().toString();
        var fief = s.title(fiefId);
        var liege = s.title(fief.parent());
        Contract c = contract(fiefId);
        String liegePolity = liege.parent() == null ? liege.id() : (s.politics.nation(liege.id()) == null ? "crown" : s.politics.nation(liege.id()));
        int tyr = tyranny(liegePolity);
        boolean hasHook = !activeHooks(actor, actor.equals(liege.seal()) ? fief.seal() : liege.seal()).isEmpty();
        String hookFlag = hasHook ? "1" : "0";

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("受封领邑　" + fief.name() + "（" + Charters.heerschildLabel(fief.rank()) + " · "
                + (realm == null ? fief.seal() : realm.display(fief.seal()))
                + "）　→　直属封君　" + liege.name() + "（暴政 " + tyr + "）"));
        body.add(text("赋税条款　" + c.tax().label + "（实征率 " + c.effectiveTaxPercent() + "%）　｜　军役条款　" + c.levy().label));
        body.add(text("特许条款　" + Right.formatMask(c.rights())));
        body.add(text("违约怨情　" + c.grievance() + " / 100　｜　可用把柄/恩义　" + (hasHook ? "有（修约自动抵扣）" : "无")));
        try (var q = s.sql("SELECT season,delta,reason FROM feudal_grievance_log WHERE fief=? ORDER BY id DESC LIMIT 3", fiefId);
             var r = q.executeQuery()) {
            while (r.next()) body.add(text("第 " + r.getInt(1) + " 季　怨情 " + (r.getInt(2) >= 0 ? "+" : "") + r.getInt(2) + " · " + r.getString(3)));
        }

        if (actor.equals(liege.seal()) || actor.equals(fief.seal())) {
            if (c.tax().ordinal() < 4 && actor.equals(liege.seal()))
                buttons.add(command("加征一档赋税", "realm contract step " + fiefId + " tax 1 " + hookFlag));
            if (c.tax().ordinal() > 0)
                buttons.add(command("宽减一档赋税", "realm contract step " + fiefId + " tax -1 " + hookFlag));
            if (c.levy().ordinal() < 4 && actor.equals(liege.seal()))
                buttons.add(command("上调一档军役", "realm contract step " + fiefId + " levy 1 " + hookFlag));
            if (c.levy().ordinal() > 0)
                buttons.add(command("核减一档军役", "realm contract step " + fiefId + " levy -1 " + hookFlag));
            for (var r : Right.values()) {
                boolean active = c.has(r);
                if (actor.equals(liege.seal()) || (!active && hasHook)) {
                    buttons.add(command((active ? "收回" : "授予") + r.label,
                            "realm contract toggle " + fiefId + " " + r.name() + " " + hookFlag));
                }
            }
        }
        if (actor.equals(fief.seal()) && (c.grievance() >= 100 || tyr >= 60)) {
            buttons.add(command("宣告合法撤誓 (Diffidatio)", "realm diffidatio " + fiefId));
        }
        buttons.add(command("效忠誓书", "realm fealty " + fiefId));
        buttons.add(command("返回契书总册", "realm contract"));
        show(p, "封建契书 · " + fief.name(), body, List.of(), buttons, 2);
    }

    private void openHooksDialog(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        int season = currentSeason();
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("把柄与恩义（Hooks）源于逾期债务违约、跨领大宗赈粮、违背选举敕约或违抗烽火。弱牵制一次性有效，强牵制每四季可复用并阻却对方兴兵。"));
        for (var h : activeHooks(actor, null)) {
            String who = realm == null ? h.target() : realm.display(h.target());
            body.add(text("持有 · #" + h.id() + " [" + (h.strong() ? "强把柄" : "弱恩义") + "] 对 " + who
                    + "　事由：" + h.reason() + "（有效至第 " + h.expiresSeason() + " 季）"));
        }
        try (var q = s.sql("SELECT id,holder,strong,reason,expires_season FROM feudal_hook WHERE target=? AND consumed=0 AND expires_season>?", actor, season);
             var r = q.executeQuery()) {
            while (r.next()) {
                String who = realm == null ? r.getString(2) : realm.display(r.getString(2));
                body.add(text("受制 · #" + r.getInt(1) + " [" + (r.getBoolean(3) ? "强把柄" : "弱恩义") + "] 握于 " + who
                        + "　事由：" + r.getString(4) + "（至第 " + r.getInt(5) + " 季）"));
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='family_loan'") != null) {
            try (var q = s.sql("""
                    SELECT l.id FROM family_loan l JOIN family lf ON lf.id=l.lender AND lf.ended IS NULL
                    WHERE l.state='在借' AND l.due<? AND lf.account=?""", season, actor); var r = q.executeQuery()) {
                while (r.next()) {
                    int lid = r.getInt(1);
                    buttons.add(command("追索逾期借据 #" + lid + " 强把柄", "realm contract hookloan " + lid));
                }
            }
        }
        buttons.add(command("封建契书总册", "realm contract"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "把柄与恩义账册", body, List.of(), buttons, 2);
    }

    private void openBeaconDialog(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        int startUtc = realm == null ? 12 : realm.plugin.getConfig().getInt("realm.muster-prime-utc-start", 12);
        int endUtc = realm == null ? 14 : realm.plugin.getConfig().getInt("realm.muster-prime-utc-end", 14);
        boolean prime = isInPrimeWindow(Instant.now().getEpochSecond(), startUtc, endUtc);
        body.add(text("守土烽火集结　｜　全服黄金会战窗口 UTC " + startUtc + ":00–" + endUtc + ":00（当前" + (prime ? "处于黄金窗口" : "非黄金窗口") + "）"));
        body.add(text("宗主或军务元帅（Marschall）在战事期间点燃烽火，承担常役及以上军役的封臣须应召参战；应召可消减 15 点怨情，无故缺席将令宗主取得违约把柄。"));
        try (var q = s.sql("SELECT id,polity,feud,season FROM muster_beacon WHERE state='集结中' ORDER BY id DESC");
             var r = q.executeQuery()) {
            while (r.next()) {
                int bid = r.getInt(1);
                String pol = r.getString(2);
                int feud = r.getInt(3);
                int count = s.number("SELECT count(*) FROM muster_attendance WHERE beacon=?", bid);
                body.add(text("烽火 #" + bid + " · " + s.title(pol).name() + "（照会 #" + feud + "）　已应召 " + count + " 领"));
                for (var t : s.titles()) {
                    if (actor.equals(t.seal()) && (pol.equals(t.parent()) || pol.equals(s.politics.nation(t.id())))) {
                        buttons.add(command("以 " + t.name() + " 应召 #" + bid, "realm beacon answer " + bid + " " + t.id()));
                    }
                }
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feud'") != null) {
            try (var q = s.sql("SELECT id,attacker,defender FROM feud WHERE state NOT IN ('结案','和解')");
                 var r = q.executeQuery()) {
                while (r.next()) {
                    int fid = r.getInt(1);
                    for (String side : List.of(r.getString(2), r.getString(3))) {
                        boolean canLight = actor.equals(s.title(side).seal())
                                || (realm != null && realm.bureaucracy != null
                                && realm.bureaucracy.holdsRole(side, ImperialBureaucracy.CourtRole.MARSHAL, actor));
                        if (canLight) {
                            buttons.add(command(s.title(side).name() + " 点燃烽火 (照会#" + fid + ")",
                                    "realm beacon light " + side + " " + fid));
                        }
                    }
                }
            }
        }
        buttons.add(command("封建契书总册", "realm contract"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "守土烽火与勤王军役", body, List.of(), buttons, 2);
    }
}
