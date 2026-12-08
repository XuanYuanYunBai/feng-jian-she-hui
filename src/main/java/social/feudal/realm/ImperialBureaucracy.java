package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * HRE Court Arch-Offices (Hofämter / Erzämter), Ministerial Bureaucracy (Ministerialität),
 * Local Bailiwicks (Ämterverfassung & Vogtei), Agency Corruption/Feudalization Risk,
 * and Diegetic Royal Circuit Inspections (Königsumritt):
 * - 5 Court Offices: SENESCHAL (宫相), MARSHAL (元帅), CHANCELLOR (尚书), CHAMBERLAIN (司库), JUSTICIAR (大法官).
 * - Local Bailiwicks (地方代诉官管署) project secondary Control (up to 80%) into distant provinces,
 *   require seasonal stipends, accumulate Entrenchment & Corruption when left uninspected,
 *   and are purged via physical on-site Royal Circuit visits (巡幸驻跸按治礼 Königsumritt).
 */
public final class ImperialBureaucracy implements Listener {
    public enum CourtRole {
        SENESCHAL("宫相总管", "Truchsess", "直辖控制度 +12%，可代君主核验民房与调配庄园规费"),
        MARSHAL("军务元帅", "Marschall", "君主随从上限 +2，境内货线盗匪险度 -25%，可代举守土烽火"),
        CHANCELLOR("掌玺尚书", "Kanzler", "边界公示期缩短 35%，封契改订怨言 -20%，帝国议会提案权重加持"),
        CHAMBERLAIN("度支司库", "Kämmerer", "全境市场准入度 +15%，税仓实征定额效率 +10%"),
        JUSTICIAR("宫廷大法官", "Hofrichter", "每季额外消减暴政 3 点，地方代诉官坐大与贪腐增速 -40%，可代君主巡幸按治");

        public final String label;
        public final String germanTitle;
        public final String summary;

        CourtRole(String label, String germanTitle, String summary) {
            this.label = label;
            this.germanTitle = germanTitle;
            this.summary = summary;
        }

        public static CourtRole parse(String raw) {
            for (var r : values()) {
                if (r.name().equalsIgnoreCase(raw) || r.label.equals(raw) || r.germanTitle.equalsIgnoreCase(raw)) return r;
            }
            throw new IllegalArgumentException("未知宫廷职官：" + raw);
        }
    }

    public record CourtOfficer(String polity, CourtRole role, String holder, int stipend, int appointedSeason) {}
    public record Bailiwick(String id, String polity, String name, String bailiff, int seatCx, int seatCz,
                            int radius, int stipend, int entrenchment, int corruptionPct, int lastCircuitSeason) {}

    private final RealmStore s;
    private final RealmService realm;

    public ImperialBureaucracy(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        s.update("""
            CREATE TABLE IF NOT EXISTS court_office(
              polity TEXT NOT NULL REFERENCES title(id),
              role TEXT NOT NULL,
              holder TEXT NOT NULL,
              stipend INTEGER NOT NULL DEFAULT 2,
              appointed_season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(polity, role))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS bailiwick(
              id TEXT PRIMARY KEY,
              polity TEXT NOT NULL REFERENCES title(id),
              name TEXT NOT NULL,
              bailiff TEXT NOT NULL,
              seat_cx INTEGER NOT NULL,
              seat_cz INTEGER NOT NULL,
              radius INTEGER NOT NULL DEFAULT 8,
              stipend INTEGER NOT NULL DEFAULT 4,
              entrenchment INTEGER NOT NULL DEFAULT 0,
              corruption_pct INTEGER NOT NULL DEFAULT 0,
              last_circuit_season INTEGER NOT NULL DEFAULT 0)""");
        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    private int currentSeason() throws SQLException {
        return s.number("SELECT v FROM setting WHERE k='season'");
    }

    // ==================== 1. Five Court Offices (Hofämter) ====================

    public void appointCourtOfficer(String rulerActor, String polity, CourtRole role, String holderActor, int stipend) throws SQLException {
        require(stipend >= 0 && stipend <= 32, "季俸须在 0–32 份公粮之间");
        var root = new Charters(s).acts(polity, rulerActor);
        require(root.parent() == null || s.value("SELECT id FROM nation WHERE id=?", polity) != null, "仅独立领邦、帝国诸侯或皇室可设宫廷五官");
        require(!rulerActor.equals(holderActor), "宫廷职官须委任臣属、族人或客卿，不可由君主自兼");
        int season = currentSeason();
        s.update("INSERT OR REPLACE INTO court_office VALUES(?,?,?,?,?)", polity, role.name(), holderActor, stipend, season);
        s.politics.log("crown".equals(polity) ? Politics.EMPIRE : null, "crown".equals(polity) ? null : polity,
                "册命宫廷职官【" + role.label + "（" + role.germanTitle + "）】");
    }

    public void dismissCourtOfficer(String rulerActor, String polity, CourtRole role) throws SQLException {
        new Charters(s).acts(polity, rulerActor);
        require(s.update("DELETE FROM court_office WHERE polity=? AND role=?", polity, role.name()) == 1, "该宫廷职位当前空缺");
    }

    public String officerHolder(String polity, CourtRole role) throws SQLException {
        return s.value("SELECT holder FROM court_office WHERE polity=? AND role=?", polity, role.name());
    }

    public boolean hasOfficer(String polity, CourtRole role) throws SQLException {
        return officerHolder(polity, role) != null;
    }

    public boolean holdsRole(String polity, CourtRole role, String actor) throws SQLException {
        return actor != null && actor.equals(officerHolder(polity, role));
    }

    public List<CourtOfficer> officers(String polity) throws SQLException {
        var list = new ArrayList<CourtOfficer>();
        try (var q = s.sql("SELECT role,holder,stipend,appointed_season FROM court_office WHERE polity=? ORDER BY role", polity);
             var r = q.executeQuery()) {
            while (r.next()) {
                list.add(new CourtOfficer(polity, CourtRole.valueOf(r.getString(1)), r.getString(2), r.getInt(3), r.getInt(4)));
            }
        }
        return list;
    }

    /** Extra retinue capacity conferred to a ruler who maintains an active Court Marshal (军务元帅). */
    public int marshalRetinueBonus(String actor) throws SQLException {
        for (var t : s.titles()) {
            if (actor.equals(t.seal()) && (t.parent() == null || s.value("SELECT id FROM nation WHERE id=?", t.id()) != null)) {
                if (hasOfficer(t.id(), CourtRole.MARSHAL)) return 2;
            }
        }
        return 0;
    }

    // ==================== 2. Local Bailiwicks (Ämter & Vogtei) & Secondary Control ====================

    public void establishBailiwick(String rulerActor, String polity, String id, String name,
                                   String bailiffActor, int seatCx, int seatCz, int radius, int stipend) throws SQLException {
        Politics.id(id);
        Politics.wording(name, 30);
        require(radius >= 4 && radius <= 12, "管署辖境半径须在 4–12 区块之间");
        require(stipend >= 1 && stipend <= 32, "代诉官季俸须为 1–32 份公粮");
        var root = new Charters(s).acts(polity, rulerActor);
        require(!rulerActor.equals(bailiffActor), "地方代诉官须委任臣僚或家人骑士，不可由君主自任");
        require(polity.equals(s.owner(seatCx, seatCz)), "代诉官驻署须设在本领直辖区块之内");
        require(seatCx != root.x() || seatCz != root.z(), "首都治所无需另设地方代诉官管署");
        require(s.value("SELECT id FROM bailiwick WHERE id=?", id) == null, "该管署代号已存在");
        int season = currentSeason();
        s.update("INSERT INTO bailiwick VALUES(?,?,?,?,?,?,?,?,0,0,?)",
                id, polity, name, bailiffActor, seatCx, seatCz, radius, stipend, season);
        s.politics.log(null, "crown".equals(polity) ? null : polity,
                "设立地方管署【" + name + "】（驻区块 " + seatCx + "," + seatCz + "，半径 " + radius + "）");
    }

    public Bailiwick bailiwick(String id) throws SQLException {
        try (var q = s.sql("SELECT * FROM bailiwick WHERE id=?", id); var r = q.executeQuery()) {
            require(r.next(), "未知地方管署：" + id);
            return readBailiwick(r);
        }
    }

    public List<Bailiwick> bailiwicks(String polity) throws SQLException {
        var list = new ArrayList<Bailiwick>();
        try (var q = s.sql("SELECT * FROM bailiwick WHERE polity=? ORDER BY id", polity); var r = q.executeQuery()) {
            while (r.next()) list.add(readBailiwick(r));
        }
        return list;
    }

    private Bailiwick readBailiwick(java.sql.ResultSet r) throws SQLException {
        return new Bailiwick(r.getString("id"), r.getString("polity"), r.getString("name"), r.getString("bailiff"),
                r.getInt("seat_cx"), r.getInt("seat_cz"), r.getInt("radius"), r.getInt("stipend"),
                r.getInt("entrenchment"), r.getInt("corruption_pct"), r.getInt("last_circuit_season"));
    }

    /**
     * Secondary administrative Control (0-90%) projected by nearby Bailiwicks onto chunk (cx, cz).
     * Clean, recently-visited bailiwicks project strong administrative grip into far-flung territories!
     */
    public int projectedBailiwickControl(String titleId, int cx, int cz) throws SQLException {
        String polity = s.politics.nation(titleId);
        String lookup = polity == null ? titleId : polity;
        int season = currentSeason();
        int best = 0;
        for (var b : bailiwicks(lookup)) {
            int dist = Math.abs(b.seatCx() - cx) + Math.abs(b.seatCz() - cz);
            if (dist > b.radius()) continue;
            int raw = Math.max(0, 82 - dist * 5);
            int net = raw * (100 - b.corruptionPct()) / 100;
            if (season - b.lastCircuitSeason() <= 2) {
                net = Math.min(95, net + 15); // Königsumritt Royal Presence aura!
            }
            best = Math.max(best, net);
        }
        return best;
    }

    /** Corruption siphon percentage (0-45%) deducted from local depot tax yield in uninspected bailiwicks. */
    public int bailiffSiphonPercent(String titleId, int cx, int cz) throws SQLException {
        String polity = s.politics.nation(titleId);
        String lookup = polity == null ? titleId : polity;
        int worst = 0;
        for (var b : bailiwicks(lookup)) {
            int dist = Math.abs(b.seatCx() - cx) + Math.abs(b.seatCz() - cz);
            if (dist <= b.radius()) worst = Math.max(worst, b.corruptionPct());
        }
        return worst;
    }

    /**
     * Seasonal bureaucratic cycle:
     * - Pays Court Officers & Bailiffs from treasury (unpaid bailiffs rapidly entrench and siphon taxes).
     * - Applies Justiciar anti-tyranny & anti-corruption oversight.
     * - Advances agency drift when rulers fail to conduct Königsumritt Royal Circuit visits for >= 3 seasons.
     */
    public void onSeasonAdvance(int newSeason) throws SQLException {
        var polities = new HashSet<String>();
        try (var q = s.sql("SELECT DISTINCT polity FROM court_office UNION SELECT DISTINCT polity FROM bailiwick");
             var r = q.executeQuery()) {
            while (r.next()) polities.add(r.getString(1));
        }

        for (String polity : polities) {
            boolean hasJusticiar = hasOfficer(polity, CourtRole.JUSTICIAR);
            if (hasJusticiar && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='ruler_tyranny'") != null) {
                int curTyr = s.number("SELECT tyranny FROM ruler_tyranny WHERE polity=?", polity);
                if (curTyr > 0) {
                    s.update("UPDATE ruler_tyranny SET tyranny=? WHERE polity=?", Math.max(0, curTyr - 3), polity);
                }
            }

            boolean hasTreasuryTable = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='treasury'") != null;
            int grain = hasTreasuryTable ? s.number("SELECT grain FROM treasury WHERE title=?", polity) : 0;

            for (var b : bailiwicks(polity)) {
                boolean paid = false;
                if (grain >= b.stipend()) {
                    grain -= b.stipend();
                    if (hasTreasuryTable) s.update("UPDATE treasury SET grain=? WHERE title=?", grain, polity);
                    paid = true;
                }
                int seasonsWithoutVisit = Math.max(0, newSeason - b.lastCircuitSeason());
                int entrenchGain = 0;
                int corruptGain = 0;
                if (!paid) {
                    entrenchGain += 25;
                    corruptGain += 15;
                }
                if (seasonsWithoutVisit >= 3) {
                    entrenchGain += 12;
                    corruptGain += 8;
                } else if (paid && seasonsWithoutVisit <= 1) {
                    corruptGain -= 5;
                }
                if (hasJusticiar && entrenchGain > 0) {
                    entrenchGain = Math.max(1, entrenchGain * 60 / 100);
                    corruptGain = Math.max(0, corruptGain * 60 / 100);
                }
                int nextEntrench = Math.clamp(b.entrenchment() + entrenchGain, 0, 100);
                int nextCorrupt = Math.clamp(b.corruptionPct() + corruptGain, 0, 45);
                s.update("UPDATE bailiwick SET entrenchment=?,corruption_pct=? WHERE id=?", nextEntrench, nextCorrupt, b.id());
            }
        }
    }

    /**
     * Königsumritt (国王/诸侯巡幸驻跸按治礼):
     * Performed when the Sovereign OR their Court Justiciar physically visits the Bailiwick's seat chunk!
     */
    public void performRoyalCircuit(String inspectorActor, String bailiwickId, int inspectorCx, int inspectorCz) throws SQLException {
        var b = bailiwick(bailiwickId);
        var root = s.title(b.polity());
        boolean isRuler = root.seal().equals(inspectorActor) && root.lawful().equals(inspectorActor);
        boolean isJusticiar = holdsRole(b.polity(), CourtRole.JUSTICIAR, inspectorActor);
        require(isRuler || isJusticiar, "须由本领君主亲临巡幸，或遣宫廷大法官（Hofrichter）持节按治");
        require(Math.abs(inspectorCx - b.seatCx()) <= 1 && Math.abs(inspectorCz - b.seatCz()) <= 1,
                "巡幸驻跸须亲临管署驻地区块 (" + b.seatCx() + ", " + b.seatCz() + ") 一格邻域内");
        int season = currentSeason();
        int nextEntrench = Math.max(0, b.entrenchment() - 45);
        s.update("UPDATE bailiwick SET corruption_pct=0,entrenchment=?,last_circuit_season=? WHERE id=?",
                nextEntrench, season, bailiwickId);
        s.politics.log("crown".equals(b.polity()) ? Politics.EMPIRE : null, "crown".equals(b.polity()) ? null : b.polity(),
                (isRuler ? "君主巡幸驻跸（Königsumritt）" : "大法官持节按治") + "【" + b.name() + "】，肃清积弊，地方控制度大振");
    }

    /**
     * Dismisses a local Bailiff. If the bailiff has entrenched (>= 70) without being audited first,
     * forcible removal provokes ministerial resistance (+12 Tyranny).
     */
    public void dismissBailiff(String rulerActor, String bailiwickId) throws SQLException {
        var b = bailiwick(bailiwickId);
        new Charters(s).acts(b.polity(), rulerActor);
        if (b.entrenchment() >= 70 && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='ruler_tyranny'") != null) {
            int cur = s.number("SELECT tyranny FROM ruler_tyranny WHERE polity=?", b.polity());
            s.update("INSERT OR REPLACE INTO ruler_tyranny VALUES(?,?)", b.polity(), Math.min(200, cur + 12));
        }
        s.update("DELETE FROM bailiwick WHERE id=?", bailiwickId);
    }

    /**
     * Ministerial Feudalization (家人代诉官坐大采邑化 Ministerialen-Erblehen):
     * When a ruler neglects a bailiwick until Entrenchment reaches 100, the entrenched Ministerialis
     * converts the bailiwick seat into a hereditary Knightly Fief (采邑骑士, 6th Heerschild)!
     */
    public String claimMinisterialFief(String bailiffActor, String bailiwickId) throws SQLException {
        return s.atomic(() -> {
            var b = bailiwick(bailiwickId);
            require(b.bailiff().equals(bailiffActor), "须由现任在职代诉官本人主张世袭采邑化");
            require(b.entrenchment() >= 100, "代诉官坐大值尚未满 100（当前 " + b.entrenchment() + "），仍属流任官署");
            String fiefId = "fief_" + b.id();
            if (fiefId.length() > 24) fiefId = fiefId.substring(0, 24);
            require(s.value("SELECT id FROM title WHERE id=?", fiefId) == null, "该管署采邑头衔已存在");
            require(b.polity().equals(s.owner(b.seatCx(), b.seatCz())), "驻地区块已非原宗主直辖");

            s.titleRow(fiefId, b.name() + "骑士领", "采邑骑士", b.polity(), "封契", bailiffActor, b.seatCx(), b.seatCz());
            s.politics.attach(s.title(fiefId));
            s.update("UPDATE land SET title=? WHERE x=? AND z=?", fiefId, b.seatCx(), b.seatCz());
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='office'") != null) {
                int period = Math.max(1, s.number("SELECT v FROM setting WHERE k='period'"));
                s.update("INSERT OR REPLACE INTO office(id,start,hereditary) VALUES(?,?,1)", fiefId, period);
            }
            s.update("DELETE FROM bailiwick WHERE id=?", bailiwickId);
            s.update("INSERT INTO instrument(title,period,event) VALUES(?,COALESCE((SELECT v FROM setting WHERE k='period'),1),?)",
                    fiefId, "代诉官久任坐大，依家人骑士惯例转为世袭采邑（Ministerialen-Erblehen）");
            return fiefId;
        });
    }

    /** Diegetic Königsumritt in 3D World: Sneak + Right-Click a Manor Hall Lectern with a Sword or Blaze Rod Scepter! */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDiegeticRoyalCircuit(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (p.getWorld() != realm.world || !p.isSneaking()) return;
        Block clicked = e.getClickedBlock();
        if (clicked == null || clicked.getType() != Material.LECTERN) return;
        Material held = p.getInventory().getItemInMainHand().getType();
        if (!held.name().endsWith("_SWORD") && held != Material.BLAZE_ROD && held != Material.WRITTEN_BOOK) return;

        int cx = clicked.getX() >> 4, cz = clicked.getZ() >> 4;
        String actor = p.getUniqueId().toString();
        try {
            String bid = s.value("""
                SELECT id FROM bailiwick
                WHERE abs(seat_cx-?)<=1 AND abs(seat_cz-?)<=1 LIMIT 1""", cx, cz);
            if (bid == null) return;
            performRoyalCircuit(actor, bid, cx, cz);
            e.setCancelled(true);
            var bw = bailiwick(bid);
            Location fx = clicked.getLocation().add(0.5, 1.3, 0.5);
            realm.world.spawnParticle(Particle.TOTEM_OF_UNDYING, fx, 32, 0.4, 0.5, 0.4, 0.08);
            realm.world.playSound(fx, Sound.BLOCK_BELL_RESONATE, 1.2f, 1.0f);
            realm.world.playSound(fx, Sound.ITEM_GOAT_HORN_SOUND_1, 1.0f, 1.15f);
            realm.changed();
            Bukkit.broadcast(Component.text("◆ 巡幸驻跸礼（Königsumritt）：" + realm.display(actor) + " 亲临【"
                    + bw.name() + "】按剑考绩，肃清贪腐积弊，全境控制度跃升 +15%！", NamedTextColor.GOLD));
        } catch (IllegalArgumentException | SQLException ex) {
            p.sendActionBar(Component.text(ex.getMessage(), NamedTextColor.RED));
        }
    }

    // ==================== 3. Player Dialog & Command Interface ====================

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        String sub = a.length >= 2 ? a[1].toLowerCase(Locale.ROOT) : "menu";
        switch (sub) {
            case "appointform" -> {
                RealmService.usage(a.length == 4, "office appointform <领邦ID> <角色>");
                CourtRole role = CourtRole.parse(a[3]);
                DiplomacyDesk.form(p, "册命" + role.label + "（" + role.germanTitle + "）",
                        role.summary, "realm office appoint " + a[2] + " " + role.name(),
                        List.of(new DiplomacyDesk.Field("holder", "受任玩家名或族人号", "", 32),
                                new DiplomacyDesk.Field("stipend", "每季公粮俸禄（0-32）", "2", 4)));
            }
            case "appoint" -> {
                RealmService.usage(a.length == 6, "office appoint <领邦ID> <角色> <受任人> <季俸>");
                String holder = realm.charters.grantee(a[4]);
                appointCourtOfficer(actor, a[2], CourtRole.parse(a[3]), holder, Integer.parseInt(a[5]));
                realm.changed();
                openBureaucracyDialog(p, a[2]);
            }
            case "dismiss" -> {
                RealmService.usage(a.length == 4, "office dismiss <领邦ID> <角色>");
                dismissCourtOfficer(actor, a[2], CourtRole.parse(a[3]));
                realm.changed();
                openBureaucracyDialog(p, a[2]);
            }
            case "bailiwickform" -> {
                RealmService.usage(a.length == 3, "office bailiwickform <领邦ID>");
                int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
                DiplomacyDesk.form(p, "设立地方代诉官管署（Amt / Vogtei）",
                        "以脚下区块 (" + cx + "," + cz + ") 为驻署投射次级控制度。须定期发俸并亲临巡幸按治，否则代诉官将贪腐坐大乃至转为世袭采邑。",
                        "realm office bailiwick " + a[2] + " " + cx + " " + cz,
                        List.of(new DiplomacyDesk.Field("id", "管署英文代号", "", 20),
                                new DiplomacyDesk.Field("name", "管署中文名", "", 24),
                                new DiplomacyDesk.Field("bailiff", "代诉官玩家名或族人号", "", 32),
                                new DiplomacyDesk.Field("params", "辖境半径(4-12) 季俸(1-32)", "8 4", 12)));
            }
            case "bailiwick" -> {
                RealmService.usage(a.length == 10, "office bailiwick <领邦ID> <cx> <cz> <id> <name> <代诉官> <半径> <季俸>");
                String bailiff = realm.charters.grantee(a[7]);
                establishBailiwick(actor, a[2], a[5], a[6], bailiff,
                        Integer.parseInt(a[3]), Integer.parseInt(a[4]), Integer.parseInt(a[8]), Integer.parseInt(a[9]));
                realm.changed();
                openBureaucracyDialog(p, a[2]);
            }
            case "circuit" -> {
                RealmService.usage(a.length == 3, "office circuit <管署ID>");
                var bw = bailiwick(a[2]);
                int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
                performRoyalCircuit(actor, a[2], cx, cz);
                realm.changed();
                p.sendMessage(Component.text("◆ 巡幸考绩完成：【" + bw.name() + "】贪腐清零，控制度获得巡幸加持！", NamedTextColor.GOLD));
                openBureaucracyDialog(p, bw.polity());
            }
            case "removebailiff" -> {
                RealmService.usage(a.length == 3, "office removebailiff <管署ID>");
                var bw = bailiwick(a[2]);
                dismissBailiff(actor, a[2]);
                realm.changed();
                openBureaucracyDialog(p, bw.polity());
            }
            case "feudalize" -> {
                RealmService.usage(a.length == 3, "office feudalize <管署ID>");
                String fief = claimMinisterialFief(actor, a[2]);
                realm.changed();
                p.sendMessage(Component.text("◆ 家人骑士采邑化成立：你已将久任管署转化为世袭骑士领【" + s.title(fief).name() + "】！", NamedTextColor.GOLD));
                openBureaucracyDialog(p, null);
            }
            default -> openBureaucracyDialog(p, a.length >= 2 && s.safeTitleName(a[1], null) != null ? a[1] : null);
        }
    }

    public void openBureaucracyDialog(Player p, String explicitPolity) throws SQLException {
        String actor = p.getUniqueId().toString();
        String polity = explicitPolity;
        if (polity == null) {
            int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
            String owner = s.owner(cx, cz);
            if (owner != null) polity = s.politics.nation(owner) == null ? "crown" : s.politics.nation(owner);
            if (polity == null) {
                polity = s.value("SELECT id FROM title WHERE seal=? AND (parent IS NULL OR id IN (SELECT id FROM nation)) LIMIT 1", actor);
            }
            if (polity == null) polity = "crown";
        }
        var root = s.title(polity);
        boolean isRuler = actor.equals(root.seal()) && actor.equals(root.lawful());

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("【" + root.name() + " · 宫廷五官与家人代诉官署】\n"
                + "中世纪远疆无法仅靠君主一人遥领。委任宫廷五官（Hofämter）可获全局行政军事加成；在远方重镇设立地方代诉官署（Amt/Vogtei）可投射最高 82% 次级控制度。提示：君主或大法官潜行持剑/权杖轻叩驻署讲台即可现场举行【巡幸驻跸礼（Königsumritt）】！"));

        var activeMap = new EnumMap<CourtRole, CourtOfficer>(CourtRole.class);
        for (var o : officers(polity)) activeMap.put(o.role(), o);
        for (var role : CourtRole.values()) {
            var cur = activeMap.get(role);
            if (cur == null) {
                body.add(text("◇ " + role.label + "（" + role.germanTitle + "）：悬缺　｜　" + role.summary));
                if (isRuler) buttons.add(command("册命" + role.label, "realm office appointform " + polity + " " + role.name()));
            } else {
                body.add(text("◆ " + role.label + "（" + role.germanTitle + "）：" + realm.display(cur.holder())
                        + "（季俸 " + cur.stipend() + " 粮）\n   " + role.summary));
                if (isRuler) buttons.add(command("免去" + role.label, "realm office dismiss " + polity + " " + role.name()));
            }
        }

        var bws = bailiwicks(polity);
        if (bws.isEmpty()) {
            body.add(text("地方管署：尚无外派代诉官署（远疆控制度随驿道距离自然衰减）。"));
        } else {
            int season = currentSeason();
            for (var bw : bws) {
                boolean aura = season - bw.lastCircuitSeason() <= 2;
                body.add(text("▣ 管署【" + bw.name() + "】(" + bw.seatCx() + "," + bw.seatCz() + " 半径 " + bw.radius()
                        + ") · 代诉官 " + realm.display(bw.bailiff())
                        + "\n   贪腐截留 " + bw.corruptionPct() + "% ｜ 坐大值 " + bw.entrenchment() + "/100"
                        + (aura ? " ｜ 【巡幸余威 +15% 控制】" : " ｜ 距上次巡幸 " + (season - bw.lastCircuitSeason()) + " 季")));
                if (isRuler || holdsRole(polity, CourtRole.JUSTICIAR, actor)) {
                    buttons.add(command("现场巡幸按治 · " + bw.name(), "realm office circuit " + bw.id()));
                }
                if (isRuler) {
                    buttons.add(command("罢免代诉官 · " + bw.name(), "realm office removebailiff " + bw.id()));
                }
                if (actor.equals(bw.bailiff()) && bw.entrenchment() >= 100) {
                    buttons.add(command("主张世袭采邑化 · " + bw.name(), "realm office feudalize " + bw.id()));
                }
            }
        }
        if (isRuler) {
            buttons.add(command("在脚下设地方管署", "realm office bailiwickform " + polity));
        }
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "宫廷职官与代诉官署 · " + root.name(), body, List.of(), buttons, 2);
    }
}
