package social.feudal.realm;

import com.flowpowered.math.vector.Vector3d;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.markers.*;
import de.bluecolored.bluemap.api.math.*;
import java.sql.SQLException;
import java.util.*;
import java.util.logging.Level;

/**
 * Publishes nested feudal sub-fiefs (Afterlehen), private manors (Grundherrschaft),
 * 3x3 fortification ZOCs, wartime occupations, siege camps, Tier I-III flexible workshops,
 * 5-tier prospected geology, connected stone aqueduct pipelines, and floating-price player stalls
 * to BlueMap (and provides WebMapSnapshot for Dynmap & Squaremap via WebMapAdapters).
 */
public final class BlueAtlas implements Runnable {

    public record RectShape(String id, String label, String detailHtml,
                            int west, int north, int east, int south,
                            int fillRgb, float fillAlpha, int lineRgb, int lineWidth, double y) {}

    public record PolyLine(String id, String label, List<double[]> points, int lineRgb, int lineWidth) {}

    public record PoiPin(String id, String label, String detailHtml, double x, double y, double z, int accentRgb) {}

    public record LayerData(String key, String title, boolean toggleable, boolean defaultHidden,
                            List<RectShape> rects, List<PolyLine> lines, List<PoiPin> pois) {
        public int totalMarkers() { return rects.size() + lines.size() + pois.size(); }
    }

    public record WebMapSnapshot(int revision, Map<String, LayerData> layers) {
        public int totalMarkers() {
            return layers.values().stream().mapToInt(LayerData::totalMarkers).sum();
        }
    }

    private final RealmService realm;
    private int published = -1;
    private BlueMapAPI previous;

    BlueAtlas(RealmService realm) { this.realm = realm; }

    @Override
    public void run() {
        var api = BlueMapAPI.getInstance().orElse(null);
        if (api == null || (previous == api && published == realm.mapRevision)) return;
        var world = api.getWorld(realm.world).orElse(null);
        if (world == null || world.getMaps().isEmpty()) return;
        try {
            WebMapSnapshot snap = buildSnapshot(
                    realm.store, realm.proximity, realm.campaigns, realm.economy,
                    realm.ecologies, realm.logistics, realm.publicRoutes, realm.mapRevision);
            publishToBlueMap(snap, world.getMaps());
            previous = api;
            published = realm.mapRevision;
        } catch (SQLException e) {
            realm.plugin.getLogger().log(Level.WARNING, "重建 BlueMap 公共疆域图层失败", e);
        }
    }

    static WebMapSnapshot buildSnapshot(
            RealmStore s,
            ProximityControl proximity,
            CampaignWarfare campaigns,
            EconomicInfrastructure economy,
            ImperialEcologies ecologies,
            BulkLogistics logistics,
            Map<String, RealmService.PublicRoute> publicRoutes,
            int revision) throws SQLException {

        var layers = new LinkedHashMap<String, LayerData>();
        java.util.function.Function<LayerData, LayerData> reg = l -> { layers.put(l.key(), l); return l; };

        var countries = reg.apply(new LayerData("feudal-countries", "1. 宗主领邦外疆", true, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var subFiefs = reg.apply(new LayerData("feudal-subfiefs", "2. 次级封邑嵌套界 (Afterlehen)", true, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var estates = reg.apply(new LayerData("feudal-estates", "3. 私人庄园 (Grundherrschaft)", true, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var zocOverlay = reg.apply(new LayerData("feudal-zoc", "4. 要塞控制区 (ZOC)、前线占领与车营", true, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var workshops = reg.apply(new LayerData("feudal-workshops", "5. 柔性三级工坊与市政工程", true, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var geologySet = reg.apply(new LayerData("feudal-geology", "6. 已探明王脉富矿与石砌渡槽", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var markets = reg.apply(new LayerData("feudal-markets", "7. 玩家商站（纯实盘浮动价）", true, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var offices = reg.apply(new LayerData("feudal-offices", "8. 诸侯治所、宪制生态与代诉官署", true, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var empire = reg.apply(new LayerData("feudal-empire", "9. 神圣帝国成员及帝位领产", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var controlOverlay = reg.apply(new LayerData("feudal-control-eu5", "10. 控制度与开发度 (EU5 1-30级)", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var network = reg.apply(new LayerData("feudal-network", "11. 帝国石铺官道、驿道与海运航线", true, false, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var tolls = reg.apply(new LayerData("feudal-crossings", "12. 桥亭关卡与通行特许", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var hearings = reg.apply(new LayerData("feudal-hearings", "13. 边疆拓垦公示", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var transfers = reg.apply(new LayerData("feudal-control", "14. 整领实控交接", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var deeds = reg.apply(new LayerData("feudal-deeds", "15. 待签割地条约文书", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var ferries = reg.apply(new LayerData("feudal-ferries", "16. 公共航线深水泊位", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var repairs = reg.apply(new LayerData("feudal-roadworks", "17. 待办道路养护工单", true, true, new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));

        var names = new HashMap<String, String>();
        var ranks = new HashMap<String, String>();
        var parents = new HashMap<String, String>();
        var inside = new HashMap<String, Boolean>();
        for (var t : s.titles()) {
            names.put(t.id(), t.name());
            ranks.put(t.id(), t.rank());
            parents.put(t.id(), t.parent());
            inside.put(t.id(), s.politics.imperial(t.id()));
        }

        // Merge horizontal contiguous spans for BOTH Sovereign Realms AND Nested Sub-Fiefs!
        try (var q = s.sql("""
                SELECT l.x,l.z,coalesce(a.nation,'crown'),l.title FROM land l JOIN affiliation a ON a.title=l.title
                ORDER BY l.z,l.x"""); var r = q.executeQuery()) {
            String sovId = null;
            int sovWest = 0, sovEast = 0, sovZ = 0;

            String subId = null, subRoot = null;
            int subWest = 0, subEast = 0, subZ = 0;

            while (r.next()) {
                int x = r.getInt(1), row = r.getInt(2);
                String nextSov = r.getString(3), localTitle = r.getString(4);
                boolean isSub = !localTitle.equals(nextSov) && parents.get(localTitle) != null;

                if (subId != null && (!isSub || x != subEast + 1 || row != subZ || !localTitle.equals(subId))) {
                    emitSubFiefSpan(subFiefs, subId, subRoot, names, ranks, subWest, subEast, subZ);
                    subId = null;
                }
                if (isSub) {
                    if (subId == null) { subId = localTitle; subRoot = nextSov; subWest = x; subZ = row; }
                    subEast = x;
                }

                if (campaigns != null) {
                    var def = campaigns.evaluateSectorDefense(x, row);
                    if (def.projectsZoc()) {
                        String lbl = names.getOrDefault(localTitle, localTitle) + " · 3×3 要塞控制区 (城防 " + def.totalScore() + ")";
                        zocOverlay.rects().add(new RectShape("zoc_" + x + "_" + row, lbl,
                                "<strong>" + escape(lbl) + "</strong><br>敌军未拔除此要塞前，禁止跨越周围 3×3 区块占领腹地",
                                (x - 1) * 16, (row - 1) * 16, (x + 2) * 16, (row + 2) * 16,
                                0xb82c24, 0.28f, 0xffd700, 2, 66.0));
                    }
                }
                if (proximity != null) {
                    int ctrl = proximity.chunkControl(localTitle, x, row);
                    int dev = economy != null ? economy.effectiveDevelopmentAt(x, row) : 1;
                    int rgb = ctrl >= 75 ? 0x2e8b57 : ctrl >= 45 ? 0xd4a017 : 0xb23a2c;
                    String lbl = names.getOrDefault(localTitle, localTitle) + " · 控制度 " + ctrl + "% · 开发度 " + dev + "/30";
                    controlOverlay.rects().add(new RectShape("ctrl_" + x + "_" + row, lbl, escape(lbl),
                            x * 16, row * 16, (x + 1) * 16, (row + 1) * 16, rgb, 0.38f, rgb, 0, 64.2));
                }

                if (sovId != null && (x != sovEast + 1 || row != sovZ || !nextSov.equals(sovId))) {
                    emitSovereignSpan(countries, empire, sovId, names.get(sovId), Boolean.TRUE.equals(inside.get(sovId)), sovWest, sovEast, sovZ);
                    sovId = null;
                }
                if (sovId == null) { sovId = nextSov; sovWest = x; sovZ = row; }
                sovEast = x;
            }
            if (subId != null) emitSubFiefSpan(subFiefs, subId, subRoot, names, ranks, subWest, subEast, subZ);
            if (sovId != null) emitSovereignSpan(countries, empire, sovId, names.get(sovId), Boolean.TRUE.equals(inside.get(sovId)), sovWest, sovEast, sovZ);
        }

        // Sub-fief capitals POI pins showing full feudal lineage
        for (var t : s.titles()) {
            if (t.parent() != null && !t.parent().equals("crown")) {
                String root = s.politics.nation(t.id());
                String chain = "帝位 ▸ " + names.getOrDefault(root, "直属") + " ▸ " + t.name() + "（" + t.rank() + "）";
                subFiefs.pois().add(new PoiPin("subcap_" + t.id(), t.name() + " (" + t.rank() + ")",
                        "<strong>" + escape(t.name()) + "</strong><br>封建层级链：" + escape(chain)
                                + "<br>军盾序列：" + escape(Charters.heerschildLabel(t.rank())),
                        t.x() * 16.0 + 8.0, 68.0, t.z() * 16.0 + 8.0, 0xa2362c));
            }
        }

        // Wartime frontline chunk occupations + Wagenburg siege camps
        if (hasTable(s, "campaign_occupation")) {
            try (var q = s.sql("SELECT war_id,cx,cz,occupier_polity FROM campaign_occupation"); var r = q.executeQuery()) {
                while (r.next()) {
                    int warId = r.getInt(1), cx = r.getInt(2), cz = r.getInt(3);
                    String occ = names.getOrDefault(r.getString(4), r.getString(4));
                    String lbl = "战时前线占领区 · 占领军：" + occ + " (战役 #" + warId + ")";
                    zocOverlay.rects().add(new RectShape("occ_" + warId + "_" + cx + "_" + cz, lbl, escape(lbl),
                            cx * 16, cz * 16, (cx + 1) * 16, (cz + 1) * 16,
                            0xd9482b, 0.42f, 0x1a1a1a, 2, 66.5));
                }
            }
        }
        if (hasTable(s, "campaign_camp")) {
            try (var q = s.sql("SELECT id,polity,x,y,z,ration_points FROM campaign_camp WHERE intact=1"); var r = q.executeQuery()) {
                while (r.next()) {
                    String pol = names.getOrDefault(r.getString(2), r.getString(2));
                    zocOverlay.pois().add(new PoiPin("camp_" + r.getInt(1), "战地车营 · " + pol,
                            "<strong>战地车营 (Wagenburg) · " + escape(pol) + "</strong><br>前线军粮补给值：" + r.getInt(6) + " 点",
                            r.getInt(3) + .5, r.getInt(4) + 1.5, r.getInt(5) + .5, 0xe88a25));
                }
            }
        }

        // Prospected 5-tier Geology + Connected Stone Irrigation Aqueduct Lines & POIs
        if (hasTable(s, "chunk_geology")) {
            try (var q = s.sql("SELECT cx,cz,zone,mineral_tier,soil_tier FROM chunk_geology WHERE prospected=1");
                 var r = q.executeQuery()) {
                while (r.next()) {
                    int cx = r.getInt(1), cz = r.getInt(2);
                    var mt = GeologicalWorldGen.RichnessTier.valueOf(r.getString(4));
                    var st = GeologicalWorldGen.RichnessTier.valueOf(r.getString(5));
                    int best = Math.max(mt.ordinal(), st.ordinal());
                    int rgb = best >= 4 ? 0xe0ac26 : (best == 3 ? 0x429a58 : (best == 0 ? 0x777066 : 0xbcae86));
                    String lbl = "矿脉：" + mt.label + " ｜ 水土：" + st.label;
                    geologySet.rects().add(new RectShape("geo_" + cx + "_" + cz, lbl, escape(lbl),
                            cx * 16, cz * 16, (cx + 1) * 16, (cz + 1) * 16, rgb, 0.38f, rgb, 1, 64.3));
                }
            }
        }
        if (hasTable(s, "chunk_aqueduct")) {
            var aqCoords = new LinkedHashMap<String, double[]>();
            try (var q = s.sql("SELECT cx,cz,x,y,z FROM chunk_aqueduct ORDER BY cz,cx"); var r = q.executeQuery()) {
                while (r.next()) {
                    int cx = r.getInt(1), cz = r.getInt(2);
                    double px = r.getInt(3) + .5, py = r.getInt(4) + 1.2, pz = r.getInt(5) + .5;
                    aqCoords.put(cx + "," + cz, new double[]{px, py, pz, cx, cz});
                    geologySet.pois().add(new PoiPin("aq_" + cx + "_" + cz, "石砌引水渠渡槽",
                            "<strong>石砌引水渠 / 高架渡槽</strong><br>跨区块引流绿洲水源，本区及 3×3 邻接区块土壤肥力上限 +15%（最高可达 145%）",
                            px, py, pz, 0x30acd6));
                }
            }
            int seg = 1;
            for (var e : aqCoords.values()) {
                int cx = (int) e[3], cz = (int) e[4];
                for (int[] dir : new int[][]{{1, 0}, {0, 1}}) {
                    double[] nb = aqCoords.get((cx + dir[0]) + "," + (cz + dir[1]));
                    if (nb != null) {
                        geologySet.lines().add(new PolyLine("aqline_" + (seg++), "石砌引水渡槽干线",
                                List.of(new double[]{e[0], e[1], e[2]}, new double[]{nb[0], nb[1], nb[2]}), 0x30acd6, 4));
                    }
                }
            }
        }

        // Flexible Tier I-III Workshops & Civic Public Works
        if (hasTable(s, "flexible_structure")) {
            try (var q = s.sql("SELECT id,kind,x,y,z,tier FROM flexible_structure"); var r = q.executeQuery()) {
                while (r.next()) {
                    var k = FlexibleStructures.StructureKind.parse(r.getString(2));
                    var tier = FlexibleStructures.WorkshopTier.ofLevel(Math.max(1, r.getInt(6)));
                    workshops.pois().add(new PoiPin("ws_" + r.getInt(1), tier.label + " · " + k.label,
                            "<strong>" + escape(tier.label + " · " + k.label) + "</strong>"
                                    + "<br>专精制成品：" + escape(k.product.label) + "<br>" + escape(k.functionSummary),
                            r.getInt(3) + .5, r.getInt(4) + 1.5, r.getInt(5) + .5, 0xd49b38));
                }
            }
        }
        if (hasTable(s, "civic_work")) {
            try (var q = s.sql("SELECT id,kind,x,y,z FROM civic_work"); var r = q.executeQuery()) {
                while (r.next()) {
                    var ck = EconomicInfrastructure.CivicWorkKind.parse(r.getString(2));
                    workshops.pois().add(new PoiPin("civic_" + r.getInt(1), ck.label,
                            "<strong>" + escape(ck.label) + "</strong><br>" + escape(ck.effectSummary),
                            r.getInt(3) + .5, r.getInt(4) + 1.5, r.getInt(5) + .5, 0x42b883));
                }
            }
        }

        // Minting Houses (Münzstätte) & Castle Dungeons
        if (hasTable(s, "mint_house")) {
            try (var q = s.sql("SELECT id,polity,x,y,z FROM mint_house"); var r = q.executeQuery()) {
                while (r.next()) {
                    String pol = names.getOrDefault(r.getString(2), r.getString(2));
                    int inf = hasTable(s, "polity_monetary") ? s.number("SELECT inflation_pct FROM polity_monetary WHERE polity=?", r.getString(2)) : 0;
                    workshops.pois().add(new PoiPin("mint_" + r.getInt(1), "诸侯铸币局 · " + pol,
                            "<strong>诸侯铸币局 (Münzstätte) · " + escape(pol) + "</strong><br>当前成色通胀率：" + inf + "%",
                            r.getInt(3) + .5, r.getInt(4) + 1.5, r.getInt(5) + .5, 0xffd700));
                }
            }
        }
        if (hasTable(s, "castle_dungeon")) {
            try (var q = s.sql("SELECT polity,x,y,z FROM castle_dungeon"); var r = q.executeQuery()) {
                while (r.next()) {
                    String pol = names.getOrDefault(r.getString(1), r.getString(1));
                    int pris = hasTable(s, "noble_captive") ? s.number("SELECT count(*) FROM noble_captive WHERE captor_polity=? AND state='在押'", r.getString(1)) : 0;
                    zocOverlay.pois().add(new PoiPin("dungeon_" + r.getString(1), "铁栅地牢 · " + pol,
                            "<strong>城堡铁栅地牢 · " + escape(pol) + "</strong><br>当前在押贵族战俘：" + pris + " 人",
                            r.getInt(2) + .5, r.getInt(3) + 1.5, r.getInt(4) + .5, 0xc0392b));
                }
            }
        }

        // Private Manors (Grundherrschaft)
        if (hasTable(s, "manor")) try (var q = s.sql("SELECT id,name,west,north,east,south,residents FROM manor"); var r = q.executeQuery()) {
            while (r.next()) {
                String lbl = r.getString(2) + " · " + r.getInt(7) + " 人";
                estates.rects().add(new RectShape(r.getString(1), lbl,
                        "<strong>私庄 · " + escape(r.getString(2)) + "</strong><br>在籍庄民：" + r.getInt(7) + " 人",
                        r.getInt(3), r.getInt(4), r.getInt(5) + 1, r.getInt(6) + 1,
                        0x4e9b72, 0.34f, 0x24723e, 2, 65.2));
            }
        }

        // Player Floating-Price Market Stalls
        if (hasTable(s, "stall") && hasTable(s, "bid")) try (var q = s.sql("""
                SELECT t.id,t.name,t.x,t.y,t.z,count(b.id) FROM stall t
                LEFT JOIN bid b ON b.stall=t.id AND b.remaining>0 WHERE t.x IS NOT NULL
                GROUP BY t.id"""); var r = q.executeQuery()) {
            while (r.next()) {
                String name = r.getString(2);
                int sx = r.getInt(3), sy = r.getInt(4), sz = r.getInt(5);
                int access = proximity != null ? proximity.marketAccess(sx >> 4, sz >> 4) : 100;
                markets.pois().add(new PoiPin(r.getString(1), name,
                        "<strong>" + escape(name) + "</strong><br>在榜实盘挂单：" + r.getInt(6)
                                + " 份<br>商路市场准入度：" + access + "%<br>纯玩家浮动市价 · 游戏内 /realm prices",
                        sx + .5, sy + 1.5, sz + .5, 0xebb42c));
            }
        }

        // Polity Capitals, Constitutional Ecologies, Bailiwicks & Reichsacht Status
        for (var t : s.titles()) {
            String holder = null;
            if (hasTable(s, "family") && hasTable(s, "kin")) {
                holder = s.value("SELECT k.name FROM family f JOIN kin k ON k.id=f.rep WHERE f.account=? AND f.ended IS NULL", t.seal());
                if (holder == null && t.seal() != null && t.seal().startsWith("族人·"))
                    holder = s.value("SELECT name FROM kin WHERE id=?", t.seal().substring(3));
            }
            if (holder == null) holder = t.seal();
            String ecoTag = (ecologies != null && t.parent() == null || "crown".equals(t.parent()))
                    ? (ecologies != null ? ecologies.ecologyOf(t.id()).label : "帝国直属诸侯") : "次级附庸采邑";
            boolean banned = hasTable(s, "reichsacht_ban")
                    && s.number("SELECT count(*) FROM reichsacht_ban WHERE target_polity=?", t.id()) > 0;
            String detail = "<strong>" + escape(t.name() + " (" + t.rank() + ")") + "</strong>"
                    + "<br>军盾位阶：" + escape(Charters.heerschildLabel(t.rank()))
                    + "<br>宪制生态：" + escape(ecoTag)
                    + "<br>现任持印：" + escape(String.valueOf(holder))
                    + (banned ? "<br><span style='color:#ff5555'>【帝国绝罚令 Reichsacht 生效中】</span>" : "");
            offices.pois().add(new PoiPin("seat_" + t.id(), t.name() + " (" + t.rank() + ")", detail,
                    t.x() * 16.0 + 8.0, 70.0, t.z() * 16.0 + 8.0, banned ? 0xff4444 : 0xd4af37));
        }
        if (hasTable(s, "bailiwick")) {
            try (var q = s.sql("SELECT id,polity,name,seat_cx,seat_cz,radius FROM bailiwick"); var r = q.executeQuery()) {
                while (r.next()) {
                    String pol = names.getOrDefault(r.getString(2), r.getString(2));
                    offices.pois().add(new PoiPin("bail_" + r.getInt(1), "代诉官署 · " + r.getString(3),
                            "<strong>地方代诉官署 (Amt / Vogtei) · " + escape(r.getString(3)) + "</strong><br>所属领邦："
                                    + escape(pol) + "<br>辐射半径：" + r.getInt(6) + " 区块",
                            r.getInt(4) * 16.0 + 8.0, 68.0, r.getInt(5) * 16.0 + 8.0, 0x6ec1ff));
                }
            }
        }

        // Paved Roads & Public Freight Routes
        if (hasTable(s, "chunk_road")) {
            var roadChunks = new HashSet<String>();
            try (var q = s.sql("SELECT cx,cz FROM chunk_road WHERE grade IN ('PAVED','WATERWAY')"); var r = q.executeQuery()) {
                while (r.next()) roadChunks.add(r.getInt(1) + "," + r.getInt(2));
            }
            int rSeg = 1;
            for (String rc : roadChunks) {
                String[] parts = rc.split(",");
                int cx = Integer.parseInt(parts[0]), cz = Integer.parseInt(parts[1]);
                for (int[] d : new int[][]{{1, 0}, {0, 1}}) {
                    if (roadChunks.contains((cx + d[0]) + "," + (cz + d[1]))) {
                        network.lines().add(new PolyLine("paved_" + (rSeg++), "帝国石铺军道干线",
                                List.of(new double[]{cx * 16 + 8.0, 65.5, cz * 16 + 8.0},
                                        new double[]{(cx + d[0]) * 16 + 8.0, 65.5, (cz + d[1]) * 16 + 8.0}),
                                0xd8a838, 3));
                    }
                }
            }
        }
        if (publicRoutes != null) {
            for (var entry : publicRoutes.entrySet()) {
                var route = entry.getValue();
                if (route.sea() && !route.path().isEmpty()) {
                    for (var berth : List.of(route.path().getFirst(), route.path().getLast())) {
                        ferries.pois().add(new PoiPin(berth.x() + "_" + berth.y() + "_" + berth.z(), "渡口泊位",
                                "已勘测公共航线深水泊位，驾船靠近木栈桥系缆桩上下船。",
                                berth.x() + .5, berth.y() + 1.0, berth.z() + .5, 0x46cdef));
                    }
                }
                int danger = logistics != null ? logistics.routeDanger(route.path(), route.sea()) : 0;
                int lineColor = route.sea() ? 0x46cdef : (danger >= 25 ? 0xd9534f : 0xe99844);
                var pts = route.path().stream().map(p -> new double[]{p.x() + .5, p.y() + 1.15, p.z() + .5}).toList();
                if (pts.size() >= 2) {
                    network.lines().add(new PolyLine(entry.getKey(),
                            (route.sea() ? "航线 · " : "驿道 · ") + entry.getKey() + "（险度 " + danger + "%）",
                            pts, lineColor, 4));
                }
            }
        }

        // Hearings, Occupations, Deeds, Bridges & Roadworks
        if (hasTable(s, "claim")) try (var q = s.sql("SELECT id,type,west,north,east,south FROM claim WHERE state='公示中'"); var r = q.executeQuery()) {
            while (r.next()) {
                String lbl = r.getString(2) + "公示 #" + r.getInt(1);
                hearings.rects().add(new RectShape(r.getString(1), lbl, escape(lbl),
                        16 * r.getInt(3), 16 * r.getInt(4), 16 * (r.getInt(5) + 1), 16 * (r.getInt(6) + 1),
                        0xb55c37, 0.38f, 0xb55c37, 1, 64.5));
            }
        }
        if (hasTable(s, "occupation")) try (var q = s.sql("""
                SELECT l.x,l.z,t.name,n.name FROM land l JOIN occupation o ON o.title=l.title AND o.active=1
                JOIN title t ON t.id=l.title JOIN title n ON n.id=o.nation"""); var rows = q.executeQuery()) {
            while (rows.next()) {
                int x = rows.getInt(1), z = rows.getInt(2);
                String lbl = rows.getString(3) + " · 实际控制国 " + rows.getString(4);
                transfers.rects().add(new RectShape(x + "_" + z, lbl, escape(lbl),
                        16 * x, 16 * z, 16 * (x + 1), 16 * (z + 1), 0xc36335, 0.40f, 0xc36335, 0, 64.5));
            }
        }
        if (hasTable(s, "land_cession") && hasTable(s, "treaty")) try (var q = s.sql("""
                SELECT c.treaty,t.name,c.donor,c.recipient,c.west,c.north,c.east,c.south
                FROM land_cession c JOIN treaty t ON t.id=c.treaty WHERE t.state='待批准'"""); var r = q.executeQuery()) {
            while (r.next()) {
                String lbl = r.getString(2) + " · " + names.get(r.getString(3)) + " → " + names.get(r.getString(4)) + "（待签）";
                deeds.rects().add(new RectShape(r.getString(1), lbl, escape(lbl),
                        r.getInt(5) * 16, r.getInt(6) * 16, (r.getInt(7) + 1) * 16, (r.getInt(8) + 1) * 16,
                        0xe9ab38, 0.24f, 0xe9ab38, 3, 65.5));
            }
        }
        if (hasTable(s, "crossing")) {
            populateBridgePins(s, tolls);
        }
        if (hasTable(s, "road_work")) {
            try (var q = s.sql("""
                    SELECT w.id,w.route,w.x,w.y,w.z,w.bid,t.paid FROM road_work w
                    LEFT JOIN trade t ON t.bid=w.bid WHERE w.result IS NULL"""); var row = q.executeQuery()) {
                while (row.next()) {
                    String state = row.getObject("paid") != null ? "已购料待验" : row.getObject("bid") == null ? "待筹款" : "收购中";
                    repairs.pois().add(new PoiPin(row.getString("id"), "养路 #" + row.getInt("id") + " · " + state,
                            escape(row.getString("route")) + " · 游戏内 /realm workdetail " + row.getInt("id"),
                            row.getInt("x") + .5, row.getInt("y") + 1.0, row.getInt("z") + .5, 0xd4a017));
                }
            }
        }

        return new WebMapSnapshot(revision, layers);
    }

    static void publishToBlueMap(WebMapSnapshot snap, Collection<BlueMapMap> maps) {
        var builtSets = new LinkedHashMap<String, MarkerSet>();
        for (var ld : snap.layers().values()) {
            var set = new MarkerSet(ld.title(), ld.toggleable(), ld.defaultHidden());
            for (var r : ld.rects()) {
                var builder = ShapeMarker.builder()
                        .label(escape(r.label()))
                        .detail(r.detailHtml())
                        .shape(Shape.createRect(r.west(), r.north(), r.east(), r.south()), (float) r.y())
                        .centerPosition()
                        .depthTestEnabled(false)
                        .lineWidth(r.lineWidth())
                        .fillColor(new Color(r.fillRgb(), r.fillAlpha()));
                if (r.lineWidth() > 0) {
                    builder.lineColor(new Color(r.lineRgb(), 0.92f));
                }
                set.put(r.id(), builder.build());
            }
            for (var ln : ld.lines()) {
                var pts = ln.points().stream().map(p -> new Vector3d(p[0], p[1], p[2])).toList();
                if (pts.size() >= 2) {
                    set.put(ln.id(), LineMarker.builder()
                            .label(escape(ln.label()))
                            .line(new Line(pts))
                            .centerPosition()
                            .depthTestEnabled(false)
                            .lineWidth(ln.lineWidth())
                            .lineColor(new Color(ln.lineRgb(), 0.95f))
                            .build());
                }
            }
            for (var p : ld.pois()) {
                set.put(p.id(), POIMarker.builder()
                        .label(escape(p.label()))
                        .detail(p.detailHtml())
                        .position(p.x(), p.y(), p.z())
                        .defaultIcon()
                        .build());
            }
            builtSets.put(ld.key(), set);
        }
        for (var map : maps) {
            map.getMarkerSets().putAll(builtSets);
        }
    }

    private static boolean hasTable(RealmStore s, String table) throws SQLException {
        return s.value("SELECT name FROM sqlite_master WHERE type='table' AND name=?", table) != null;
    }

    private static void populateBridgePins(RealmStore s, LayerData tolls) throws SQLException {
        var privileges = new HashMap<String, List<String>>();
        if (hasTable(s, "bridge_privilege")) {
            try (var q = s.sql("""
                    SELECT g.bridge,t.name,g.remaining FROM bridge_privilege g JOIN title t ON t.id=g.holder
                    WHERE g.remaining>0 ORDER BY g.bridge,g.id"""); var r = q.executeQuery()) {
                while (r.next()) privileges.computeIfAbsent(r.getString(1), unused -> new ArrayList<>())
                        .add(escape(r.getString(2)) + "　余 " + r.getInt(3) + " 次");
            }
        }
        try (var q = s.sql("""
                SELECT c.id,c.name,t.name,c.fee,c.x,c.y,c.z,c.currency FROM crossing c JOIN title t ON t.id=c.owner""");
             var r = q.executeQuery()) {
            while (r.next()) {
                String id = r.getString(1), name = r.getString(2);
                var lines = new ArrayList<String>();
                lines.add("<strong>" + escape(name) + "</strong>");
                lines.add("收费高权　" + escape(r.getString(3)));
                lines.add("每次通行　" + r.getInt(4) + " " + TollCoin.parse(r.getString(8)).label);
                var grants = privileges.getOrDefault(id, List.of());
                lines.add(grants.isEmpty() ? "当前无免税特许" : "免税特许诸侯");
                lines.addAll(grants);
                tolls.pois().add(new PoiPin(id, name, String.join("<br>", lines),
                        r.getInt(5) + .5, r.getInt(6) + 1.5, r.getInt(7) + .5, 0xd4a017));
            }
        }
    }

    private static final Map<String, Integer> POLITY_COLORS = Map.of(
            "crown", 0xb8583c,
            "riverhome", 0x427ea8,
            "march", 0x3f845e,
            "abbey", 0x765ba6,
            "hansaburg", 0xc4734d,
            "bohemia", 0x7c8075
    );

    static int colorForPolity(String id) {
        Integer preset = POLITY_COLORS.get(id);
        if (preset != null) return preset;
        return 0x404040 | (id.hashCode() & 0x9f9f9f);
    }

    private static void emitSovereignSpan(LayerData countries, LayerData empire, String id, String name, boolean inside, int west, int east, int z) {
        String key = id + "_" + west + "_" + z;
        int x1 = west * 16, x2 = (east + 1) * 16, z1 = z * 16, z2 = z1 + 16;
        int rgb = colorForPolity(id);
        String safeName = name == null ? id : name;
        countries.rects().add(new RectShape(key, safeName,
                "<strong>" + escape(safeName) + "</strong><br>" + (inside ? "神圣罗马帝国直属诸侯邦" : "帝国境外独立王国"),
                x1, z1, x2, z2, rgb, 0.42f, 0x3b2a22, 1, 64.0));
        if (inside) {
            empire.rects().add(new RectShape(key, "神圣帝国 · " + safeName,
                    "<strong>神圣罗马帝国诸侯 · " + escape(safeName) + "</strong>",
                    x1, z1, x2, z2, 0x8661a9, 0.36f, 0x5c3d7a, 1, 64.1));
        }
    }

    private static void emitSubFiefSpan(LayerData subFiefs, String subId, String rootId,
                                        Map<String, String> names, Map<String, String> ranks,
                                        int west, int east, int z) {
        String key = "sub_" + subId + "_" + west + "_" + z;
        String chain = names.getOrDefault(rootId, rootId) + " → " + names.getOrDefault(subId, subId)
                + "（" + ranks.getOrDefault(subId, "采邑") + "）";
        int fill = 0x8f3a2f ^ ((subId.hashCode() & 0x333333));
        subFiefs.rects().add(new RectShape(key, chain,
                "<strong>次级附庸封邑 (Afterlehen)</strong><br>" + escape(chain),
                west * 16, z * 16, (east + 1) * 16, (z + 1) * 16,
                fill, 0.35f, 0xa2362c, 2, 64.8));
    }

    static String escape(String name) {
        if (name == null) return "";
        return name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
