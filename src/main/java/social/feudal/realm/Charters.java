package social.feudal.realm;

import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import static social.feudal.realm.RealmStore.require;

/**
 * HRE Lehnrecht & Sachsenspiegel Seven-Tier Heerschildordnung (七级军盾与再分封法):
 * 1. Heerschild: 皇帝 / 国王 (König / Kaiser)
 * 2. Heerschild: 主教亲王 / 修院亲王 / 修院 (Geistliche Reichsfürsten — Zepterlehen)
 * 3. Heerschild: 公爵 / 边侯 / 方伯 / 行宫伯爵 (Weltliche Reichsfürsten — Fahnenlehen)
 * 4. Heerschild: 伯爵 / 城伯 (Grafen / Burggrafen)
 * 5. Heerschild: 男爵 / 地主 (Freiherren / Edelfreie)
 * 6. Heerschild: 采邑骑士 (Vasallenritter / Dienstmannen)
 * 7. Heerschild: 自由市 / 城市 / 自由公社 (Reichsstädte & Freie Bauerngemeinden — 团体法人，不向下分封骑士)
 */
final class Charters {
    static final int GOVERNOR_LIMIT = 256;
    private static final Set<String> ESTATES = Set.of("庄园", "修院", "磨坊", "地租");
    private static final Set<String> PATENT_RANKS = Set.of(
            "主教亲王", "修院亲王", "修院", "伯爵", "城伯", "男爵", "采邑骑士", "自由市", "城市", "自由公社");

    record Bounds(int west, int north, int east, int south) {
        int area() {
            long w = 1L + east - west, h = 1L + south - north;
            require(w > 0 && h > 0 && w <= Integer.MAX_VALUE && h <= Integer.MAX_VALUE && w * h <= Integer.MAX_VALUE,
                    "请按西北至东南输入有效区块坐标");
            return (int) (w * h);
        }
        boolean contains(int x, int z) { return west <= x && x <= east && north <= z && z <= south; }
    }

    static int heerschild(String rank) {
        if (rank == null) return 8;
        return switch (rank) {
            case "皇帝", "国王" -> 1;
            case "主教亲王", "修院亲王", "修院" -> 2;
            case "公爵", "边侯", "方伯", "行宫伯爵" -> 3;
            case "伯爵", "城伯" -> 4;
            case "男爵", "地主" -> 5;
            case "采邑骑士" -> 6;
            case "自由市", "城市", "自由公社" -> 7;
            default -> 8;
        };
    }

    static String heerschildLabel(String rank) {
        return switch (heerschild(rank)) {
            case 1 -> "第一军盾（至尊王权）";
            case 2 -> "第二军盾（教会诸侯 · 权杖封邑）";
            case 3 -> "第三军盾（世俗诸侯 · 旗章封邑）";
            case 4 -> "第四军盾（自由伯爵）";
            case 5 -> "第五军盾（自由男爵）";
            case 6 -> "第六军盾（陪臣采邑骑士）";
            case 7 -> "第七军盾（自治自由市与自由公社）";
            default -> "管署与收益特许";
        };
    }

    static boolean isEcclesiasticalRank(String rank) {
        return Set.of("主教亲王", "修院亲王", "修院").contains(rank);
    }

    static boolean isBannerFiefRank(String rank) {
        return Set.of("公爵", "边侯", "方伯", "行宫伯爵").contains(rank);
    }

    static List<String> grantableRanksFor(RealmStore.Title grantor) {
        if ("流官".equals(grantor.charter()) || "收益封契".equals(grantor.charter())) return List.of();
        return switch (heerschild(grantor.rank())) {
            case 1 -> List.of("公爵", "边侯", "方伯", "行宫伯爵", "主教亲王", "修院亲王", "流官");
            case 2 -> List.of("伯爵", "城伯", "男爵", "采邑骑士");
            case 3 -> List.of("伯爵", "城伯", "男爵", "采邑骑士");
            case 4 -> List.of("男爵", "采邑骑士");
            case 5 -> List.of("采邑骑士");
            default -> List.of();
        };
    }

    private final RealmStore s;

    Charters(RealmStore s) { this.s = s; }

    RealmStore.Title acts(String id, String actor) throws SQLException {
        var t = s.title(id);
        String state = s.value("SELECT state FROM fief_term WHERE title=?", id);
        require(state == null || state.equals("在封") || state.equals("独立解约"), "该采邑已届期或归档，不能再处分");
        require(t.seal().equals(actor), "须由该领实际持印人决定");
        require(t.lawful().equals(actor), "任命与官印有争议，暂不能行使授地权");
        return t;
    }

    static boolean sovereign(RealmStore.Title t) { return Set.of("皇帝", "国王").contains(t.rank()); }

    int areaHeld(String actor) throws SQLException {
        return s.number("""
            SELECT count(*) FROM land JOIN title ON land.title=title.id
            WHERE charter='流官' AND (seal=? OR lawful=?)""", actor, actor);
    }

    void capacity(String actor, int extra) throws SQLException {
        require((long) areaHeld(actor) + extra <= GOVERNOR_LIMIT, "超出流官合计 256 区块上限");
    }

    private void available(RealmStore.Title from, Bounds b) throws SQLException {
        int area = b.area();
        require(!b.contains(from.x(), from.z()), "须保留授予者驻地区块");
        require(s.number("SELECT count(*) FROM land WHERE title=? AND x BETWEEN ? AND ? AND z BETWEEN ? AND ?",
                from.id(), b.west(), b.east(), b.north(), b.south()) == area, "所选区块包含未登记地或他领土地");
        require(s.number("""
            SELECT count(*) FROM tax_right JOIN depot ON depot.id=tax_right.depot
            WHERE x BETWEEN ? AND ? AND z BETWEEN ? AND ?""", b.west(), b.east(), b.north(), b.south()) == 0, "选区已有独立收益封契");
    }

    private void transfer(String title, Bounds b) throws SQLException {
        s.update("UPDATE land SET title=? WHERE x BETWEEN ? AND ? AND z BETWEEN ? AND ?", title, b.west(), b.east(), b.north(), b.south());
    }

    private void newId(String id) throws SQLException {
        require(id.matches("[a-z][a-z0-9_-]{0,23}"), "代号须使用 1–24 位小写字母、数字、下划线或短横线");
        require(s.value("SELECT id FROM title WHERE id=?", id) == null, "头衔代号已存在");
    }

    String grant(String actor, String parent, String kind, String id, String name, String grantee, Bounds b, boolean preview) throws SQLException {
        return s.atomic(() -> {
            var from = acts(parent, actor);
            newId(id);
            require(!from.charter().equals("流官"), "流官不得扩地或转封");
            List<String> allowedRanks = grantableRanksFor(from);
            require(allowedRanks.contains(kind),
                    "依《萨克森明镜》七级军盾序列，" + from.rank() + "（" + heerschildLabel(from.rank())
                            + "）不可直接按普通封契授予【" + kind + "】（皇帝越级设直辖伯领/自由市请用帝国直属特许 patent）");
            if (!kind.equals("流官")) {
                require(heerschild(from.rank()) < heerschild(kind), "违反军盾铁律：上级军盾必须高于受封军盾");
            }
            available(from, b);
            int area = b.area();
            String result = name + " · " + kind + "（" + heerschildLabel(kind) + "） · 授予 " + area + " 区块";
            if (kind.equals("流官")) {
                capacity(grantee, area);
                result += " · 此人合计 " + (areaHeld(grantee) + area) + "/" + GOVERNOR_LIMIT;
            }
            if (!preview) {
                String charterKind = kind.equals("流官") ? "流官" : "封契";
                s.titleRow(id, name, kind.equals("流官") ? "辖区" : kind, parent, charterKind, grantee, b.west(), b.north());
                s.politics.attach(s.title(id));
                transfer(id, b);
                if ("crown".equals(parent) && isBannerFiefRank(kind)
                        && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='withheld_banner_fief'") != null) {
                    s.update("""
                        UPDATE withheld_banner_fief SET regranted=1
                        WHERE id=(SELECT id FROM withheld_banner_fief WHERE regranted=0 ORDER BY reverted_season LIMIT 1)""");
                }
            }
            return result;
        });
    }

    void patent(String actor, String empire, String rank, String id, String name, String grantee, Bounds b, String terms) throws SQLException {
        s.atomic(() -> {
            var ruler = acts(empire, actor);
            require(ruler.rank().equals("皇帝"), "帝国直属特许（Reichsunmittelbarkeit）须由皇帝签发");
            require(PATENT_RANKS.contains(rank), "直属特许可授主教亲王、修院、伯爵、城伯、男爵、采邑骑士、自由市、城市或自由公社");
            require(!terms.isBlank() && terms.length() <= 120, "请写明特许缘由与条件（1–120字）");
            newId(id);
            available(ruler, b);
            s.titleRow(id, name, rank, empire, "直属特许", grantee, b.west(), b.north());
            s.politics.attach(s.title(id));
            transfer(id, b);
            s.update("INSERT INTO instrument(title,period,event) VALUES(?,COALESCE((SELECT v FROM setting WHERE k='period'),1),?)",
                    id, "帝国直属特许 · " + terms);
            return null;
        });
    }

    String add(String actor, String id, Bounds b, boolean preview) throws SQLException {
        return s.atomic(() -> {
            var governor = s.title(id);
            require(governor.charter().equals("流官"), "仅可追加流官辖地");
            var from = acts(governor.parent(), actor);
            require(sovereign(from), "限任命该官的君主追加");
            available(from, b);
            capacity(governor.seal(), b.area());
            if (!governor.seal().equals(governor.lawful())) capacity(governor.lawful(), b.area());
            int total = areaHeld(governor.seal()) + b.area();
            if (!preview) transfer(id, b);
            return governor.name() + " · 追加后此人合计 " + total + "/" + GOVERNOR_LIMIT + " 区块";
        });
    }

    void checkEstate(String actor, String parent, String kind, String id, RealmStore.Depot d) throws SQLException {
        var from = acts(parent, actor);
        newId(id);
        int shield = heerschild(from.rank());
        require(!from.charter().equals("流官") && shield >= 1 && shield <= 5, "仅第一至第五军盾领主享有收益转授权");
        require(ESTATES.contains(kind), "可授庄园、修院、磨坊或地租");
        require(parent.equals(s.owner(d.x(), d.z())) && s.value("SELECT title FROM tax_right WHERE depot=?", d.id()) == null,
                "该税源不在可处分的直辖收入中");
    }

    void estate(String actor, String parent, String kind, String id, String name, String grantee, RealmStore.Depot d) throws SQLException {
        s.atomic(() -> {
            checkEstate(actor, parent, kind, id, d);
            s.titleRow(id, name, kind, parent, "收益封契", grantee, d.x(), d.z());
            s.politics.attach(s.title(id));
            s.update("INSERT INTO tax_right VALUES(?,?)", d.id(), id);
            return null;
        });
    }
}
