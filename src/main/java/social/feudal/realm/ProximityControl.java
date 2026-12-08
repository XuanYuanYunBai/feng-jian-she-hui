package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.entity.Player;
import social.feudal.transport.HaulNetwork.Point;
import social.feudal.transport.RoadSurface;
import static social.feudal.ui.Menus.*;

/**
 * EU5-inspired spatial projection engine:
 * Capital -> Road/Waterway/PostalRelay Proximity (0-100) -> Control (0-100%) & Market Access (0-100%),
 * cross-linked with Bailiwicks, Court Officers, Court Pillars, HRE Ecologies, Deepwater Wharves,
 * Merchant Exchanges, Chunk Development (1-30), Trade Charters, and War Devastation.
 */
public final class ProximityControl {
    public enum RoadGrade {
        WILD("荒野小径", 12),
        EARTH_GRAVEL("夯土碎石路", 5),
        PAVED("圆石砖石道", 3),
        WATERWAY("通航河海线", 2);

        public final String label;
        public final int stepLoss;
        RoadGrade(String label, int stepLoss) {
            this.label = label;
            this.stepLoss = stepLoss;
        }
    }

    public enum Zone {
        RIVER_PLAINS("河谷平原", "粮仓与亚麻弦索", 200, 15, false),
        HIGHLAND_MOUNTAIN("山地高地", "富铁与冶金焦煤", 30, 150, false),
        COAST_MARSH("海岸盐泽", "官盐与海贝灰浆", 65, 20, true),
        WOODLAND("林莽猎场", "栋梁硬木与重鞣熟革", 75, 35, false),
        ARID_STEPPE("旱塬牧场", "金铜硝石与战马", 20, 130, false);

        public final String label;
        public final String specialty;
        public final int cropYieldPercent;
        public final int oreYieldPercent;
        public final boolean saltWorks;

        Zone(String label, String specialty, int cropYieldPercent, int oreYieldPercent, boolean saltWorks) {
            this.label = label;
            this.specialty = specialty;
            this.cropYieldPercent = cropYieldPercent;
            this.oreYieldPercent = oreYieldPercent;
            this.saltWorks = saltWorks;
        }

        public static Zone fromBiomeKey(String key) {
            if (key == null) return RIVER_PLAINS;
            String u = key.toUpperCase(Locale.ROOT);
            if (u.contains("OCEAN") || u.contains("BEACH") || u.contains("SHORE")
                    || u.contains("SWAMP") || u.contains("MANGROVE")) return COAST_MARSH;
            if (u.contains("PEAK") || u.contains("HILL") || u.contains("MOUNTAIN")
                    || u.contains("WINDSWEPT") || u.contains("SLOPE") || u.contains("GROVE")
                    || u.contains("TAIGA") || u.contains("CHERRY")) return HIGHLAND_MOUNTAIN;
            if (u.contains("DESERT") || u.contains("BADLANDS") || u.contains("SAVANNA")) return ARID_STEPPE;
            if (u.contains("FOREST") || u.contains("JUNGLE") || u.contains("WOOD")) return WOODLAND;
            return RIVER_PLAINS;
        }

        public static Zone at(World world, int blockX, int blockY, int blockZ) {
            Biome biome = world.getBiome(blockX, Math.clamp(blockY, world.getMinHeight(), world.getMaxHeight() - 1), blockZ);
            return fromBiomeKey(biome.getKey().getKey());
        }

        public int regionalDemandPercent(String goods) {
            return switch (goods) {
                case "小麦", "干草", "面包", "亚麻弦索" -> switch (this) {
                    case RIVER_PLAINS -> 80;
                    case HIGHLAND_MOUNTAIN -> 175;
                    case ARID_STEPPE -> 195;
                    case COAST_MARSH -> 140;
                    case WOODLAND -> 130;
                };
                case "铁锭", "桥路铁件", "冶金焦煤" -> switch (this) {
                    case HIGHLAND_MOUNTAIN -> 80;
                    case RIVER_PLAINS -> 175;
                    case COAST_MARSH -> 170;
                    case WOODLAND -> 155;
                    case ARID_STEPPE -> 165;
                };
                case "金锭", "铜锭", "助熔硝石" -> switch (this) {
                    case ARID_STEPPE -> 80;
                    case HIGHLAND_MOUNTAIN -> 150;
                    case RIVER_PLAINS -> 180;
                    case WOODLAND -> 175;
                    case COAST_MARSH -> 170;
                };
                case "官盐", "盐腌肉脯", "海贝灰浆" -> switch (this) {
                    case COAST_MARSH -> 80;
                    case HIGHLAND_MOUNTAIN -> 185;
                    case RIVER_PLAINS -> 155;
                    case WOODLAND -> 165;
                    case ARID_STEPPE -> 180;
                };
                case "原木", "皮革", "栋梁硬木", "重鞣熟革", "松脂沥青" -> switch (this) {
                    case WOODLAND -> 80;
                    case ARID_STEPPE -> 190;
                    case HIGHLAND_MOUNTAIN -> 170;
                    case COAST_MARSH -> 155;
                    case RIVER_PLAINS -> 145;
                };
                case "羊毛" -> switch (this) {
                    case HIGHLAND_MOUNTAIN, ARID_STEPPE -> 85;
                    case COAST_MARSH -> 145;
                    case RIVER_PLAINS, WOODLAND -> 125;
                };
                default -> 100;
            };
        }
    }

    private final RealmStore s;
    private final RealmService realm;
    ImperialBureaucracy bureaucracy;
    ManorialTerritorialization territorial;
    ImperialEcologies ecologies;
    RegionalResourceOverhaul resources;
    CampaignWarfare campaigns;
    EconomicInfrastructure economy;

    private long cachedEpoch = -1;
    private int cachedRouteRevision = -1;
    private final Map<String, Map<Long, Integer>> proximityCache = new HashMap<>();
    private final Map<Long, Integer> marketAccessCache = new HashMap<>();

    public ProximityControl(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_road(
              cx INTEGER NOT NULL, cz INTEGER NOT NULL, grade TEXT NOT NULL,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_zone(
              cx INTEGER NOT NULL, cz INTEGER NOT NULL, zone TEXT NOT NULL,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
    }

    public void recordRoadGrade(int cx, int cz, RoadGrade grade) throws SQLException {
        String existing = s.value("SELECT grade FROM chunk_road WHERE cx=? AND cz=?", cx, cz);
        if (existing != null && RoadGrade.valueOf(existing).stepLoss <= grade.stepLoss) return;
        s.update("INSERT OR REPLACE INTO chunk_road VALUES(?,?,?)", cx, cz, grade.name());
    }

    public RoadGrade roadGradeAt(int cx, int cz) throws SQLException {
        String existing = s.value("SELECT grade FROM chunk_road WHERE cx=? AND cz=?", cx, cz);
        if (existing != null) return RoadGrade.valueOf(existing);
        if (realm != null) {
            for (var route : realm.publicRoutes.values()) {
                for (var pt : route.path()) {
                    if ((pt.x() >> 4) == cx && (pt.z() >> 4) == cz) {
                        return route.sea() ? RoadGrade.WATERWAY : RoadGrade.PAVED;
                    }
                }
            }
        }
        return RoadGrade.WILD;
    }

    public void recordRoutePath(boolean sea, List<Point> path) throws SQLException {
        RoadGrade grade = sea ? RoadGrade.WATERWAY : RoadGrade.EARTH_GRAVEL;
        var visited = new HashSet<Long>();
        for (Point p : path) {
            int cx = p.x() >> 4, cz = p.z() >> 4;
            if (!visited.add(RealmStore.chunkKey(cx, cz))) continue;
            RoadGrade actual = grade;
            if (!sea && realm != null && realm.roads.loaded(p)) {
                var surf = RoadSurface.of(realm.roads.block(p).getType());
                if (surf == RoadSurface.COBBLE || surf == RoadSurface.MASONRY || surf == RoadSurface.WOOD) {
                    actual = RoadGrade.PAVED;
                }
            }
            recordRoadGrade(cx, cz, actual);
        }
    }

    public Zone zoneAtChunk(int cx, int cz) throws SQLException {
        String saved = s.value("SELECT zone FROM chunk_zone WHERE cx=? AND cz=?", cx, cz);
        if (saved != null) return Zone.valueOf(saved);
        if (realm != null && realm.world.isChunkLoaded(cx, cz)) {
            Zone z = Zone.at(realm.world, cx * 16 + 8, 68, cz * 16 + 8);
            s.update("INSERT OR REPLACE INTO chunk_zone VALUES(?,?,?)", cx, cz, z.name());
            return z;
        }
        return Zone.RIVER_PLAINS;
    }

    public void setZoneForChunk(int cx, int cz, Zone zone) throws SQLException {
        s.update("INSERT OR REPLACE INTO chunk_zone VALUES(?,?,?)", cx, cz, zone.name());
    }

    private void ensureFresh() {
        int routeRev = realm == null ? 0 : realm.mapRevision;
        if (cachedEpoch == s.epoch() && cachedRouteRevision == routeRev) return;
        proximityCache.clear();
        marketAccessCache.clear();
        cachedEpoch = s.epoch();
        cachedRouteRevision = routeRev;
    }

    private Map<Long, RoadGrade> roadGrades() throws SQLException {
        var map = new HashMap<Long, RoadGrade>();
        try (var q = s.sql("SELECT cx,cz,grade FROM chunk_road"); var r = q.executeQuery()) {
            while (r.next()) map.put(RealmStore.chunkKey(r.getInt(1), r.getInt(2)), RoadGrade.valueOf(r.getString(3)));
        }
        if (realm != null) {
            for (var route : realm.publicRoutes.values()) {
                RoadGrade rg = route.sea() ? RoadGrade.WATERWAY : RoadGrade.PAVED;
                for (var pt : route.path()) {
                    long k = RealmStore.chunkKey(pt.x() >> 4, pt.z() >> 4);
                    RoadGrade prev = map.get(k);
                    if (prev == null || rg.stepLoss < prev.stepLoss) map.put(k, rg);
                }
            }
        }
        return map;
    }

    private Set<Long> postalRelayChunks() throws SQLException {
        var relays = new HashSet<Long>();
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='civic_work'") == null) return relays;
        try (var q = s.sql("SELECT cx,cz FROM civic_work WHERE kind='POSTAL_RELAY'"); var r = q.executeQuery()) {
            while (r.next()) relays.add(RealmStore.chunkKey(r.getInt(1), r.getInt(2)));
        }
        return relays;
    }

    private Set<Long> brokenRoadChunks() throws SQLException {
        var broken = new HashSet<Long>();
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='road_work'") == null) return broken;
        try (var q = s.sql("SELECT x,z FROM road_work WHERE result IS NULL"); var r = q.executeQuery()) {
            while (r.next()) broken.add(RealmStore.chunkKey(r.getInt(1) >> 4, r.getInt(2) >> 4));
        }
        return broken;
    }

    /** EU5 Proximity (0-100) from a title's seat across road, postal relay, and river networks. */
    public int chunkProximity(String titleId, int targetCx, int targetCz) throws SQLException {
        ensureFresh();
        var byChunk = proximityCache.get(titleId);
        if (byChunk == null) {
            byChunk = computeProximityMap(titleId);
            proximityCache.put(titleId, byChunk);
        }
        Integer val = byChunk.get(RealmStore.chunkKey(targetCx, targetCz));
        if (val != null) return val;
        var seat = s.title(titleId);
        int manhattan = Math.abs(seat.x() - targetCx) + Math.abs(seat.z() - targetCz);
        return Math.max(0, 100 - manhattan * RoadGrade.WILD.stepLoss);
    }

    private Map<Long, Integer> computeProximityMap(String titleId) throws SQLException {
        var seat = s.title(titleId);
        var grades = roadGrades();
        var relays = postalRelayChunks();
        var broken = brokenRoadChunks();
        var domain = new HashSet<Long>();
        String nation = s.politics.nation(titleId);
        try (var q = s.sql("SELECT l.x,l.z,l.title FROM land l")) {
            try (var r = q.executeQuery()) {
                while (r.next()) {
                    String owner = r.getString(3);
                    if (owner.equals(titleId) || (nation != null && nation.equals(s.politics.nation(owner)))) {
                        domain.add(RealmStore.chunkKey(r.getInt(1), r.getInt(2)));
                    }
                }
            }
        }
        domain.addAll(grades.keySet());
        domain.addAll(relays);
        long startKey = RealmStore.chunkKey(seat.x(), seat.z());
        domain.add(startKey);

        record State(int cx, int cz, int prox) {}
        var best = new HashMap<Long, Integer>();
        var pq = new PriorityQueue<State>(Comparator.comparingInt(State::prox).reversed());
        best.put(startKey, 100);
        pq.add(new State(seat.x(), seat.z(), 100));

        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!pq.isEmpty()) {
            var cur = pq.poll();
            long curKey = RealmStore.chunkKey(cur.cx, cur.cz);
            if (cur.prox < best.getOrDefault(curKey, -1)) continue;
            if (cur.prox <= 0) continue;
            for (int[] d : dirs) {
                int nx = cur.cx + d[0], nz = cur.cz + d[1];
                long nk = RealmStore.chunkKey(nx, nz);
                if (!domain.contains(nk) && Math.abs(nx - seat.x()) + Math.abs(nz - seat.z()) > 96) continue;
                RoadGrade g = grades.getOrDefault(nk, RoadGrade.WILD);
                int stepLoss = relays.contains(nk) ? 1 : g.stepLoss;
                int loss = stepLoss + (broken.contains(nk) ? 15 : 0);
                int nextProx = Math.max(0, cur.prox - loss);
                if (nextProx > best.getOrDefault(nk, -1)) {
                    best.put(nk, nextProx);
                    if (nextProx > 0) pq.add(new State(nx, nz, nextProx));
                }
            }
        }
        return best;
    }

    /** EU5 Control (0-100%) combining Proximity, Bailiff/Depot/Manor/PostalRelay floor, Development, Officers & Devastation. */
    public int chunkControl(String titleId, int cx, int cz) throws SQLException {
        int prox = chunkProximity(titleId, cx, cz);
        var seat = s.title(titleId);

        CampaignWarfare cw = campaigns != null ? campaigns : (realm != null ? realm.campaigns : null);
        if (cw != null && cw.isChunkHostileOccupied(cx, cz, titleId)) {
            return Math.min(15, prox / 5);
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='occupation'") != null) {
            if (s.number("SELECT count(*) FROM occupation WHERE title=? AND active=1", titleId) > 0) {
                return Math.min(20, prox / 4);
            }
        }
        if (s.number("SELECT count(*) FROM fief_term WHERE title=? AND state='叛乱'", titleId) > 0) {
            return Math.min(25, prox / 3);
        }
        int devastation = cw != null ? cw.chunkDevastation(cx, cz) : 0;
        if (seat.x() == cx && seat.z() == cz) {
            return Math.clamp(100 - devastation / 2, 25, 100);
        }

        int floor = 0;
        if (s.number("SELECT count(*) FROM depot WHERE x=? AND z=?", cx, cz) > 0) floor = Math.max(floor, 20);
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
            if (s.number("SELECT count(*) FROM manor WHERE (x>>4)=? AND (z>>4)=? AND residents>=100", cx, cz) > 0) {
                floor = Math.max(floor, 25);
            }
        }
        String polity = polityRoot(titleId);
        ImperialBureaucracy bur = bureaucracy != null ? bureaucracy : (realm != null ? realm.bureaucracy : null);
        if (bur != null) {
            floor = Math.max(floor, bur.projectedBailiwickControl(titleId, cx, cz));
        }

        int bonus = 0;
        EconomicInfrastructure econ = economy != null ? economy : (realm != null ? realm.economy : null);
        if (econ != null) {
            int dev = econ.effectiveDevelopmentAt(cx, cz);
            bonus += EconomicInfrastructure.controlBonusForDevelopment(dev);
            if (econ.hasCivicWorkAt(cx, cz, EconomicInfrastructure.CivicWorkKind.POSTAL_RELAY)) {
                floor = Math.max(floor, 35);
                bonus += 12;
            }
        }
        if (bur != null && bur.hasOfficer(polity, ImperialBureaucracy.CourtRole.SENESCHAL)) {
            bonus += 12;
        }
        ManorialTerritorialization terr = territorial != null ? territorial : (realm != null ? realm.territorial : null);
        if (terr != null && terr.hasCourtPillarNear(titleId, cx, cz)) {
            bonus += 10;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='crown_authority'") != null) {
            int crown = 2;
            if (s.value("SELECT level FROM crown_authority WHERE polity=?", polity) != null) {
                crown = s.number("SELECT level FROM crown_authority WHERE polity=?", polity);
            }
            bonus += switch (crown) {
                case 1 -> -5;
                case 2 -> 0;
                case 3 -> 10;
                case 4 -> 20;
                default -> 0;
            };
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feudal_contract'") != null) {
            int rights = s.number("SELECT rights FROM feudal_contract WHERE fief=?", titleId);
            if ((rights & FeudalContracts.Right.COINAGE.mask) != 0) bonus += 10;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='estate_standing'") != null) {
            String clergyRaw = s.value("SELECT satisfaction FROM estate_standing WHERE polity=? AND estate='CLERGY'", polity);
            int clergySat = clergyRaw == null ? 55 : Integer.parseInt(clergyRaw);
            if (clergySat >= 65) bonus += 5;
            else if (clergySat < 30) bonus -= 10;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='domain_edict'") != null) {
            if ("LANDFRIEDEN".equals(s.value("SELECT focus FROM domain_edict WHERE polity=?", polity))) bonus += 8;
        }
        int rawCtrl = Math.max(floor, prox + bonus) - devastation / 2;
        return Math.clamp(rawCtrl, 0, 100);
    }

    public String polityRoot(String titleId) throws SQLException {
        String nation = s.politics.nation(titleId);
        return nation == null ? "crown" : nation;
    }

    /** EU5 Market Access (0-100%) traced from Market Hubs & Deepwater Wharves + Development & Merchant Exchanges. */
    public int marketAccess(int cx, int cz) throws SQLException {
        ensureFresh();
        if (marketAccessCache.isEmpty()) computeMarketAccessMap();
        Integer cached = marketAccessCache.get(RealmStore.chunkKey(cx, cz));
        int base = cached != null ? cached : fallbackMarketAccess(cx, cz);

        EconomicInfrastructure econ = economy != null ? economy : (realm != null ? realm.economy : null);
        if (econ != null) {
            base += EconomicInfrastructure.marketAccessBonusForDevelopment(econ.effectiveDevelopmentAt(cx, cz));
            if (econ.hasCivicWorkAt(cx, cz, EconomicInfrastructure.CivicWorkKind.MERCHANT_EXCHANGE)) {
                base += 12;
            }
        }

        String owner = s.owner(cx, cz);
        if (owner != null) {
            String polity = polityRoot(owner);
            ImperialBureaucracy bur = bureaucracy != null ? bureaucracy : (realm != null ? realm.bureaucracy : null);
            if (bur != null && bur.hasOfficer(polity, ImperialBureaucracy.CourtRole.CHAMBERLAIN)) {
                base += 15;
            }
            ImperialEcologies eco = ecologies != null ? ecologies : (realm != null ? realm.ecologies : null);
            if (eco != null) {
                base += eco.marketAccessModifier(owner);
            }
            RegionalResourceOverhaul res = resources != null ? resources : (realm != null ? realm.resources : null);
            if (res != null) {
                base += res.tradeCharterMarketBonus(polity);
            }
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='domain_edict'") != null) {
                if ("HANDELSBLUTE".equals(s.value("SELECT focus FROM domain_edict WHERE polity=?", polity))) base += 12;
            }
        }
        return Math.clamp(base, 10, 100);
    }

    private int fallbackMarketAccess(int cx, int cz) throws SQLException {
        int best = 15;
        for (var hub : marketHubs()) {
            int dist = Math.abs(hub[0] - cx) + Math.abs(hub[1] - cz);
            best = Math.max(best, 100 - dist * 10);
        }
        return Math.clamp(best, 10, 100);
    }

    private List<int[]> marketHubs() throws SQLException {
        var hubs = new ArrayList<int[]>();
        try (var q = s.sql("SELECT x,z FROM depot WHERE id='town'"); var r = q.executeQuery()) {
            while (r.next()) hubs.add(new int[]{r.getInt(1), r.getInt(2)});
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='stall'") != null) {
            try (var q = s.sql("""
                    SELECT t.x>>4, t.z>>4 FROM stall t JOIN bid b ON b.stall=t.id
                    WHERE t.x IS NOT NULL AND b.remaining>0 GROUP BY t.id"""); var r = q.executeQuery()) {
                while (r.next()) hubs.add(new int[]{r.getInt(1), r.getInt(2)});
            }
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='civic_work'") != null) {
            try (var q = s.sql("SELECT cx,cz FROM civic_work WHERE kind='DEEPWATER_WHARF'"); var r = q.executeQuery()) {
                while (r.next()) hubs.add(new int[]{r.getInt(1), r.getInt(2)});
            }
        }
        if (hubs.isEmpty()) {
            for (var t : s.titles()) if (t.parent() == null) hubs.add(new int[]{t.x(), t.z()});
        }
        return hubs;
    }

    private void computeMarketAccessMap() throws SQLException {
        var hubs = marketHubs();
        var grades = roadGrades();
        record Node(int cx, int cz, int access) {}
        var pq = new PriorityQueue<Node>(Comparator.comparingInt(Node::access).reversed());
        for (int[] h : hubs) {
            long k = RealmStore.chunkKey(h[0], h[1]);
            marketAccessCache.put(k, 100);
            pq.add(new Node(h[0], h[1], 100));
        }
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!pq.isEmpty() && marketAccessCache.size() < 8000) {
            var cur = pq.poll();
            long ck = RealmStore.chunkKey(cur.cx, cur.cz);
            if (cur.access < marketAccessCache.getOrDefault(ck, 0)) continue;
            if (cur.access <= 15) continue;
            for (int[] d : dirs) {
                int nx = cur.cx + d[0], nz = cur.cz + d[1];
                long nk = RealmStore.chunkKey(nx, nz);
                RoadGrade g = grades.getOrDefault(nk, RoadGrade.WILD);
                int stepCost = switch (g) {
                    case WATERWAY -> 2;
                    case PAVED -> 3;
                    case EARTH_GRAVEL -> 5;
                    case WILD -> 10;
                };
                int next = Math.max(10, cur.access - stepCost);
                if (next > marketAccessCache.getOrDefault(nk, 0)) {
                    marketAccessCache.put(nk, next);
                    if (next > 15) pq.add(new Node(nx, nz, next));
                }
            }
        }
    }

    public int recommendedPricePercent(String goods, int cx, int cz) throws SQLException {
        Zone zone = zoneAtChunk(cx, cz);
        int access = marketAccess(cx, cz);
        int baseDemand = zone.regionalDemandPercent(goods);
        if (baseDemand > 100) {
            int isolationPremium = (100 - access) / 4;
            return baseDemand + isolationPremium;
        }
        int exportDiscount = (100 - access) / 5;
        return Math.max(60, baseDemand - exportDiscount);
    }

    public void openControlDialog(Player p, String[] args) throws SQLException {
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        String owner = args.length >= 2 ? args[1] : s.owner(cx, cz);
        Zone zone = realm != null ? Zone.at(realm.world, p.getLocation().getBlockX(), p.getLocation().getBlockY(), p.getLocation().getBlockZ()) : zoneAtChunk(cx, cz);
        setZoneForChunk(cx, cz, zone);
        int access = marketAccess(cx, cz);
        int dev = (realm != null && realm.campaigns != null) ? realm.campaigns.chunkDevastation(cx, cz) : 0;
        int econDev = (realm != null && realm.economy != null) ? realm.economy.effectiveDevelopmentAt(cx, cz) : 1;
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("所在区块　" + cx + "，" + cz + "　｜　风土产区　" + zone.label + "（" + zone.specialty + "）"));
        body.add(text("农作收成　" + zone.cropYieldPercent + "%　｜　金属矿富　" + zone.oreYieldPercent + "%　｜　开发度　" + econDev + "/30　｜　焦土度　" + dev + "%"));
        String quoteHint = (realm != null && realm.resources != null)
                ? "精锻钢 " + realm.resources.discoverMarketQuote("精锻钢锭").summaryLine()
                : "纯玩家商站实盘浮动定价";
        body.add(text("市场准入度　" + access + "%　｜　" + quoteHint));
        if (owner == null) {
            body.add(text("当前区块尚未归属任何登记领邦。可在「踏勘与渐进领地化」草创核心领或凭道路/法柱/巡防高权辐射并入。"));
            buttons.add(command("踏勘与渐进领地化", "realm territorialize"));
        } else {
            var t = s.title(owner);
            int prox = chunkProximity(t.id(), cx, cz);
            int ctrl = chunkControl(t.id(), cx, cz);
            String polity = polityRoot(t.id());
            String ecoName = realm != null && realm.ecologies != null ? realm.ecologies.ecologyOf(polity).label : "世俗领邦";
            body.add(text("管辖领印　" + t.name() + "（" + Charters.heerschildLabel(t.rank()) + " · " + ecoName + "）"));
            body.add(text("治所可达性　" + prox + " / 100　｜　实际控制度　" + ctrl + "%"));
            body.add(text("控制度决定税收、战时庄园民兵动员额及治安；兴建【帝国驿站马坊】、【深水商港栈桥】与提升【区块开发度】可显著拓展辐射。"));
            buttons.add(command("深度经济与市政基建", "realm economy"));
            buttons.add(command("地质贫富探矿", "realm prospect"));
            buttons.add(command("跨邦贸易契约与禁运", "realm trade " + polity));
            buttons.add(command("领土战役与要塞防务", "realm war"));
        }
        buttons.add(command("各地商站行情", "realm prices"));
        buttons.add(command("驿道与公共货运", "realm freight"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "风土、可达性与控制度", body, List.of(), buttons, 2);
    }
}
