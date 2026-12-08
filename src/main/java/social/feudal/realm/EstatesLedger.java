package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import org.bukkit.entity.Player;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * EU5-inspired Three Estates (Nobility, Clergy, Burghers & Peasantry) equilibrium & privileges,
 * combined with CK3 Regency Scales of Power (0-100).
 */
public final class EstatesLedger {
    public enum Estate {
        NOBILITY("贵族武士", "掌管采邑军役与关津防务"),
        CLERGY("教士修院", "掌管礼法正统、教产与灾年教化"),
        BURGHERS("市民庄户", "掌管市集商贸、驿道工坊与庄户劳役");

        public final String label;
        public final String role;
        Estate(String label, String role) {
            this.label = label;
            this.role = role;
        }
        public static Estate parse(String raw) {
            for (var e : values()) if (e.name().equalsIgnoreCase(raw) || e.label.equals(raw)) return e;
            throw new IllegalArgumentException("未知阶层：" + raw);
        }
    }

    public enum Privilege {
        KNIGHT_TAX_EXEMPTION(Estate.NOBILITY, "骑士免税特许", 15, 10, "贵族均衡满意度 +15，直辖粮税 -10%，关津争夺速度 +15%"),
        MARSHAL_HEREDITARY(Estate.NOBILITY, "世袭元帅席位", 10, 15, "贵族均衡满意度 +10，沿途路匪险度 -20%"),
        CHURCH_TITHE(Estate.CLERGY, "什一税教产", 15, 10, "教士均衡满意度 +15，聚落人口繁衍 +15%，世俗税仓产额 -10%"),
        MONASTIC_RELIEF(Estate.CLERGY, "修院赈济监护", 10, 10, "教士均衡满意度 +10，饥荒死亡率减半，每季额外消减暴政 2 点"),
        FREE_MARKET_CHARTER(Estate.BURGHERS, "自由市集宪章", 15, 15, "市民均衡满意度 +15，市场准入度 +20%，贵族满意度 -5"),
        COMMUNE_ROADWAYS(Estate.BURGHERS, "公社养路自决", 10, 10, "市民均衡满意度 +10，庄园可支配工时 +15%");

        public final Estate estate;
        public final String label;
        public final int satisfactionBonus;
        public final int influenceBonus;
        public final String summary;

        Privilege(Estate estate, String label, int satisfactionBonus, int influenceBonus, String summary) {
            this.estate = estate;
            this.label = label;
            this.satisfactionBonus = satisfactionBonus;
            this.influenceBonus = influenceBonus;
            this.summary = summary;
        }

        public static Privilege parse(String raw) {
            for (var p : values()) if (p.name().equalsIgnoreCase(raw) || p.label.equals(raw)) return p;
            throw new IllegalArgumentException("未知阶层特权：" + raw);
        }
    }

    public record Standing(Estate estate, int satisfaction, int equilibrium, int influence, List<Privilege> privileges) {}
    public record Regency(String polity, String regentActor, int scales, String reason, boolean active) {}

    private final RealmStore s;
    private final RealmService realm;

    public EstatesLedger(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        s.update("""
            CREATE TABLE IF NOT EXISTS estate_standing(
              polity TEXT NOT NULL REFERENCES title(id),
              estate TEXT NOT NULL,
              satisfaction INTEGER NOT NULL DEFAULT 55,
              PRIMARY KEY(polity, estate))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS estate_privilege(
              polity TEXT NOT NULL REFERENCES title(id),
              privilege TEXT NOT NULL,
              granted_season INTEGER NOT NULL,
              PRIMARY KEY(polity, privilege))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS regency_state(
              polity TEXT PRIMARY KEY REFERENCES title(id),
              regent TEXT NOT NULL,
              scales INTEGER NOT NULL DEFAULT 25,
              reason TEXT NOT NULL,
              active INTEGER NOT NULL DEFAULT 1,
              last_swing_season INTEGER NOT NULL DEFAULT -1)""");
    }

    private void ensurePolityRows(String polity) throws SQLException {
        for (var e : Estate.values()) {
            if (s.value("SELECT estate FROM estate_standing WHERE polity=? AND estate=?", polity, e.name()) == null) {
                s.update("INSERT OR IGNORE INTO estate_standing VALUES(?,?,55)", polity, e.name());
            }
        }
    }

    public List<Privilege> privileges(String polity) throws SQLException {
        var list = new ArrayList<Privilege>();
        try (var q = s.sql("SELECT privilege FROM estate_privilege WHERE polity=? ORDER BY privilege", polity);
             var r = q.executeQuery()) {
            while (r.next()) list.add(Privilege.parse(r.getString(1)));
        }
        return list;
    }

    public boolean hasPrivilege(String polity, Privilege p) throws SQLException {
        return s.number("SELECT count(*) FROM estate_privilege WHERE polity=? AND privilege=?", polity, p.name()) > 0;
    }

    public int equilibrium(String polity, Estate estate) throws SQLException {
        int eq = 50;
        var active = privileges(polity);
        for (var p : active) {
            if (p.estate == estate) eq += p.satisfactionBonus;
            if (p == Privilege.FREE_MARKET_CHARTER && estate == Estate.NOBILITY) eq -= 5;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='crown_authority'") != null) {
            String raw = s.value("SELECT level FROM crown_authority WHERE polity=?", polity);
            int crown = raw == null ? 2 : Integer.parseInt(raw);
            if (estate == Estate.NOBILITY) {
                eq += switch (crown) {
                    case 1 -> 10;
                    case 2 -> 0;
                    case 3 -> -10;
                    case 4 -> -25;
                    default -> 0;
                };
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='ruler_tyranny'") != null) {
            int tyr = s.number("SELECT tyranny FROM ruler_tyranny WHERE polity=?", polity);
            eq -= tyr / 4;
        }
        return Math.clamp(eq, 5, 95);
    }

    public Map<Estate, Integer> influences(String polity) throws SQLException {
        int nob = 30, cle = 20, bur = 30;
        nob += 8 * s.number("SELECT count(*) FROM title WHERE parent=?", polity);
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='crossing'") != null) {
            nob += 5 * s.number("SELECT count(*) FROM crossing WHERE owner=?", polity);
        }
        if ("abbey".equals(polity)) cle += 40;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
            int pop = s.number("""
                SELECT coalesce(sum(m.residents),0) FROM manor m
                JOIN land l ON l.x=(m.x>>4) AND l.z=(m.z>>4)
                LEFT JOIN affiliation a ON a.title=l.title
                WHERE coalesce(a.nation,'crown')=?""", polity);
            bur += Math.min(45, pop / 100 * 3);
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='stall'") != null) {
            bur += 6 * s.number("""
                SELECT count(*) FROM stall t JOIN land l ON l.x=(t.x>>4) AND l.z=(t.z>>4)
                LEFT JOIN affiliation a ON a.title=l.title
                WHERE t.x IS NOT NULL AND coalesce(a.nation,'crown')=?""", polity);
        }
        for (var p : privileges(polity)) {
            switch (p.estate) {
                case NOBILITY -> nob += p.influenceBonus;
                case CLERGY -> cle += p.influenceBonus;
                case BURGHERS -> bur += p.influenceBonus;
            }
        }
        int sum = Math.max(1, nob + cle + bur);
        var out = new EnumMap<Estate, Integer>(Estate.class);
        out.put(Estate.NOBILITY, nob * 100 / sum);
        out.put(Estate.CLERGY, cle * 100 / sum);
        out.put(Estate.BURGHERS, Math.max(0, 100 - out.get(Estate.NOBILITY) - out.get(Estate.CLERGY)));
        return out;
    }

    public Standing standing(String polity, Estate estate) throws SQLException {
        ensurePolityRows(polity);
        int sat = s.number("SELECT satisfaction FROM estate_standing WHERE polity=? AND estate=?", polity, estate.name());
        int eq = equilibrium(polity, estate);
        int inf = influences(polity).get(estate);
        var privs = privileges(polity).stream().filter(p -> p.estate == estate).toList();
        return new Standing(estate, sat, eq, inf, privs);
    }

    public List<Standing> standings(String polity) throws SQLException {
        var list = new ArrayList<Standing>();
        for (var e : Estate.values()) list.add(standing(polity, e));
        return list;
    }

    public void adjustSatisfaction(String polity, Estate estate, int delta) throws SQLException {
        ensurePolityRows(polity);
        int cur = s.number("SELECT satisfaction FROM estate_standing WHERE polity=? AND estate=?", polity, estate.name());
        s.update("UPDATE estate_standing SET satisfaction=? WHERE polity=? AND estate=?",
                Math.clamp(cur + delta, 0, 100), polity, estate.name());
    }

    public void grantPrivilege(String polity, String actor, Privilege privilege) throws SQLException {
        s.atomic(() -> {
            var root = s.title(polity);
            require(root.seal().equals(actor) && root.lawful().equals(actor), "须由在任君主持印颁授阶层特权");
            require(!hasPrivilege(polity, privilege), "该项阶层特权已经颁行");
            int season = s.number("SELECT v FROM setting WHERE k='season'");
            s.update("INSERT INTO estate_privilege VALUES(?,?,?)", polity, privilege.name(), season);
            adjustSatisfaction(polity, privilege.estate, privilege.satisfactionBonus);
            if (privilege == Privilege.FREE_MARKET_CHARTER) adjustSatisfaction(polity, Estate.NOBILITY, -5);
            s.politics.log(null, polity.equals("crown") ? null : polity, "颁授阶层特权：" + privilege.label);
            return null;
        });
    }

    public void revokePrivilege(String polity, String actor, Privilege privilege) throws SQLException {
        s.atomic(() -> {
            var root = s.title(polity);
            require(root.seal().equals(actor) && root.lawful().equals(actor), "须由在任君主持印废止阶层特权");
            require(hasPrivilege(polity, privilege), "当前并未颁行该特权");
            if (realm != null && realm.proximity != null) {
                require(realm.proximity.chunkControl(polity, root.x(), root.z()) >= 50, "治所控制度不足 50%，无法强行收回阶层特权");
            }
            s.update("DELETE FROM estate_privilege WHERE polity=? AND privilege=?", polity, privilege.name());
            adjustSatisfaction(polity, privilege.estate, -25);
            s.politics.log(null, polity.equals("crown") ? null : polity, "收回阶层特权：" + privilege.label + "（阶层满意度 -25）");
            return null;
        });
    }

    /** Fiscal multiplier (in percent, 100 = base) for a polity from Estates & Crown Authority. */
    public int taxYieldMultiplierPercent(String polity) throws SQLException {
        int mult = 100;
        if (hasPrivilege(polity, Privilege.KNIGHT_TAX_EXEMPTION)) mult -= 10;
        if (hasPrivilege(polity, Privilege.CHURCH_TITHE)) mult -= 10;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='crown_authority'") != null) {
            String raw = s.value("SELECT level FROM crown_authority WHERE polity=?", polity);
            if ("4".equals(raw)) mult += 15;
        }
        Standing burghers = standing(polity, Estate.BURGHERS);
        if (burghers.satisfaction() >= 65) mult += 10;
        else if (burghers.satisfaction() < 30) mult -= 15;
        return Math.clamp(mult, 40, 150);
    }

    public int laborBonusHours(String polity) throws SQLException {
        int bonus = hasPrivilege(polity, Privilege.COMMUNE_ROADWAYS) ? 8 : 0;
        if (standing(polity, Estate.BURGHERS).satisfaction() >= 65) bonus += 4;
        return bonus;
    }

    public int birthBonusPercent(String polity) throws SQLException {
        int pct = 100;
        if (hasPrivilege(polity, Privilege.CHURCH_TITHE)) pct += 15;
        if (standing(polity, Estate.CLERGY).satisfaction() >= 65) pct += 15;
        return pct;
    }

    public boolean halvesFamineDeaths(String polity) throws SQLException {
        return hasPrivilege(polity, Privilege.MONASTIC_RELIEF);
    }

    /** Regency Scales of Power (CK3 Diarchy 0-100). */
    public Regency regency(String polity) throws SQLException {
        try (var q = s.sql("SELECT regent,scales,reason,active FROM regency_state WHERE polity=? AND active=1", polity);
             var r = q.executeQuery()) {
            if (!r.next()) return null;
            return new Regency(polity, r.getString(1), r.getInt(2), r.getString(3), r.getBoolean(4));
        }
    }

    public void appointRegent(String polity, String rulerActor, String regentActor, String reason) throws SQLException {
        require(!rulerActor.equals(regentActor), "摄政监护须委任另一家族代表");
        var root = s.title(polity);
        require(root.seal().equals(rulerActor) && root.lawful().equals(rulerActor), "须由在任君主委任摄政");
        s.update("INSERT OR REPLACE INTO regency_state VALUES(?,?,25,?,1,-1)", polity, regentActor, reason);
        s.politics.log(null, polity.equals("crown") ? null : polity, "设立摄政监护 · " + reason);
    }

    public int swingRegencyScales(String polity, String actor, int delta) throws SQLException {
        return s.atomic(() -> {
            Regency reg = regency(polity);
            require(reg != null, "本领当前未设摄政监护");
            var root = s.title(polity);
            boolean isRuler = actor.equals(root.seal());
            boolean isRegent = actor.equals(reg.regentActor());
            require(isRuler || isRegent, "仅君主或现任摄政可博弈摄政天平");
            int season = s.number("SELECT v FROM setting WHERE k='season'");
            require(s.number("SELECT last_swing_season FROM regency_state WHERE polity=?", polity) < season, "每季仅可拨动一次摄政天平");
            int signed = isRegent ? Math.abs(delta) : -Math.abs(delta);
            int next = Math.clamp(reg.scales() + signed, 0, 100);
            s.update("UPDATE regency_state SET scales=?,last_swing_season=? WHERE polity=?", next, season, polity);
            if (next == 0 && isRuler) {
                s.update("UPDATE regency_state SET active=0 WHERE polity=?", polity);
            } else if (next >= 85 && isRegent && realm != null && realm.contracts != null) {
                realm.contracts.grantHook(reg.regentActor(), root.seal(), false, "专权摄政揽权");
            }
            return next;
        });
    }

    public void endRegency(String polity, String rulerActor) throws SQLException {
        var root = s.title(polity);
        require(root.seal().equals(rulerActor), "须由君主亲政罢免摄政");
        Regency reg = regency(polity);
        require(reg != null, "当前无摄政");
        require(reg.scales() < 60, "摄政天平已达 " + reg.scales() + "（专权门槛 60），须先将天平拨回 60 以下方可亲政罢免");
        s.update("UPDATE regency_state SET active=0 WHERE polity=?", polity);
    }

    public void onSeasonAdvance() throws SQLException {
        for (var t : s.titles()) {
            if (t.parent() != null && s.value("SELECT id FROM nation WHERE id=?", t.id()) == null) continue;
            ensurePolityRows(t.id());
            for (var e : Estate.values()) {
                int cur = s.number("SELECT satisfaction FROM estate_standing WHERE polity=? AND estate=?", t.id(), e.name());
                int eq = equilibrium(t.id(), e);
                int step = Integer.compare(eq, cur) * Math.min(5, Math.abs(eq - cur));
                if (step != 0) {
                    s.update("UPDATE estate_standing SET satisfaction=? WHERE polity=? AND estate=?", cur + step, t.id(), e.name());
                }
            }
            if (hasPrivilege(t.id(), Privilege.MONASTIC_RELIEF) && realm != null && realm.contracts != null) {
                realm.contracts.addTyranny(t.id(), -2);
            }
        }
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        if (a[0].equals("diet")) {
            if (a.length == 1) {
                int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
                String local = s.owner(cx, cz);
                String polity = local == null ? "crown" : (s.politics.nation(local) == null ? "crown" : s.politics.nation(local));
                openDietDialog(p, polity);
                return;
            }
            if (a.length == 4 && (a[2].equals("grant") || a[2].equals("revoke"))) {
                Privilege priv = Privilege.parse(a[3]);
                if (a[2].equals("grant")) grantPrivilege(a[1], actor, priv);
                else revokePrivilege(a[1], actor, priv);
                if (realm != null) realm.changed();
                openDietDialog(p, a[1]);
                return;
            }
            openDietDialog(p, a[1]);
            return;
        }
        if (a[0].equals("regency")) {
            RealmService.usage(a.length >= 2, "regency 领邦 [appoint 在线摄政名|swing|end]");
            String polity = a[1];
            if (a.length >= 4 && a[2].equals("appoint")) {
                String target = realm.actor(a[3]);
                appointRegent(polity, actor, target, "君主委任辅政");
            } else if (a.length == 3 && a[2].equals("swing")) {
                swingRegencyScales(polity, actor, 15);
            } else if (a.length == 3 && a[2].equals("end")) {
                endRegency(polity, actor);
            }
            openDietDialog(p, polity);
        }
    }

    public void openDietDialog(Player p, String polity) throws SQLException {
        String actor = p.getUniqueId().toString();
        var root = s.title(polity);
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        var crown = realm != null && realm.contracts != null ? realm.contracts.crownAuthority(polity) : FeudalContracts.CrownLevel.LIMITED;
        int tyr = realm != null && realm.contracts != null ? realm.contracts.tyranny(polity) : 0;

        body.add(text(root.name() + "　｜　现行" + crown.label + "（" + crown.summary + "）　｜　暴政值 " + tyr));
        body.add(text("阶层赋税修正　" + taxYieldMultiplierPercent(polity) + "%　｜　公社工时加成　+" + laborBonusHours(polity)
                + "　｜　人口繁衍修正　" + birthBonusPercent(polity) + "%"));
        for (var st : standings(polity)) {
            String mood = st.satisfaction() >= 65 ? "效忠加成" : st.satisfaction() < 30 ? "离心抗命" : "持平";
            body.add(text(st.estate().label + "　满意度 " + st.satisfaction() + "%（均衡 " + st.equilibrium()
                    + "% · " + mood + "）　｜　势力占比 " + st.influence() + "%"));
        }
        Regency reg = regency(polity);
        if (reg != null) {
            body.add(text("摄政天平　" + reg.scales() + " / 100　｜　辅政摄政 " + (realm == null ? reg.regentActor() : realm.display(reg.regentActor()))
                    + "（60 以上专权，85 以上揽取把柄）"));
            if (actor.equals(root.seal()) || actor.equals(reg.regentActor()))
                buttons.add(command("拨动摄政天平", "realm regency " + polity + " swing"));
            if (actor.equals(root.seal()) && reg.scales() < 60)
                buttons.add(command("亲政罢免摄政", "realm regency " + polity + " end"));
        }

        if (actor.equals(root.seal()) && actor.equals(root.lawful())) {
            if (crown.level < 4)
                buttons.add(command("提升王权至 " + FeudalContracts.CrownLevel.of(crown.level + 1).label,
                        "realm crownlaw " + polity + " " + (crown.level + 1)));
            if (crown.level > 1)
                buttons.add(command("退让王权至 " + FeudalContracts.CrownLevel.of(crown.level - 1).label,
                        "realm crownlaw " + polity + " " + (crown.level - 1)));
            for (var priv : Privilege.values()) {
                boolean active = hasPrivilege(polity, priv);
                buttons.add(command((active ? "废止 · " : "颁授 · ") + priv.label,
                        "realm diet " + polity + " " + (active ? "revoke " : "grant ") + priv.name()));
            }
        }
        buttons.add(command("脚下控制度与风土", "realm control " + polity));
        buttons.add(command("封建契书总册", "realm contract"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "三大阶层与王权 · " + root.name(), body, List.of(), buttons, 2);
    }
}
