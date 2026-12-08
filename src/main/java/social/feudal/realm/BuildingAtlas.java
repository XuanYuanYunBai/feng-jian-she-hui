package social.feudal.realm;

import java.sql.SQLException;
import java.util.*;
import org.bukkit.entity.Player;
import io.papermc.paper.registry.data.dialog.ActionButton;
import static social.feudal.ui.Menus.*;
import static social.feudal.realm.RealmStore.require;

final class BuildingAtlas {
    record Card(String name, String right, String description, String action, String cmd) {}
    record Branch(String name, List<Card> cards) {}

    private static final List<Branch> TREE = List.of(
        new Branch("柔性多方块工坊与 12 类制成品", List.of(
            new Card("六大柔性特征识别专精工坊", "7×7×5 自由空间营造", "告别死板朝向与固定偏移！以原料木桶为中心，在 7×7×5 空间任意方位布置功能设施即可核验登记：【战马马厩】、【精炼钢坊】、【织造染坊】、【车作攻城场】、【修院药庐】与【灰浆石作窑】。潜行空手右键料桶即批量投产，精炼钢坊铁砧更可半耗铁修缮器物替代经验修补。", "柔性多方块工坊营造", "workshop"),
            new Card("12 类双用途差异化二级制成品", "内政升级 × 军工维持", "每件制成品均跨产区取材并兼具双重刚需：精锻钢锭（重型铁铧犁深耕+25%地力 / 重步工兵维持与抢修城门）、精纺呢绒（议事厅锦帷+12市民满意度 / 士卒絮甲护盾与车营大帐）、披甲鞍辔（快马驿运 / 跨产区维持重骑）、铁箍辎重车架（抢修断路 / 装甲战地车营）、修院草药膏（庄园防疫增丁 / 战地急救+22HP）等。", "12类制成品图鉴", "trade catalog"),
            new Card("纯玩家实盘浮动市场与禁运", "零系统商店防崩坏", "全服无任何系统商店！开服无玩家皇帝且某货尚无商站挂牌时仅列临时摄政参考价；一旦有玩家商柜挂牌即转为实盘浮动，且首任玩家登基为帝后临时参考价从数据库永久删除！支持 23 类物资跨邦长单与商业禁运。", "查 23 类实盘浮动行情", "prices"))),
        new Branch("地域兵种维持、要塞ZOC与百人会战", List.of(
            new Card("地域产物决定差异化军事力量", "有马方有骑 · 有钢方有重步", "【重装骑枪骑士】唯旱塬/河谷产马区可自然维持，山地林区海泽须建成【战马马厩】并储备/进口干草与披甲鞍辔方可成军（失养骑兵战力 -40%）；【国土佣仆/攻城工兵】仰赖山地精钢或【精炼钢坊】；【绞盘重弩手】仰赖河谷亚麻或【织造染坊】；【长矛方阵】获林区栋梁硬木加成。", "连队军团与兵种维持", "retinue"),
            new Card("边堡要塞控制区 (ZOC) 与粮道", "平时建设直通战时防务", "铁栅门(+35)、海贝灰浆石墙(+36)、密封粮窖耐围(+45)、兵营管署(+25)与军道(+10)汇总为城防分，满 40 分即激活 3×3【要塞控制区 ZOC】防敌绕后偷家。远征军须建存粮【战地车营 Wagenburg】或连铺装军道，断粮孤军战力 -35% 且无法夺地。", "领土战役与要塞防务", "war"),
            new Card("20 TPS 百人空间哈希军阵", "四卒连队与庄园民兵动员", "采用 4×4 空间哈希网格与零 SQL 内存军阵支撑 150–400+ 实体同屏会战。支持一键整编带旗手的四卒【连队 Fähnlein】，吹号切换横阵枪墙/楔形冲锋/散兵齐射/集火攻门，战时按人口、兵营与粮窖敲钟总动员【庄园民兵 Landsturm】。", "连队军团与民兵动员", "retinue"))),
        new Branch("三层嵌套地图与非琐碎领政枢密院", List.of(
            new Card("三层嵌套式封建疆域舆图", "国界▸封邑虚线▸私庄▸ZOC", "手持【帝国疆域图】左键空气一键切换三大图层：1. 封建嵌套层（2px 宗主实线国界 + 1px 次级封邑虚线内界 + 绿色私庄院框 + 分级治所徽记）；2. 军略要塞层（3×3 要塞ZOC光环 + 占领区斜纹 + 战地车营准星 + 铺装军道）；3. 帝国成员商路层。潜行右键空气可作四级缩放并实时播报脚下完整封建嵌套链！", "展开三层嵌套疆域图", "map"),
            new Card("领政枢密院：深邃而不琐碎", "宏观国策 + 总管自动综理", "在 `/realm govern` 颁定季度国策（垦殖兴农/武备整军/通商惠工/巡法肃贪），开启【枢密总管自动综理】由宫相与大法官按季自动抚平边疆轻微贪腐与战后焦土，君主只需专注每季一宗源自领地实况的【阶层陈情与宪制裁断】。", "领政枢密院", "govern"),
            new Card("木棍踏勘、敞田村与渐进拓边", "友好立庄与双层法权", "潜行持木棍/木锹点两角免坐标立桩；支持四角界碑敞田村（Hufendorf）或随坡地起伏围院，支持诸侯领开放招垦安家、100 人免空等草创核心领与高等司法罗兰柱有机拓边。", "踏勘与渐进领地化", "territorialize"))),
        new Branch("七级军盾、宫廷代诉官与帝国生态", List.of(
            new Card("萨克森明镜七级军盾分封", "帝国采邑法 (Heerschild)", "第一盾皇帝/国王 -> 第二盾主教亲王（金权杖授职） -> 第三盾公爵/边侯/方伯（受满4季强制再分封 Leihezwang 约束） -> 第四盾伯爵 -> 第五盾男爵 -> 第六盾采邑骑士 -> 第七盾自由市与公社。支持再分封（Afterlehen）与家族联手受封（Gesamthand）。", "查阅封建契书", "contract"),
            new Card("宫廷五官与地方代诉官巡幸", "家人官僚与巡幸 (Königsumritt)", "委任宫相、元帅、尚书、司库、大法官；远疆设代诉官署投射 82% 次级控制度。君主或大法官须定期亲临潜行执剑/权杖轻叩讲台举行【巡幸驻跸礼】，否则代诉官将贪腐坐大乃至世袭采邑化！", "宫廷五官与代诉官署", "office"),
            new Card("五大宪制生态与现场实体礼仪", "多元帝国等级 (Reichsstände)", "涵盖世俗边侯领、帝国自由市、教会修院领、帝国自由骑士团与林区自由农公社五大生态，配选帝侯《选举敕约》、《帝国禁令》及免面板现场屈膝奉手受封、掷铁护手合法撤誓、营火碰杯欢宴礼仪。", "帝国宪制生态", "ecology")))
    );

    static void open(RealmService realm, Player p, String[] a) throws SQLException {
        RealmService.usage(a.length <= 3, "buildings [分支] [建筑]");
        var body = new ArrayList<io.papermc.paper.registry.data.dialog.body.DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        String title = "建筑与制度图谱";
        if (a.length == 1) {
            body.add(text("涵盖 6 大柔性多方块工坊与 12 类双用途二级制成品、纯玩家实盘浮动市场、地域差异化兵种维持、三层嵌套封建舆图、领政枢密院及百人空间哈希会战体系。"));
            for (int i = 0; i < TREE.size(); i++) buttons.add(command(TREE.get(i).name(), "realm buildings " + (i + 1)));
            buttons.add(command("返回经营簿", "realm journal"));
        } else {
            int index = Integer.parseInt(a[1]) - 1;
            require(index >= 0 && index < TREE.size(), "未知图谱分支");
            var branch = TREE.get(index);
            title = branch.name();
            if (a.length == 2) {
                for (int i = 0; i < branch.cards.size(); i++) {
                    var c = branch.cards.get(i);
                    buttons.add(command(c.name(), "realm buildings " + a[1] + " " + (i + 1)));
                }
            } else {
                int i = Integer.parseInt(a[2]) - 1;
                require(i >= 0 && i < branch.cards.size(), "未知图谱条目");
                var c = branch.cards.get(i);
                title = c.name();
                body.add(text(branch.name() + "　›　" + c.name()));
                body.add(text("制度权属　" + c.right()));
                body.add(text(c.description()));
                if (!c.cmd().isEmpty()) buttons.add(command(c.action(), "realm " + c.cmd()));
                if (c.cmd().equals("estates")) {
                    var owned = realm.solePersonalManor(p);
                    if (owned != null) buttons.add(command("打开我的庄档", "realm manor " + owned));
                }
                buttons.add(command("返回" + branch.name(), "realm buildings " + a[1]));
            }
            buttons.add(command("图谱总览", "realm buildings"));
        }
        show(p, title, body, List.of(), buttons, 2);
    }
}
