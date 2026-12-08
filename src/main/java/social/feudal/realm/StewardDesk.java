package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import org.bukkit.entity.Player;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/** A player's unified Shift+F Management Ledger (经营簿), integrating geology, deep economy, trade, HRE institutions, and warfare. */
final class StewardDesk {
    private final RealmService realm;
    private final RealmStore s;

    StewardDesk(RealmService realm) { this.realm = realm; s = realm.store; }

    void open(Player p, String[] args) throws SQLException {
        realm.inWorld(p);
        String actor = p.getUniqueId().toString();
        var book = realm.families.book;
        int family = book.family(actor), rep = book.rep(family);
        if (family == 0 || rep == 0) { realm.families.run(p, new String[]{"family"}); return; }
        var homes = realm.diplomacy.column("SELECT id FROM manor WHERE owner=? ORDER BY cottage DESC,id", actor);
        var titles = realm.diplomacy.column("SELECT id FROM title WHERE seal=? ORDER BY id", actor);
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        var person = book.person(rep);
        int season = book.season();
        var phase = AgrarianClimate.SeasonPhase.of(season);
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        var zone = ProximityControl.Zone.at(realm.world, p.getLocation().getBlockX(), p.getLocation().getBlockY(), p.getLocation().getBlockZ());
        int troops = realm.retinues != null ? realm.retinues.activeCount(actor) : 0;
        int standCap = realm.retinues != null ? realm.retinues.maxRetinueCap(actor) : 4;
        int fieldCap = realm.retinues != null ? realm.retinues.maxFieldArmyCap(actor) : 8;

        body.add(text(s.value("SELECT name FROM family WHERE id=?", family) + " · " + person.name()
                + "　｜　第 " + season + " 季（" + phase.label + "）　｜　兵力 " + troops + "（亲卫 " + standCap + " / 战时总军团 " + fieldCap + "）"));
        String chunkOwner = s.owner(cx, cz);
        String ecoTag = (chunkOwner != null && realm.ecologies != null)
                ? " · " + realm.ecologies.ecologyOf(chunkOwner).label : " · 无主荒野";
        int fortScore = realm.campaigns != null ? realm.campaigns.evaluateSectorDefense(cx, cz).totalScore() : 0;
        int econDev = realm.economy != null ? realm.economy.effectiveDevelopmentAt(cx, cz) : 1;
        String geoTag = "";
        if (realm.geology != null) {
            var gp = realm.geology.profileAt(cx, cz);
            geoTag = gp.prospected() ? " · 矿脉【" + gp.mineralTier().label + "】" : " · 待探脉";
        }
        body.add(text("脚下风土　" + zone.label + "（" + zone.specialty + "）" + geoTag + ecoTag
                + "　｜　开发 " + econDev + "/30　｜　城防 " + fortScore + (fortScore >= CampaignWarfare.ZOC_FORT_THRESHOLD ? "(ZOC)" : "")
                + "　｜　准入 " + (realm.proximity != null ? realm.proximity.marketAccess(cx, cz) : 100) + "%"));

        if (homes.isEmpty()) {
            body.add(text("尚无私庄。潜行持【木棍或木锹】点两处对角即可免坐标划界，可先持铁镐潜行锤击裸岩【探明王脉与沃土】再择址立庄！"));
            buttons.add(command("选址与安家手册", "realm start"));
            buttons.add(command("地质贫富探矿", "realm prospect"));
            buttons.add(command("踏勘与边垦契帖", "realm territorialize"));
            buttons.add(command("寄居与营地", "realm family 家产"));
        } else {
            String home = args.length == 2 ? args[1] : homes.getFirst();
            require(homes.contains(home), "经营簿只显示自己管理的私庄");
            manor(home, rep, body, buttons);
            for (String id : homes) if (!id.equals(home)) buttons.add(command("换庄 · " + realm.manors.register.manor(id).name(), "realm journal " + id));
        }
        var heirs = book.successors(rep);
        body.add(text(heirs.isEmpty()
                ? "家档尚无可接续的男性。成年代表可在居住庄议婚，或与同门诸侯缔结联手受封契（Gesamthand）。"
                : "家档可接续 " + heirs.size() + " 人　首位 " + book.person(heirs.getFirst()).name()));

        buttons.add(command("深度经济建设与汇票", "realm economy"));
        buttons.add(command("诸侯铸币局与通胀", "realm mint"));
        buttons.add(command("贵族战俘地牢与士气", "realm ransom"));
        buttons.add(command("金玺七选侯与宣称权", "realm electors"));
        buttons.add(command("实景悬浮木牌与防疫", "realm signage"));
        buttons.add(command("地质贫富五级探矿", "realm prospect"));
        buttons.add(command("柔性三级专精工坊", "realm workshop"));
        buttons.add(command("领政枢密院(非琐碎)", "realm govern"));
        buttons.add(command("四层嵌套疆域与地质图", "realm map"));
        buttons.add(command("真实网页大地图同步", "realm webmap"));
        buttons.add(command("领土战役与要塞ZOC", "realm war"));
        buttons.add(command("九大兵种连队与民兵", "realm retinue"));
        buttons.add(command("七大攻城与反骑器械", "realm siege"));
        buttons.add(command("排他特产与跨邦贸易", "realm trade"));
        buttons.add(command("踏勘与渐进领地化", "realm territorialize"));
        buttons.add(command("帝国宪制生态", "realm ecology"));
        buttons.add(command("宫廷五官与代诉官署", "realm office"));
        buttons.add(command("封建契书与把柄", "realm contract"));
        buttons.add(command("三大阶层与王权", "realm diet"));
        buttons.add(command("四时农政与渡槽粮窖", "realm climate"));
        buttons.add(command("风土与控制度", "realm control"));
        buttons.add(command("驿道与公共货运", "realm freight"));
        buttons.add(command("货线治安与巡防", "realm patrol"));
        for (String id : realm.diplomacy.column("""
                SELECT f.title FROM fief_term f JOIN title v ON v.id=f.title JOIN title l ON l.id=v.parent
                WHERE (v.seal=? OR l.seal=?) AND f.state NOT IN ('已还','合法撤誓') ORDER BY f.title""", actor, actor))
            buttons.add(command("采邑 · " + s.title(id).name() + " · " + s.value("SELECT state FROM fief_term WHERE title=?", id), "realm fief " + id));
        for (String t : titles) buttons.add(command("治领 · " + s.title(t).name(), "realm stewardship " + t));
        buttons.add(command("商站与交易", "realm commerce"));
        buttons.add(command("家族与婚书", "realm family"));
        buttons.add(command("建筑与制度图谱", "realm buildings"));
        buttons.add(command("政治图册", "realm atlas"));
        if (p.hasPermission("feudal.realm.admin")) {
            buttons.add(command("地质勘测状态", "realm survey status"));
        }
        show(p, "封建社会 · 经营簿", body, List.of(), buttons, 2);
    }

    private void manor(String id, int rep, List<DialogBody> body, List<ActionButton> buttons) throws SQLException {
        var m = realm.manors.register.manor(id);
        int housing = s.number("SELECT housing FROM manor WHERE id=?", id);
        body.add(text(m.name() + "　" + m.residents() + " 人 / " + housing + " 住位　｜　完成供养 " + m.service() + " 季\n庄厅 " + m.x() + "，" + m.y() + "，" + m.z()));
        var pantry = realm.world.isChunkLoaded(m.x() >> 4, m.z() >> 4) ? realm.manors.foodBarrel(m) : null;
        if (pantry != null) {
            int stock = 0;
            for (var item : WarehouseFixtures.inventory(pantry).getContents()) if (ReliefOffice.plain(item)) stock += item.getAmount();
            int credit = s.number("SELECT ration_credit FROM manor WHERE id=?", id);
            int required = Math.ceilDiv(Math.max(0, m.residents() - credit), 100);
            body.add(text("厅仓面包 " + stock + "　｜　按当前人口，下季须取 " + required + " 个，持续公议供养另留 3 个。"));
        } else body.add(text("厅仓待现场查验，走近庄厅可看实存口粮。"));
        buttons.add(command("庄档与工坊", "realm manor " + id));
        String mill = s.value("SELECT id FROM mill WHERE manor=? ORDER BY id LIMIT 1", id);
        if (mill == null) buttons.add(command("登记本庄水磨", "realm millform " + id));
        else buttons.add(command("水磨与口粮工班", "realm mill " + mill));
        var book = realm.families.book;
        if (book.person(rep).home() == null) buttons.add(command("在此庄落籍", "realm family 落籍 " + rep + " " + id));
        if (id.equals(book.person(rep).home()) && book.person(rep).age(book.season()) >= 18 &&
                s.number("SELECT count(*) FROM family_match WHERE (a=? OR b=?) AND state IN ('议婚','已婚')", rep, rep) == 0) {
            buttons.add(command("在本庄议婚", "realm localmatch " + id));
        }
        String local = s.owner(m.x() >> 4, m.z() >> 4);
        if (local != null) {
            int ctrl = realm.proximity != null ? realm.proximity.chunkControl(local, m.x() >> 4, m.z() >> 4) : 100;
            int rent = realm.territorial != null ? realm.territorial.customaryGroundRentPercent(id) : 0;
            body.add(text("庄址所在领地　" + s.title(local).name() + "（当地控制度 " + ctrl + "%"
                    + (rent > 0 ? " · 招垦地租 " + rent + "%" : "") + "）"));
            return;
        }
        if (m.residents() >= 100) {
            buttons.add(command("草创核心领 (免空等)", "realm territorialize pioneer " + id));
        }
        int pending = s.number("SELECT id FROM claim WHERE manor=? AND state='公示中' ORDER BY id LIMIT 1", id);
        if (pending != 0) { buttons.add(command("公示进度与裁定 #" + pending, "realm hearing " + pending)); return; }
        boolean hall = s.number("SELECT count(*) FROM manor_room WHERE manor=? AND kind='议事厅'", id) > 0;
        body.add(text("大选区建领公议　人口 " + m.residents() + "/200　｜　议事厅" + (hall ? "已登记" : "待登记") + "　｜　供养 " + m.service() + "/1 季（100 人即可先点「草创核心领」）"));
        buttons.add(command(hall ? "查验并申请大选区建领" : "议事厅建设要求", hall ? "realm surveyclaim " + id : "realm manor " + id));
    }

    private static DiplomacyDesk.Field field(String key, String label, String initial) { return new DiplomacyDesk.Field(key, label, initial, 50); }

    void commerce(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        var buttons = new ArrayList<ActionButton>();
        for (String id : realm.diplomacy.column("SELECT id FROM stall WHERE owner=? AND x IS NOT NULL ORDER BY id", actor))
            buttons.add(command(s.value("SELECT name FROM stall WHERE id=?", id), "realm market " + id));
        buttons.add(command("查 23 类实盘浮动行情", "realm prices"));
        buttons.add(command("商会银庄与承兑汇票", "realm economy"));
        buttons.add(command("12类二级制成品图鉴", "realm trade catalog"));
        buttons.add(command("柔性三级专精工坊", "realm workshop"));
        buttons.add(command("跨邦贸易长单与禁运", "realm trade"));
        buttons.add(command("登记眼前商柜", "realm stallform"));
        buttons.add(command("驿道与公共货运", "realm freight"));
        buttons.add(command("经营簿", "realm journal"));
        show(p, "商站、银庄汇票与跨邦贸易", List.of(text("地下原版均质矿脉已在生成阶段洗除并分化为贫瘠至王脉五级，经验修补已封印，任何单一领邦均无法闭门自给。通过实体商柜实盘议价、商会银庄足额承兑汇票及跨邦贸易长单互通有无。")), List.of(), buttons, 2);
    }

    void forms(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        switch (a[0]) {
            case "stallform" -> DiplomacyDesk.form(p, "登记商站", "请瞄准挂有橡木告示牌的空柜。代号以小写英文字母开头。", "realm stall", List.of(field("id", "商站代号", ""), field("name", "商站名称", "")));
            case "millform" -> { require(a.length == 2 && realm.manors.register.manor(a[1]).owner().equals(actor), "请选择本庄"); DiplomacyDesk.form(p, "登记水磨", "在庄内瞄准磨石。东西各设木桶，南侧两格内设水和轮叶，北侧留通道。", "realm watermill " + a[1], List.of(field("id", "水磨代号", ""))); }
            case "localmatch" -> {
                require(a.length == 2, "请选择居住庄");
                int f = realm.families.book.family(actor), rep = realm.families.book.rep(f);
                require(a[1].equals(realm.families.book.person(rep).home()), "请到代表的居住庄议婚");
                show(p, "与本庄居民议婚", List.of(text("使用本庄一个尚未具名的居民名额。子女归父家，本约嫁资和遗属供养均为零。签后可在婚约页选择养育。")), List.of(),
                        List.of(command("同意并签婚", "realm family 议婚 " + rep + " 0 " + a[1] + " 0 0"), command("返回经营簿", "realm journal " + a[1])), 1);
            }
            case "depotform" -> DiplomacyDesk.form(p, "设立本地税仓", "站在自己持印的区块办理。下个税期开始计征，产地须有实粮。", "realm depot", List.of(field("id", "税仓代号", ""), field("name", "税仓名称", "")));
            default -> throw new IllegalArgumentException("未知办事表单");
        }
    }

    void territory(Player p, String[] a) throws SQLException {
        require(a.length >= 2, "请选择头衔");
        var t = s.title(a[1]);
        String actor = p.getUniqueId().toString();
        require(actor.equals(t.seal()), "须由实际持印人办理");
        var buttons = new ArrayList<ActionButton>();
        var body = new ArrayList<DialogBody>();
        String polity = t.parent() == null ? t.id() : (s.politics.nation(t.id()) == null ? "crown" : s.politics.nation(t.id()));
        String ecoName = realm.ecologies != null ? realm.ecologies.ecologyOf(polity).label : "";
        body.add(text(t.name() + "　" + t.rank() + "（" + Charters.heerschildLabel(t.rank()) + "）　｜　" + t.charter()
                + (ecoName.isEmpty() ? "" : "　｜　" + ecoName) + "\n治所区块 " + t.x() + "，" + t.z()));

        buttons.add(command("深度经济与市政基建", "realm economy"));
        buttons.add(command("领政枢密院与国策", "realm govern " + polity));
        buttons.add(command("四层嵌套疆域与地质图", "realm map"));
        buttons.add(command("领土战役与要塞防务", "realm war"));
        buttons.add(command("跨邦贸易长单与禁运", "realm trade " + polity));
        buttons.add(command("宫廷五官与代诉官署", "realm office " + polity));
        buttons.add(command("帝国宪制生态", "realm ecology " + polity));
        buttons.add(command("招垦政策与高权拓边", "realm territorialize"));
        buttons.add(command("三大阶层与王权", "realm diet " + polity));
        buttons.add(command("封建契书与特权", "realm contract" + (t.parent() != null ? " " + t.id() : "")));
        buttons.add(command("守土烽火集结", "realm beacon"));
        buttons.add(command("领地与居民", "realm territory " + t.id()));
        buttons.add(command("领印与请爵", "realm brief " + t.id()));
        buttons.add(command("税仓账册", "realm accounts"));
        buttons.add(command("公共养路簿", "realm works"));

        boolean grantor = actor.equals(t.lawful()) && !t.charter().equals("流官") && !t.charter().equals("收益封契");
        if (grantor) {
            for (String kind : Charters.grantableRanksFor(t)) {
                buttons.add(command("军盾分封 · 拟授" + kind, "realm grantform " + t.id() + " " + kind));
            }
        }
        if (grantor && Charters.heerschild(t.rank()) <= 5) {
            buttons.add(command("登记眼前收费亭", "realm bridgeform"));
            buttons.add(command("登记脚下区块税仓", "realm depotform"));
            buttons.add(command("登记城防绞盘铁门", "realm siege gate"));
            for (var d : s.depots()) if (t.id().equals(s.owner(d.x(), d.z())) && s.value("SELECT title FROM tax_right WHERE depot=?", d.id()) == null)
                buttons.add(command("拟授收益 · " + d.name(), "realm incomeform " + t.id() + " " + d.id()));
        }
        for (var child : s.titles()) if (t.id().equals(child.parent()))
            body.add(text("下属封邑 · " + child.name() + "（" + child.rank() + " · " + child.charter() + "）　持印 " + realm.display(child.seal())));
        buttons.add(command("帝国议会与外交院", "realm diplomacy"));
        buttons.add(command("经营簿", "realm journal"));
        show(p, "领地政务 · " + t.name(), body, List.of(), buttons, 2);
    }

    void charterForm(Player p, String[] a) throws SQLException {
        require(a.length == 3, "请选择授予对象或税仓");
        realm.charters.law.acts(a[1], p.getUniqueId().toString());
        if (a[0].equals("grantform")) {
            DiplomacyDesk.form(p, "拟定【" + a[2] + "】军盾封契",
                    "遵循《萨克森明镜》七级军盾序列（" + Charters.heerschildLabel(a[2]) + "）。先查验地界并预览，保留授予人治所区块。",
                    "realm preview " + a[1] + " " + a[2],
                    List.of(field("id", "新领代号", ""), field("name", "领名", ""), field("holder", "受领者：玩家名或族人号（如族人3）", ""), field("area", "西 北 东 南（区块坐标）", "")));
        } else {
            DiplomacyDesk.form(p, "拟授税仓收益", "受益人取得这座税仓的收入，地界和居民仍属原领。", "realm incomepreview " + a[1] + " " + a[2],
                    List.of(field("kind", "庄园、修院、磨坊或地租", "地租"), field("id", "封契代号", ""), field("name", "封契名称", ""), field("holder", "受益者：玩家名或族人号", "")));
        }
    }
}
