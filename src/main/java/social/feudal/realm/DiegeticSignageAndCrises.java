package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.persistence.PersistentDataType;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * 1. Diegetic In-World Floating Wooden Plaques (Paper 26.3 native non-ticking TextDisplay entities
 *    visible within 16m for Workshops, Mint Houses, Portcullis Gates, Market Stalls & Castle Dungeons).
 * 2. Seasonal Macro Black-Swan Crises: Black Death Plague (黑死疫病, cured by Monastic Infirmaries &
 *    Monastic Salves) and Famine Refugee Migrations (灾年流民迁徙潮).
 */
public final class DiegeticSignageAndCrises {
    public enum CrisisKind {
        BLACK_DEATH_PLAGUE("黑死疫病", "辖境鼠疫流行，税赋与工坊产出 -35%，每季流失庄民；须赖【修院药庐】或施放【修院草药膏 ×2】扑灭"),
        HARVEST_BLIGHT("霜旱歉收", "极端气候致当季谷麦减产 -30%，若粮窖空虚将触发流民逃亡邻近自由市");

        public final String label;
        public final String summary;
        CrisisKind(String label, String summary) {
            this.label = label;
            this.summary = summary;
        }
    }

    public record ActiveCrisis(int id, String polity, CrisisKind kind, int severityPct, int startedSeason) {}

    private final RealmStore s;
    private final RealmService realm;
    private final NamespacedKey plaqueKey;

    public DiegeticSignageAndCrises(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        this.plaqueKey = realm != null && realm.plugin != null
                ? new NamespacedKey(realm.plugin, "diegetic_plaque_id")
                : new NamespacedKey("feudalsurvey", "diegetic_plaque_id");
        initTables();
    }

    private void initTables() throws SQLException {
        s.update("""
            CREATE TABLE IF NOT EXISTS realm_crisis(
              id INTEGER PRIMARY KEY,
              polity TEXT NOT NULL,
              kind TEXT NOT NULL,
              severity_pct INTEGER NOT NULL,
              started_season INTEGER NOT NULL,
              active INTEGER NOT NULL DEFAULT 1,
              UNIQUE(polity, kind))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS diegetic_plaque(
              plaque_id TEXT PRIMARY KEY,
              category TEXT NOT NULL,
              x INTEGER NOT NULL,
              y INTEGER NOT NULL,
              z INTEGER NOT NULL,
              headline TEXT NOT NULL,
              subline TEXT NOT NULL)""");
    }

    // =========================================================================
    // PART 1: PAPER 26.3 NATIVE TEXTDISPLAY FLOATING WOODEN PLAQUES
    // =========================================================================
    public static String formatPlaqueDisplay(String headline, String subline) {
        return "❖ " + headline + "\n" + subline;
    }

    public void registerOrUpdatePlaqueRecord(String plaqueId, String category, int x, int y, int z,
                                             String headline, String subline) throws SQLException {
        s.update("""
            INSERT INTO diegetic_plaque(plaque_id, category, x, y, z, headline, subline)
            VALUES(?,?,?,?,?,?,?)
            ON CONFLICT(plaque_id) DO UPDATE SET x=excluded.x, y=excluded.y, z=excluded.z,
              headline=excluded.headline, subline=excluded.subline""",
                plaqueId, category, x, y, z, headline, subline);

        if (realm != null && realm.world != null && realm.world.isChunkLoaded(x >> 4, z >> 4)) {
            materializeTextDisplayInWorld(realm.world, plaqueId, x, y, z, headline, subline);
        }
    }

    public int syncAllWorldPlaques() throws SQLException {
        int count = 0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='flexible_structure'") != null) {
            try (var q = s.sql("SELECT id,kind,x,y,z,tier FROM flexible_structure"); var r = q.executeQuery()) {
                while (r.next()) {
                    var k = FlexibleStructures.StructureKind.parse(r.getString(2));
                    var tier = FlexibleStructures.WorkshopTier.ofLevel(Math.max(1, r.getInt(6)));
                    registerOrUpdatePlaqueRecord("ws_" + r.getInt(1), "WORKSHOP",
                            r.getInt(3), r.getInt(4) + 2, r.getInt(5),
                            tier.label + " · " + k.label, "专精：" + k.product.label);
                    count++;
                }
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='mint_house'") != null) {
            try (var q = s.sql("SELECT id,polity,x,y,z FROM mint_house"); var r = q.executeQuery()) {
                while (r.next()) {
                    String pol = r.getString(2);
                    int inf = s.number("SELECT inflation_pct FROM polity_monetary WHERE polity=?", pol);
                    registerOrUpdatePlaqueRecord("mint_" + r.getInt(1), "MINT",
                            r.getInt(3), r.getInt(4) + 2, r.getInt(5),
                            s.title(pol).name() + " · 诸侯铸币局", "成色通胀率：" + inf + "%");
                    count++;
                }
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='fort_gate'") != null) {
            try (var q = s.sql("SELECT id,polity,wx,wy,wz,hp,max_hp,iron_grade FROM fort_gate"); var r = q.executeQuery()) {
                while (r.next()) {
                    String grade = r.getInt(8) == 1 ? "二级铁栅城门" : "一级木栅城门";
                    registerOrUpdatePlaqueRecord("gate_" + r.getInt(1), "GATE",
                            r.getInt(3), r.getInt(4) + 2, r.getInt(5),
                            s.title(r.getString(2)).name() + " · " + grade,
                            "城门耐久：" + r.getInt(6) + " / " + r.getInt(7) + " HP");
                    count++;
                }
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='stall'") != null) {
            try (var q = s.sql("""
                    SELECT t.id,t.name,t.x,t.y,t.z,count(b.id) FROM stall t
                    LEFT JOIN bid b ON b.stall=t.id AND b.remaining>0 WHERE t.x IS NOT NULL GROUP BY t.id""");
                 var r = q.executeQuery()) {
                while (r.next()) {
                    registerOrUpdatePlaqueRecord("stall_" + r.getString(1), "STALL",
                            r.getInt(3), r.getInt(4) + 2, r.getInt(5),
                            "实盘商柜 · " + r.getString(2), "在榜挂单：" + r.getInt(6) + " 份 (纯玩家浮动价)");
                    count++;
                }
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='castle_dungeon'") != null) {
            try (var q = s.sql("SELECT polity,x,y,z FROM castle_dungeon"); var r = q.executeQuery()) {
                while (r.next()) {
                    String pol = r.getString(1);
                    int prisoners = s.number("SELECT count(*) FROM noble_captive WHERE captor_polity=? AND state='在押'", pol);
                    registerOrUpdatePlaqueRecord("dungeon_" + pol, "DUNGEON",
                            r.getInt(2), r.getInt(3) + 2, r.getInt(4),
                            s.title(pol).name() + " · 铁栅地牢", "在押贵族战俘：" + prisoners + " 人");
                    count++;
                }
            }
        }
        return count;
    }

    private void materializeTextDisplayInWorld(World w, String plaqueId, int x, int y, int z,
                                               String headline, String subline) {
        Location loc = new Location(w, x + 0.5, y + 0.35, z + 0.5);
        TextDisplay existing = null;
        for (Entity ent : w.getNearbyEntities(loc, 2.5, 2.5, 2.5)) {
            if (ent instanceof TextDisplay td
                    && plaqueId.equals(td.getPersistentDataContainer().get(plaqueKey, PersistentDataType.STRING))) {
                existing = td;
                break;
            }
        }
        Component comp = Component.text("❖ " + headline + "\n", NamedTextColor.GOLD)
                .append(Component.text(subline, NamedTextColor.WHITE));
        if (existing != null) {
            existing.text(comp);
            existing.teleport(loc);
            return;
        }
        w.spawn(loc, TextDisplay.class, td -> {
            td.text(comp);
            td.setBillboard(Display.Billboard.CENTER);
            td.setSeeThrough(false);
            td.setShadowed(true);
            td.setViewRange(0.28f); // ~16-18 blocks crisp proximity signage, zero distant render clutter
            td.setBackgroundColor(Color.fromARGB(178, 22, 18, 14));
            td.setPersistent(true);
            td.getPersistentDataContainer().set(plaqueKey, PersistentDataType.STRING, plaqueId);
        });
    }

    // =========================================================================
    // PART 2: SEASONAL PLAGUE OUTBREAKS, MONASTIC SALVE CURE & REFUGEE WAVES
    // =========================================================================
    public void triggerCrisis(String polity, CrisisKind kind, int severityPct, int season) throws SQLException {
        int finalSev = Math.max(10, Math.min(60, severityPct));
        // Active Monastic Infirmary automatically halves incoming Plague severity (-50%)!
        if (kind == CrisisKind.BLACK_DEATH_PLAGUE
                && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='flexible_structure'") != null
                && s.number("SELECT count(*) FROM flexible_structure WHERE polity=? AND kind='MONASTIC_INFIRMARY'", polity) > 0) {
            finalSev = Math.max(10, finalSev / 2);
        }
        s.update("""
            INSERT INTO realm_crisis(polity, kind, severity_pct, started_season, active)
            VALUES(?,?,?,?,1)
            ON CONFLICT(polity, kind) DO UPDATE SET severity_pct=excluded.severity_pct, started_season=excluded.started_season, active=1""",
                polity, kind.name(), finalSev, season);
    }

    public boolean hasActivePlague(String polity) throws SQLException {
        return s.number("SELECT count(*) FROM realm_crisis WHERE polity=? AND kind='BLACK_DEATH_PLAGUE' AND active=1", polity) > 0;
    }

    public double crisisOutputMultiplier(String polity) throws SQLException {
        int sev = s.number("SELECT coalesce(sum(severity_pct), 0) FROM realm_crisis WHERE polity=? AND active=1", polity);
        if (sev <= 0) return 1.0;
        return Math.max(0.45, (100 - Math.min(55, sev)) / 100.0);
    }

    /** Consumes 2 Monastic Salves (修院草药膏) to extinguish an active Black Death Plague in `polity`. */
    public void curePlagueWithSalve(String polity, int salveUnitsProvided) throws SQLException {
        require(hasActivePlague(polity), "该领邦当前并无活跃鼠疫疫情");
        require(salveUnitsProvided >= 2, "扑灭辖境黑死疫病至少须施放【修院草药膏 ×2】");
        s.update("UPDATE realm_crisis SET active=0 WHERE polity=? AND kind='BLACK_DEATH_PLAGUE'", polity);
    }

    /** Executes refugee migration from plague/war-afflicted realms toward safe sanctuaries & Free Cities! */
    public int processRefugeeMigration(String afflictedPolity, String sanctuaryPolity) throws SQLException {
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") == null) return 0;
        require(hasActivePlague(afflictedPolity), "迁出领邦须正处灾疫或战火危机");
        require(!hasActivePlague(sanctuaryPolity), "避难接收领邦自身不得处于疫情之中");

        String dstManor = s.value("""
            SELECT m.id FROM manor m JOIN land l ON l.x = (m.x >> 4) AND l.z = (m.z >> 4)
            WHERE (l.title=? OR l.title IN (SELECT id FROM title WHERE parent=?))
              AND m.residents < m.housing ORDER BY (m.housing - m.residents) DESC LIMIT 1""",
                sanctuaryPolity, sanctuaryPolity);
        if (dstManor == null) return 0;

        int spare = s.number("SELECT housing - residents FROM manor WHERE id=?", dstManor);
        int migrants = Math.min(15, Math.max(0, spare));
        if (migrants > 0) {
            s.update("UPDATE manor SET residents = residents + ? WHERE id=?", migrants, dstManor);
        }
        return migrants;
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        if (a.length >= 2 && a[1].equalsIgnoreCase("plaques")) {
            int n = syncAllWorldPlaques();
            p.sendMessage(Component.text("◆ 已同步刷新全服 " + n + " 处工坊/铸币局/商柜/要塞城门/铁栅地牢的实景悬浮铭牌 (TextDisplay)！", NamedTextColor.GOLD));
            return;
        }
        if (a.length >= 2 && a[1].equalsIgnoreCase("cure")) {
            int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
            String owner = s.owner(cx, cz);
            require(owner != null, "请站在需防疫施药的领地内");
            String polity = s.politics.nation(owner) == null ? owner : s.politics.nation(owner);
            var main = p.getInventory().getItemInMainHand();
            require(realm != null && realm.resources != null
                            && realm.resources.isSpecialty(main, RegionalResourceOverhaul.SpecialtyGood.MONASTIC_SALVE)
                            && main.getAmount() >= 2,
                    "主手须持有【修院草药膏 ×2】方可扑灭辖境黑死疫病");
            main.subtract(2);
            curePlagueWithSalve(polity, 2);
            Bukkit.broadcast(Component.text("◆ 施药防疫：" + p.getName() + " 耗用【修院草药膏】成功扑灭了【"
                    + s.title(polity).name() + "】的黑死疫病！", NamedTextColor.GREEN));
            return;
        }
        openSignageAndCrisisDialog(p);
    }

    public void openSignageAndCrisisDialog(Player p) throws SQLException {
        int plaques = s.number("SELECT count(*) FROM diegetic_plaque");
        var body = new ArrayList<DialogBody>();
        body.add(text("实景无面板悬浮木牌 (Paper 26.3 TextDisplay)：已登记 " + plaques + " 处（走近工坊、商柜、铸币局、城门或地牢 16 格内自动浮现立体木牌状态）。"));

        var activeLines = new ArrayList<String>();
        try (var q = s.sql("SELECT polity, kind, severity_pct FROM realm_crisis WHERE active=1"); var r = q.executeQuery()) {
            while (r.next()) {
                CrisisKind ck = CrisisKind.valueOf(r.getString(2));
                activeLines.add("• 【" + s.title(r.getString(1)).name() + "】爆发 " + ck.label + "（烈度 " + r.getInt(3) + "%）");
            }
        }
        body.add(text(activeLines.isEmpty()
                ? "当前帝国各邦风调雨顺，暂无活跃黑死疫病或霜旱灾情。"
                : "当前帝国活跃灾疫警报：\n" + String.join("\n", activeLines)));

        var buttons = new ArrayList<ActionButton>();
        buttons.add(command("立即刷新附近实景悬浮木牌", "realm signage plaques"));
        buttons.add(command("持【修院草药膏×2】扑灭本邦鼠疫", "realm signage cure"));
        buttons.add(command("四时农政与粮窖赈济", "realm climate"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "实景悬浮木牌、四时疫病防疫与流民潮", body, List.of(), buttons, 2);
    }
}
