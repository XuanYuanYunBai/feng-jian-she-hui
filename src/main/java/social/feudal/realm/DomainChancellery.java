package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Rich, Complex, yet Non-Tedious Domain Governance (`领政枢密院`):
 * - Replaces repetitive daily micro-clicking with high-level CK3/EU5 Institutional Statecraft:
 *   1. Macro Seasonal Domain Focus Edicts (`施政方略`: Landesausbau, Heeresreform, Handelsblüte, Landfrieden)
 *   2. Automated Chancellery Delegation (`枢密总管自动综理`: court officers & bailiffs settle routine road upkeep,
 *      anti-corruption audits, and estate equilibrium automatically per season)
 *   3. Contextual Feudal Court Petitions & Constitutional Rulings (`阶层陈情与宪制裁断`: meaningful structural
 *      dilemmas emerging from the realm's actual workshops, forests, mines, and trade routes).
 */
public final class DomainChancellery {
    public enum EdictFocus {
        LANDESAUSBAU("垦殖兴农", "三圃地力衰减减半、开放招垦庄民增长 +20%、战后焦土自然恢复加快"),
        HEERESREFORM("武备整军", "全军地域兵种维持战力 +10%、边境区块综合城防分 +10、战时民兵动员上限提升"),
        HANDELSBLUTE("通商惠工", "柔性多方块工坊二级制成品每批产出 +1、全境市场准入度 +12%、市民阶层满意度 +8"),
        LANDFRIEDEN("巡法肃贪", "境内驿道匪患险度 -30%、远疆代诉官署贪腐滋生减半、边陲控制度 +8%");

        public final String label;
        public final String effectSummary;

        EdictFocus(String label, String effectSummary) {
            this.label = label;
            this.effectSummary = effectSummary;
        }

        public static EdictFocus parse(String raw) {
            if (raw == null) return LANDESAUSBAU;
            for (var f : values()) {
                if (f.name().equalsIgnoreCase(raw) || f.label.equals(raw)) return f;
            }
            throw new IllegalArgumentException("未知施政方略：" + raw);
        }
    }

    public enum PetitionArchetype {
        GUILD_CLOTH_PRIVILEGE(
                "织造行会专卖诉状",
                "城内织造行会呈请禁止乡野私设自由织机，以垄断【精纺呢绒】印章；乡野庄户则恳请保留农闲绩麻织布之权。",
                "准许城市行会专卖（市民满意度 +14，平民 -8，商路信誉提升）",
                "敕许乡野自由织造（平民满意度 +14，市民 -6，庄园副业增收）"),
        ROYAL_FOREST_RESERVE(
                "林莽封山与公地采樵案",
                "封臣骑士请求将境内林区划为贵族禁猎与【栋梁硬木】官林；自由农与矿工则申诉深井坑木与冬薪紧缺。",
                "划定贵族封山官林（贵族满意度 +14，平民 -8，重骑与卫队士气提升）",
                "开放公地采樵坑木（平民满意度 +12，贵族 -6，矿场支护与重建顺畅）"),
        MINING_SAFETY_AND_TITHE(
                "深井矿税与修院监护公断",
                "高地矿场主请求宽免本季什一矿税以扩采深层铁煤；教士团则要求由修院药庐监护矿工安全并抽拨义诊公份。",
                "宽免矿税激励深采（市民满意度 +12，教士 -6，工坊矿冶活力提升）",
                "敕命修院监护矿工（教士满意度 +12，平民 +8，庄园防疫丁口稳固）"),
        CARAVAN_SAFE_CONDUCT_CLAIM(
                "过境商队护镖赔付案",
                "外邦行商申诉途经本邦边道时遭遇路匪惊扰，请求依帝国通行惯例由公库先行抚恤，或移交地方代诉官严缉追赃。",
                "公库抚恤以彰商誉（市民满意度 +12，消除本邦 5 点暴政非议）",
                "责成代诉官严缉追赃（贵族满意度 +10，控制度稳固，但代诉官坐大 +8）");

        public final String title;
        public final String dilemma;
        public final String optionALabel;
        public final String optionBLabel;

        PetitionArchetype(String title, String dilemma, String optionALabel, String optionBLabel) {
            this.title = title;
            this.dilemma = dilemma;
            this.optionALabel = optionALabel;
            this.optionBLabel = optionBLabel;
        }
    }

    public record EdictState(String polity, EdictFocus focus, boolean autoStewardship, int changedSeason) {}

    public record PetitionCase(int id, String polity, PetitionArchetype archetype, int season, String status, String resolution) {}

    public record ChancelleryDigest(String polity, EdictFocus focus, boolean autoStewardship,
                                    int subFiefCount, int manorCount, int workshopCount,
                                    int zocFortCount, int repairedRoads, int suppressedCorruption) {}

    private final RealmStore s;
    private final RealmService realm;

    public DomainChancellery(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;

        s.update("""
            CREATE TABLE IF NOT EXISTS domain_edict(
              polity TEXT PRIMARY KEY REFERENCES title(id),
              focus TEXT NOT NULL DEFAULT 'LANDESAUSBAU',
              auto_stewardship INTEGER NOT NULL DEFAULT 1,
              changed_season INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS domain_petition(
              id INTEGER PRIMARY KEY,
              polity TEXT NOT NULL REFERENCES title(id),
              archetype TEXT NOT NULL,
              season INTEGER NOT NULL,
              status TEXT NOT NULL DEFAULT '待裁断',
              resolution TEXT)""");
    }

    public EdictState edictOf(String polityId) throws SQLException {
        try (var q = s.sql("SELECT focus, auto_stewardship, changed_season FROM domain_edict WHERE polity=?", polityId);
             var r = q.executeQuery()) {
            if (r.next()) {
                return new EdictState(polityId, EdictFocus.parse(r.getString(1)), r.getInt(2) != 0, r.getInt(3));
            }
        }
        return new EdictState(polityId, EdictFocus.LANDESAUSBAU, true, 0);
    }

    public EdictState enactFocus(String polityId, String actor, EdictFocus focus, int currentSeason) throws SQLException {
        require(actor.equals(s.title(polityId).seal()), "须由领邦实际持印人颁定施政方略");
        EdictState prev = edictOf(polityId);
        s.update("INSERT OR REPLACE INTO domain_edict VALUES(?,?,?,?)",
                polityId, focus.name(), prev.autoStewardship() ? 1 : 0, currentSeason);
        if (focus == EdictFocus.HANDELSBLUTE && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='estate_standing'") != null) {
            EstatesLedger el = realm != null && realm.estates != null ? realm.estates : new EstatesLedger(s, null);
            el.adjustSatisfaction(polityId, EstatesLedger.Estate.BURGHERS, 6);
        }
        return edictOf(polityId);
    }

    public boolean toggleAutoStewardship(String polityId, String actor) throws SQLException {
        require(actor.equals(s.title(polityId).seal()), "须由领邦实际持印人开关枢密总管自动综理");
        EdictState prev = edictOf(polityId);
        boolean next = !prev.autoStewardship();
        s.update("INSERT OR REPLACE INTO domain_edict VALUES(?,?,?,?)",
                polityId, prev.focus().name(), next ? 1 : 0, prev.changedSeason());
        return next;
    }

    /**
     * Generates at most ONE meaningful contextual Petition per season for a polity (zero spam, rich statecraft).
     */
    public PetitionCase ensureSeasonalPetition(String polityId, int currentSeason) throws SQLException {
        try (var q = s.sql("""
            SELECT id, archetype, season, status, resolution FROM domain_petition
            WHERE polity=? AND (status='待裁断' OR season=?) ORDER BY id DESC LIMIT 1""", polityId, currentSeason);
             var r = q.executeQuery()) {
            if (r.next()) {
                return new PetitionCase(r.getInt(1), polityId, PetitionArchetype.valueOf(r.getString(2)),
                        r.getInt(3), r.getString(4), r.getString(5));
            }
        }

        // Pick archetype organically from the polity's actual structures & geography!
        PetitionArchetype chosen;
        boolean hasWeaverOrStall = (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='flexible_structure'") != null
                && s.number("SELECT count(*) FROM flexible_structure WHERE polity=? AND kind='WEAVER_GUILD'", polityId) > 0)
                || (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='stall'") != null
                && s.number("SELECT count(*) FROM stall WHERE x IS NOT NULL") > 0 && currentSeason % 4 == 1);
        boolean hasPit = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='pit'") != null
                && s.number("SELECT count(*) FROM pit WHERE title=?", polityId) > 0;
        if (hasWeaverOrStall) chosen = PetitionArchetype.GUILD_CLOTH_PRIVILEGE;
        else if (hasPit) chosen = PetitionArchetype.MINING_SAFETY_AND_TITHE;
        else if (Math.floorMod(Objects.hash(polityId, currentSeason), 2) == 0) chosen = PetitionArchetype.ROYAL_FOREST_RESERVE;
        else chosen = PetitionArchetype.CARAVAN_SAFE_CONDUCT_CLAIM;

        s.update("INSERT INTO domain_petition(polity,archetype,season,status) VALUES(?,?,?,'待裁断')",
                polityId, chosen.name(), currentSeason);
        int id = s.number("SELECT last_insert_rowid()");
        return new PetitionCase(id, polityId, chosen, currentSeason, "待裁断", null);
    }

    public String ruleOnPetition(int petitionId, String actor, boolean chooseOptionA) throws SQLException {
        String polity;
        PetitionArchetype arch;
        try (var q = s.sql("SELECT polity, archetype, status FROM domain_petition WHERE id=?", petitionId);
             var r = q.executeQuery()) {
            require(r.next(), "未找到陈情案卷 #" + petitionId);
            require("待裁断".equals(r.getString(3)), "该陈情案已宣判归档");
            polity = r.getString(1);
            arch = PetitionArchetype.valueOf(r.getString(2));
        }
        require(actor.equals(s.title(polity).seal()), "须由本邦持印君主亲批宪制裁断");

        EstatesLedger el = (realm != null && realm.estates != null) ? realm.estates : new EstatesLedger(s, null);
        String verdictSummary;
        switch (arch) {
            case GUILD_CLOTH_PRIVILEGE -> {
                if (chooseOptionA) {
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, 12);
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.NOBILITY, -6);
                    verdictSummary = "准许城市织造行会专卖印章（市民庄户 +12，贵族 -6）";
                } else {
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.NOBILITY, 8);
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, 6);
                    verdictSummary = "敕许乡野庄户自由绩麻织造（庄户与领主并益）";
                }
            }
            case ROYAL_FOREST_RESERVE -> {
                if (chooseOptionA) {
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.NOBILITY, 14);
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, -8);
                    verdictSummary = "划定贵族封山猎苑与官林（贵族 +14，平民 -8）";
                } else {
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, 12);
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.NOBILITY, -6);
                    verdictSummary = "维持林莽公地采樵与坑木供应（平民 +12，贵族 -6）";
                }
            }
            case MINING_SAFETY_AND_TITHE -> {
                if (chooseOptionA) {
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, 12);
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.CLERGY, -6);
                    verdictSummary = "宽免本季深井什一矿税以促钢煤产出（市民 +12，教士 -6）";
                } else {
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.CLERGY, 12);
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, 8);
                    verdictSummary = "敕命修院药庐监护矿工安全与防疫（教士 +12，平民 +8）";
                }
            }
            default -> {
                if (chooseOptionA) {
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.BURGHERS, 12);
                    if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='tyranny'") != null) {
                        FeudalContracts fc = realm != null && realm.contracts != null ? realm.contracts : new FeudalContracts(s, null);
                        fc.addTyranny(polity, -5);
                    }
                    verdictSummary = "开库抚恤受劫行商以树帝国商誉（市民 +12，暴政 -5）";
                } else {
                    el.adjustSatisfaction(polity, EstatesLedger.Estate.NOBILITY, 10);
                    if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='bailiwick'") != null) {
                        s.update("UPDATE bailiwick SET entrenchment = min(100, entrenchment + 8) WHERE polity=?", polity);
                    }
                    verdictSummary = "责成地方代诉官严缉路匪追赃（贵族 +10，代诉官坐大 +8）";
                }
            }
        }
        s.update("UPDATE domain_petition SET status='已裁断', resolution=? WHERE id=?", verdictSummary, petitionId);
        return verdictSummary;
    }

    /**
     * Executes non-tedious Automated Seasonal Delegation (`枢密总管自动综理`) and compiles a single clean digest!
     */
    public ChancelleryDigest runAutomatedStewardshipAudit(String polityId, int currentSeason) throws SQLException {
        EdictState edict = edictOf(polityId);
        int subFiefs = s.number("SELECT count(*) FROM title WHERE parent=?", polityId);
        int manors = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='dwelling_jurisdiction'") != null
                ? s.number("SELECT count(*) FROM dwelling_jurisdiction WHERE district=? OR title=?", polityId, polityId) : 0;
        int workshops = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='flexible_structure'") != null
                ? s.number("SELECT count(*) FROM flexible_structure WHERE polity=?", polityId) : 0;

        int zocForts = 0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='campaign_war'") != null) {
            CampaignWarfare cw = realm != null && realm.campaigns != null ? realm.campaigns : new CampaignWarfare(s, null);
            try (var q = s.sql("SELECT x, z FROM land WHERE title=? OR title IN (SELECT id FROM title WHERE parent=?) LIMIT 64",
                    polityId, polityId); var r = q.executeQuery()) {
                while (r.next()) {
                    if (cw.evaluateSectorDefense(r.getInt(1), r.getInt(2)).projectsZoc()) zocForts++;
                }
            }
        }

        int repairedRoads = 0, suppressedCorruption = 0;
        if (edict.autoStewardship()) {
            // If Court Seneschal or Hofrichter is appointed, automatically curb peripheral bailiff corruption & minor devastation!
            boolean hasSeneschal = false, hasJudge = false;
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='court_office'") != null) {
                ImperialBureaucracy bur = realm != null && realm.bureaucracy != null ? realm.bureaucracy : new ImperialBureaucracy(s, null);
                hasSeneschal = bur.hasOfficer(polityId, ImperialBureaucracy.CourtRole.SENESCHAL);
                hasJudge = bur.hasOfficer(polityId, ImperialBureaucracy.CourtRole.JUSTICIAR);
            }
            if ((hasJudge || edict.focus() == EdictFocus.LANDFRIEDEN)
                    && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='bailiwick'") != null) {
                suppressedCorruption = s.update("""
                    UPDATE bailiwick SET corruption_pct = max(0, corruption_pct - 6)
                    WHERE polity=? AND corruption_pct > 0""", polityId);
            }
            if ((hasSeneschal || edict.focus() == EdictFocus.LANDESAUSBAU)
                    && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_devastation'") != null) {
                repairedRoads = s.update("""
                    UPDATE chunk_devastation SET devastation = max(0, devastation - 8)
                    WHERE devastation > 0 AND EXISTS(
                      SELECT 1 FROM land l WHERE l.x=chunk_devastation.cx AND l.z=chunk_devastation.cz
                      AND (l.title=? OR l.title IN (SELECT id FROM title WHERE parent=?)))""", polityId, polityId);
                s.update("DELETE FROM chunk_devastation WHERE devastation <= 0");
            }
        }
        return new ChancelleryDigest(polityId, edict.focus(), edict.autoStewardship(),
                subFiefs, manors, workshops, zocForts, repairedRoads, suppressedCorruption);
    }

    // ==================== COMMAND & DIALOG UI (/realm govern) ====================

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        String local = s.owner(cx, cz);
        String polity = local != null ? (s.politics.nation(local) == null ? "crown" : s.politics.nation(local))
                : s.value("SELECT id FROM title WHERE seal=? ORDER BY parent IS NOT NULL, id LIMIT 1", actor);
        if (polity == null) polity = "crown";

        if (a.length >= 2) {
            switch (a[1]) {
                case "focus" -> {
                    RealmService.usage(a.length == 4, "govern focus 领邦 方略");
                    var st = enactFocus(a[2], actor, EdictFocus.parse(a[3]), realm.manors.register.season());
                    p.sendMessage(Component.text("◆ 枢密颁令：【" + s.title(a[2]).name() + "】确立国策重心为「"
                            + st.focus().label + "」！", NamedTextColor.GOLD));
                    polity = a[2];
                }
                case "autosteward" -> {
                    RealmService.usage(a.length == 3, "govern autosteward 领邦");
                    boolean on = toggleAutoStewardship(a[2], actor);
                    p.sendMessage("枢密总管自动综理已" + (on ? "【开启】（宫相与大法官按季自动抚平边疆贪腐与轻微焦土，免除琐碎点按）" : "【关闭】"));
                    polity = a[2];
                }
                case "rule" -> {
                    RealmService.usage(a.length == 4, "govern rule 案号 A|B");
                    int pid = Integer.parseInt(a[2]);
                    String res = ruleOnPetition(pid, actor, "A".equalsIgnoreCase(a[3]));
                    p.sendMessage(Component.text("◆ 宪制裁断生效：" + res, NamedTextColor.GOLD));
                }
                default -> polity = a[1];
            }
        }
        openChancelleryDialog(p, polity);
    }

    public void openChancelleryDialog(Player p, String polityId) throws SQLException {
        String actor = p.getUniqueId().toString();
        var title = s.title(polityId);
        int season = realm.manors.register.season();
        ChancelleryDigest dig = runAutomatedStewardshipAudit(polityId, season);
        PetitionCase pet = ensureSeasonalPetition(polityId, season);

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text(title.name() + " · 领政枢密院（以宏观国策、职官委任与宪制裁断统御繁复领务，免除琐碎日常点按）"));
        body.add(text("当前施政方略：【" + dig.focus().label + "】 —— " + dig.focus().effectSummary));
        body.add(text("疆域综览：下辖次级封邑 " + dig.subFiefCount() + " 处 ｜ 私庄聚落 " + dig.manorCount()
                + " 座 ｜ 柔性专精工坊 " + dig.workshopCount() + " 座 ｜ 3×3 要塞控制区(ZOC)边堡 " + dig.zocFortCount() + " 座"
                + " ｜ 枢密自动综理：" + (dig.autoStewardship() ? "已开启" : "已停用")));

        body.add(text("本季阶层陈情案 #" + pet.id() + " · 【" + pet.archetype().title + "】（" + pet.status() + "）\n"
                + pet.archetype().dilemma
                + (pet.resolution() != null ? "\n已作裁断：" + pet.resolution() : "")));

        if (actor.equals(title.seal())) {
            if ("待裁断".equals(pet.status())) {
                buttons.add(command("裁断甲：" + pet.archetype().optionALabel.substring(0, Math.min(16, pet.archetype().optionALabel.length())),
                        "realm govern rule " + pet.id() + " A"));
                buttons.add(command("裁断乙：" + pet.archetype().optionBLabel.substring(0, Math.min(16, pet.archetype().optionBLabel.length())),
                        "realm govern rule " + pet.id() + " B"));
            }
            for (EdictFocus f : EdictFocus.values()) {
                if (f != dig.focus()) {
                    buttons.add(command("改行国策 · " + f.label, "realm govern focus " + polityId + " " + f.name()));
                }
            }
            buttons.add(command(dig.autoStewardship() ? "停用枢密自动综理" : "开启枢密自动综理",
                    "realm govern autosteward " + polityId));
        }

        buttons.add(command("展开三层嵌套疆域图", "realm map"));
        buttons.add(command("宫廷五官与代诉官署", "realm office " + polityId));
        buttons.add(command("柔性多方块专精工坊", "realm workshop"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "领政枢密院 · " + title.name(), body, List.of(), buttons, 2);
    }
}
