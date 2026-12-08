package social.feudal.realm;

import java.awt.Color;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.map.*;

/**
 * Four-Layer Nested Feudal & Geological Cartography (`四层嵌套式封建疆域与地质经济舆图`):
 * - Layer 1 (`NESTED_FEUDAL`): Hierarchical parent -> sub-fief (`Afterlehen`) -> bailiwick -> private manor (`Grundherrschaft`).
 * - Layer 2 (`WAR_ZOC_LOGISTICS`): 3x3 Fortification Zone of Control (ZOC) halos, war occupations, Wagenburg siege camps, roads.
 * - Layer 3 (`IMPERIAL_MEMBERS_MARKETS`): Imperial Reichsstände membership, active player market hubs & workshops.
 * - Layer 4 (`GEOLOGY_DEVELOPMENT`): Prospected 5-Tier Geological Richness (Motherlode Gold/Purple, Abundant Emerald,
 *   Barren Slate), Stone Irrigation Aqueducts (Cyan channels), and High-Development Metropolis centers!
 */
public final class PoliticalMap extends MapRenderer implements Listener {
    public enum MapLayer {
        NESTED_FEUDAL("封建层级嵌套层（帝国▸宗主邦▸次级封邑▸私庄）", "帝国疆域图"),
        WAR_ZOC_LOGISTICS("军略要塞与粮道层（3x3要塞ZOC▸占领斜纹▸车营▸军道）", "领地疆界图"),
        IMPERIAL_MEMBERS_MARKETS("帝国成员与商路层（皇冠直属▸选侯邦▸商站工坊）", "帝国疆域图"),
        GEOLOGY_DEVELOPMENT("地质贫富与经济开发层（王脉▸丰饶▸贫瘠▸引水渡槽▸开发度）", "地方勘界图");

        public final String hudLabel;
        public final String canvasHeader; // Must strictly use glyphs in MapLegend.FONT!

        MapLayer(String hudLabel, String canvasHeader) {
            this.hudLabel = hudLabel;
            this.canvasHeader = canvasHeader;
        }

        public MapLayer next() {
            MapLayer[] all = values();
            return all[(ordinal() + 1) % all.length];
        }
    }

    public enum BorderKind {
        NONE,
        SUBFIEF_NESTED,
        SOVEREIGN_OUTER
    }

    public record NestedChunkSample(
            String titleId,
            String rootPolity,
            int feudalDepth,
            BorderKind eastBorder,
            BorderKind southBorder,
            boolean hasManor,
            boolean zocFort,
            boolean inZocHalo,
            boolean warOccupied,
            boolean siegeCamp,
            boolean pavedRoad
    ) {}

    private static final Color PAPER = new Color(235, 217, 165);
    private static final Color INK = new Color(42, 34, 32);
    private static final Color SUBFIEF_CRIMSON = new Color(118, 48, 38);
    private static final Color MANOR_FRAME = new Color(36, 114, 62);
    private static final Color ZOC_CRIMSON = new Color(186, 44, 36);
    private static final Color ZOC_HALO = new Color(204, 132, 48);
    private static final Color ROAD_GOLD = new Color(214, 178, 78);
    private static final Color CAMP_ORANGE = new Color(235, 110, 28);
    private static final Color AQUEDUCT_CYAN = new Color(46, 166, 206);
    private static final Color MOTHERLODE_GOLD = new Color(224, 172, 38);
    private static final Color ABUNDANT_EMERALD = new Color(66, 154, 88);
    private static final Color BARREN_ASH = new Color(128, 120, 108);
    private static final Color[] PALETTE = {
            new Color(166, 88, 64), new Color(64, 116, 84), new Color(110, 90, 146),
            new Color(82, 130, 158), new Color(164, 124, 58), new Color(108, 122, 70)
    };
    private static final int[] ZOOM_RADII = {0, 32, 12, 6}; // 0=Full, 32=65x65, 12=25x25, 6=13x13

    private record Lens(Charters.Bounds area, Charters.Bounds selection, String caption) {}

    private final Map<UUID, Lens> lenses = new HashMap<>();
    private final Map<UUID, MapLayer> viewerLayers = new HashMap<>();
    private final Map<UUID, Integer> viewerZoomIdx = new HashMap<>();
    private final Map<UUID, Integer> drawn = new HashMap<>();
    private final RealmStore store;
    private final RealmService realm;
    private int revision;

    public PoliticalMap(RealmStore store) {
        this(store, null);
    }

    public PoliticalMap(RealmStore store, RealmService realm) {
        super(true);
        this.store = store;
        this.realm = realm;
    }

    void empire(UUID viewer, boolean enabled) {
        viewerLayers.put(viewer, enabled ? MapLayer.IMPERIAL_MEMBERS_MARKETS : MapLayer.NESTED_FEUDAL);
        drawn.remove(viewer);
    }

    void invalidate() { revision++; }

    void forget(UUID viewer) {
        drawn.remove(viewer);
        lenses.remove(viewer);
        viewerZoomIdx.remove(viewer);
    }

    void local(UUID viewer, int x, int z) {
        viewerZoomIdx.put(viewer, 2);
        lenses.put(viewer, new Lens(new Charters.Bounds(x - 12, z - 12, x + 12, z + 12), null, "25 x 25 区块"));
        drawn.remove(viewer);
    }

    void select(UUID viewer, Charters.Bounds b, String caption) {
        lenses.put(viewer, new Lens(new Charters.Bounds(b.west() - 4, b.north() - 4, b.east() + 4, b.south() + 4), b, caption));
        drawn.remove(viewer);
    }

    public String describeNestedChainAt(int cx, int cz) throws SQLException {
        String owner = store.owner(cx, cz);
        var parts = new ArrayList<String>();
        if (owner == null) {
            parts.add("无主荒野");
        } else {
            var lineage = new ArrayList<String>();
            String cur = owner;
            int guard = 0;
            while (cur != null && guard++ < 8) {
                var t = store.title(cur);
                lineage.addFirst(t.name() + "(" + t.rank() + ")");
                cur = t.parent();
            }
            parts.addAll(lineage);
        }
        if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='bailiwick'") != null) {
            String bail = store.value("""
                SELECT name FROM bailiwick WHERE polity IS NOT NULL
                AND abs(seat_cx-?) + abs(seat_cz-?) <= radius ORDER BY abs(seat_cx-?) + abs(seat_cz-?) LIMIT 1""", cx, cz, cx, cz);
            if (bail != null) parts.add("代诉官署·" + bail);
        }
        if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
            int bx = cx * 16 + 8, bz = cz * 16 + 8;
            String manorName = store.value("""
                SELECT name FROM manor WHERE west<=? AND east>=? AND north<=? AND south>=? LIMIT 1""",
                    bx, bx, bz, bz);
            if (manorName != null) parts.add("私庄·" + manorName);
        }
        if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_geology'") != null) {
            String minTier = store.value("SELECT mineral_tier FROM chunk_geology WHERE cx=? AND cz=? AND prospected=1", cx, cz);
            if (minTier != null) {
                parts.add(GeologicalWorldGen.RichnessTier.valueOf(minTier).label);
            }
        }
        return String.join(" ▸ ", parts);
    }

    public NestedChunkSample sampleChunk(int cx, int cz) throws SQLException {
        String title = store.owner(cx, cz);
        String root = resolveRootPolity(title);
        int depth = computeFeudalDepth(title);

        String eastTitle = store.owner(cx + 1, cz);
        String southTitle = store.owner(cx, cz + 1);
        BorderKind eastBorder = classifyBorder(title, root, eastTitle, resolveRootPolity(eastTitle));
        BorderKind southBorder = classifyBorder(title, root, southTitle, resolveRootPolity(southTitle));

        boolean hasManor = false;
        if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
            int w = cx * 16, e = cx * 16 + 15, n = cz * 16, s = cz * 16 + 15;
            hasManor = store.number("""
                SELECT count(*) FROM manor WHERE east>=? AND west<=? AND south>=? AND north<=?""", w, e, n, s) > 0;
        }

        boolean zocFort = false, inZocHalo = false, occupied = false, camp = false, road = false;
        if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='campaign_war'") != null) {
            CampaignWarfare cw = (realm != null && realm.campaigns != null) ? realm.campaigns : new CampaignWarfare(store, null);
            zocFort = title != null && cw.evaluateSectorDefense(cx, cz).projectsZoc();
            if (!zocFort && title != null) {
                for (int dx = -1; dx <= 1 && !inZocHalo; dx++) {
                    for (int dz = -1; dz <= 1 && !inZocHalo; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        if (store.owner(cx + dx, cz + dz) != null && cw.evaluateSectorDefense(cx + dx, cz + dz).projectsZoc()) {
                            inZocHalo = true;
                        }
                    }
                }
            }
            occupied = store.number("SELECT count(*) FROM campaign_occupation WHERE cx=? AND cz=?", cx, cz) > 0;
            camp = store.number("SELECT count(*) FROM campaign_camp WHERE cx=? AND cz=? AND intact=1", cx, cz) > 0;
        }
        if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_road'") != null) {
            String rg = store.value("SELECT grade FROM chunk_road WHERE cx=? AND cz=?", cx, cz);
            road = "PAVED".equals(rg) || "WATERWAY".equals(rg);
        }

        return new NestedChunkSample(title, root, depth, eastBorder, southBorder,
                hasManor, zocFort, inZocHalo, occupied, camp, road);
    }

    private String resolveRootPolity(String titleId) throws SQLException {
        if (titleId == null) return null;
        String nation = store.politics.nation(titleId);
        if (nation != null) return nation;
        return "crown";
    }

    public int computeFeudalDepth(String titleId) throws SQLException {
        if (titleId == null) return 0;
        int d = 0;
        String cur = store.title(titleId).parent();
        while (cur != null && d < 6) {
            d++;
            cur = store.title(cur).parent();
        }
        return d;
    }

    private static BorderKind classifyBorder(String tA, String rootA, String tB, String rootB) {
        if (Objects.equals(tA, tB)) return BorderKind.NONE;
        if (!Objects.equals(rootA, rootB)) return BorderKind.SOVEREIGN_OUTER;
        return BorderKind.SUBFIEF_NESTED;
    }

    private static Color shadeForSubFief(Color base, String titleId, int depth) {
        if (depth <= 0) return base;
        int delta = ((Math.floorMod(titleId.hashCode(), 5) - 2) * 10) + (depth % 2 == 1 ? 16 : -14);
        return new Color(
                Math.clamp(base.getRed() + delta, 35, 225),
                Math.clamp(base.getGreen() + delta, 35, 225),
                Math.clamp(base.getBlue() + delta, 35, 225));
    }

    private static Charters.Bounds extent(List<RealmStore.Land> lands) {
        int west = Integer.MAX_VALUE, north = Integer.MAX_VALUE, east = Integer.MIN_VALUE, south = Integer.MIN_VALUE;
        for (var l : lands) {
            west = Math.min(west, l.x()); east = Math.max(east, l.x());
            north = Math.min(north, l.z()); south = Math.max(south, l.z());
        }
        return new Charters.Bounds(west, north, east, south);
    }

    @EventHandler
    public void onHandheldMapInteract(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (p.getWorld() != realm.world || !realm.isAtlas(p.getInventory().getItemInMainHand())) return;
        Action act = e.getAction();
        if (act != Action.LEFT_CLICK_AIR && act != Action.RIGHT_CLICK_AIR
                && !(p.isSneaking() && act == Action.RIGHT_CLICK_BLOCK)) return;

        UUID id = p.getUniqueId();
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;

        if (act == Action.LEFT_CLICK_AIR) {
            e.setCancelled(true);
            MapLayer nextLayer = viewerLayers.getOrDefault(id, MapLayer.NESTED_FEUDAL).next();
            viewerLayers.put(id, nextLayer);
            drawn.remove(id);
            p.playSound(p.getLocation(), Sound.ITEM_BOOK_PAGE_TURN, 0.85f, 1.15f);
            try {
                p.sendActionBar(Component.text("舆图切换至【" + nextLayer.hudLabel + "】｜脚下："
                        + describeNestedChainAt(cx, cz), NamedTextColor.GOLD));
            } catch (SQLException ignored) { }
        } else if (p.isSneaking()) {
            e.setCancelled(true);
            int nextZoom = (viewerZoomIdx.getOrDefault(id, 0) + 1) % ZOOM_RADII.length;
            viewerZoomIdx.put(id, nextZoom);
            int rad = ZOOM_RADII[nextZoom];
            if (rad == 0) {
                lenses.remove(id);
            } else {
                int span = rad * 2 + 1;
                lenses.put(id, new Lens(new Charters.Bounds(cx - rad, cz - rad, cx + rad, cz + rad),
                        null, span + " x " + span + " 区块"));
            }
            drawn.remove(id);
            p.playSound(p.getLocation(), Sound.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, 0.8f, 1.1f);
            try {
                String zoomName = switch (nextZoom) {
                    case 0 -> "全域帝国总览";
                    case 1 -> "诸侯邦域层 (65x65)";
                    case 2 -> "次级封邑层 (25x25)";
                    default -> "庄园与要塞详图 (13x13)";
                };
                p.sendActionBar(Component.text("舆图缩放：【" + zoomName + "】｜嵌套辖属："
                        + describeNestedChainAt(cx, cz), NamedTextColor.AQUA));
            } catch (SQLException ignored) { }
        }
    }

    @Override
    public void render(MapView view, MapCanvas c, Player player) {
        UUID uuid = player.getUniqueId();
        if (Objects.equals(drawn.get(uuid), revision)) return;
        try {
            var lands = store.lands();
            var titles = store.titles();
            if (lands.isEmpty()) return;

            MapLayer layer = viewerLayers.getOrDefault(uuid, MapLayer.NESTED_FEUDAL);
            var lens = lenses.get(uuid);
            var area = lens == null ? extent(lands) : lens.area();
            int w = area.east() - area.west() + 1, h = area.south() - area.north() + 1;
            double scale = Math.min(116.0 / w, 72.0 / h);
            int left = (int) ((128 - w * scale) / 2), top = 20 + (int) ((72 - h * scale) / 2);

            for (int y = 0; y < 128; y++) for (int x = 0; x < 128; x++) c.setPixelColor(x, y, PAPER);
            c.drawText(6, 4, MapLegend.FONT, lens == null ? layer.canvasHeader : "地方勘界图");

            Map<String, Integer> key = new HashMap<>();
            for (int i = 0; i < titles.size(); i++) key.put(titles.get(i).id(), i);

            var rootColors = new HashMap<String, Color>();
            var titleDepths = new HashMap<String, Integer>();
            for (var t : titles) {
                String root = resolveRootPolity(t.id());
                Color base = PALETTE[key.getOrDefault(root, 0) % PALETTE.length];
                if (layer == MapLayer.IMPERIAL_MEMBERS_MARKETS) {
                    base = store.politics.imperial(t.id()) ? PALETTE[2] : new Color(155, 151, 126);
                }
                int depth = computeFeudalDepth(t.id());
                titleDepths.put(t.id(), depth);
                rootColors.put(t.id(), layer == MapLayer.NESTED_FEUDAL ? shadeForSubFief(base, t.id(), depth) : base);
            }

            Map<Long, String> landMap = new HashMap<>(lands.size() * 2);
            for (var l : lands) landMap.put(RealmStore.chunkKey(l.x(), l.z()), l.title());

            Set<Long> manorChunks = new HashSet<>();
            if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
                try (var q = store.sql("SELECT west,north,east,south FROM manor"); var r = q.executeQuery()) {
                    while (r.next()) {
                        for (int cx = r.getInt(1) >> 4; cx <= (r.getInt(3) >> 4); cx++) {
                            for (int cz = r.getInt(2) >> 4; cz <= (r.getInt(4) >> 4); cz++) {
                                manorChunks.add(RealmStore.chunkKey(cx, cz));
                            }
                        }
                    }
                }
            }

            Set<Long> zocForts = new HashSet<>(), zocHalos = new HashSet<>(), occupiedChunks = new HashSet<>(), campChunks = new HashSet<>(), roadChunks = new HashSet<>();
            if (layer == MapLayer.WAR_ZOC_LOGISTICS) {
                if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='campaign_war'") != null) {
                    CampaignWarfare cw = (realm != null && realm.campaigns != null) ? realm.campaigns : new CampaignWarfare(store, null);
                    for (var l : lands) {
                        if (!area.contains(l.x(), l.z())) continue;
                        if (cw.evaluateSectorDefense(l.x(), l.z()).projectsZoc()) {
                            zocForts.add(RealmStore.chunkKey(l.x(), l.z()));
                            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                                zocHalos.add(RealmStore.chunkKey(l.x() + dx, l.z() + dz));
                            }
                        }
                    }
                    try (var q = store.sql("SELECT cx,cz FROM campaign_occupation"); var r = q.executeQuery()) {
                        while (r.next()) occupiedChunks.add(RealmStore.chunkKey(r.getInt(1), r.getInt(2)));
                    }
                    try (var q = store.sql("SELECT cx,cz FROM campaign_camp WHERE intact=1"); var r = q.executeQuery()) {
                        while (r.next()) campChunks.add(RealmStore.chunkKey(r.getInt(1), r.getInt(2)));
                    }
                }
                if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_road'") != null) {
                    try (var q = store.sql("SELECT cx,cz,grade FROM chunk_road"); var r = q.executeQuery()) {
                        while (r.next()) {
                            String g = r.getString(3);
                            if ("PAVED".equals(g) || "WATERWAY".equals(g)) roadChunks.add(RealmStore.chunkKey(r.getInt(1), r.getInt(2)));
                        }
                    }
                }
            }

            Map<Long, Color> geologyColors = new HashMap<>();
            Set<Long> aqueductChunks = new HashSet<>();
            if (layer == MapLayer.GEOLOGY_DEVELOPMENT) {
                if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_geology'") != null) {
                    try (var q = store.sql("SELECT cx,cz,mineral_tier,soil_tier FROM chunk_geology WHERE prospected=1");
                         var r = q.executeQuery()) {
                        while (r.next()) {
                            var mt = GeologicalWorldGen.RichnessTier.valueOf(r.getString(3));
                            var st = GeologicalWorldGen.RichnessTier.valueOf(r.getString(4));
                            int bestOrd = Math.max(mt.ordinal(), st.ordinal());
                            Color col = switch (bestOrd) {
                                case 4 -> MOTHERLODE_GOLD;
                                case 3 -> ABUNDANT_EMERALD;
                                case 0 -> BARREN_ASH;
                                default -> new Color(188, 174, 134);
                            };
                            geologyColors.put(RealmStore.chunkKey(r.getInt(1), r.getInt(2)), col);
                        }
                    }
                }
                if (store.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_aqueduct'") != null) {
                    try (var q = store.sql("SELECT cx,cz FROM chunk_aqueduct"); var r = q.executeQuery()) {
                        while (r.next()) aqueductChunks.add(RealmStore.chunkKey(r.getInt(1), r.getInt(2)));
                    }
                }
            }

            // 0. If GEOLOGY_DEVELOPMENT layer, also draw prospected wilderness chunks outside existing borders!
            if (layer == MapLayer.GEOLOGY_DEVELOPMENT) {
                for (var entry : geologyColors.entrySet()) {
                    int gx = (int) (entry.getKey() >> 32);
                    int gz = (int) entry.getKey().longValue();
                    if (!area.contains(gx, gz)) continue;
                    int x0 = left + (int) ((gx - area.west()) * scale);
                    int y0 = top + (int) ((gz - area.north()) * scale);
                    int x1 = Math.max(x0 + 1, left + (int) ((gx - area.west() + 1) * scale));
                    int y1 = Math.max(y0 + 1, top + (int) ((gz - area.north() + 1) * scale));
                    for (int py = y0; py < y1; py++) {
                        for (int px = x0; px < x1; px++) setSafe(c, px, py, entry.getValue());
                    }
                }
            }

            // 1. Render Nested Territory Fills, Overlays, Outer Sovereign Borders & Stippled Sub-Fief Borders
            for (var l : lands) {
                if (!area.contains(l.x(), l.z())) continue;
                long ck = RealmStore.chunkKey(l.x(), l.z());
                int x0 = left + (int) ((l.x() - area.west()) * scale);
                int y0 = top + (int) ((l.z() - area.north()) * scale);
                int x1 = Math.max(x0 + 1, left + (int) ((l.x() - area.west() + 1) * scale));
                int y1 = Math.max(y0 + 1, top + (int) ((l.z() - area.north() + 1) * scale));

                Color fill = rootColors.getOrDefault(l.title(), PALETTE[0]);
                if (layer == MapLayer.GEOLOGY_DEVELOPMENT) {
                    fill = geologyColors.getOrDefault(ck, new Color(210, 196, 152));
                } else if (layer == MapLayer.WAR_ZOC_LOGISTICS && zocForts.contains(ck)) {
                    fill = ZOC_CRIMSON;
                } else if (layer == MapLayer.WAR_ZOC_LOGISTICS && zocHalos.contains(ck)) {
                    fill = new Color((fill.getRed() + ZOC_HALO.getRed()) / 2,
                            (fill.getGreen() + ZOC_HALO.getGreen()) / 2,
                            (fill.getBlue() + ZOC_HALO.getBlue()) / 2);
                }

                boolean isOcc = occupiedChunks.contains(ck);
                for (int py = y0; py < y1; py++) {
                    for (int px = x0; px < x1; px++) {
                        if (px < 0 || px >= 128 || py < 16 || py >= 96) continue;
                        if (isOcc && ((px + py) % 3 == 0)) {
                            c.setPixelColor(px, py, INK);
                        } else {
                            c.setPixelColor(px, py, fill);
                        }
                    }
                }

                if (roadChunks.contains(ck)) {
                    int mx = (x0 + x1) / 2, my = (y0 + y1) / 2;
                    setSafe(c, mx, my, ROAD_GOLD);
                }
                if (aqueductChunks.contains(ck)) {
                    int mx = (x0 + x1) / 2, my = (y0 + y1) / 2;
                    setSafe(c, mx, my, AQUEDUCT_CYAN);
                    setSafe(c, mx + 1, my, AQUEDUCT_CYAN);
                }

                if (scale >= 3.0 && manorChunks.contains(ck)) {
                    for (int px = x0 + 1; px < x1 - 1; px++) {
                        setSafe(c, px, y0 + 1, MANOR_FRAME);
                        setSafe(c, px, y1 - 2, MANOR_FRAME);
                    }
                }

                String rootHere = resolveRootPolity(l.title());
                drawEdgeBorder(c, l.title(), rootHere, landMap.get(RealmStore.chunkKey(l.x() + 1, l.z())), x1 - 1, y0, x1 - 1, y1 - 1);
                drawEdgeBorder(c, l.title(), rootHere, landMap.get(RealmStore.chunkKey(l.x() - 1, l.z())), x0, y0, x0, y1 - 1);
                drawEdgeBorder(c, l.title(), rootHere, landMap.get(RealmStore.chunkKey(l.x(), l.z() + 1)), x0, y1 - 1, x1 - 1, y1 - 1);
                drawEdgeBorder(c, l.title(), rootHere, landMap.get(RealmStore.chunkKey(l.x(), l.z() - 1)), x0, y0, x1 - 1, y0);

                if (campChunks.contains(ck)) {
                    int mx = (x0 + x1) / 2, my = (y0 + y1) / 2;
                    setSafe(c, mx, my, CAMP_ORANGE);
                    setSafe(c, mx - 1, my, CAMP_ORANGE); setSafe(c, mx + 1, my, CAMP_ORANGE);
                    setSafe(c, mx, my - 1, CAMP_ORANGE); setSafe(c, mx, my + 1, CAMP_ORANGE);
                }
            }

            for (int i = 0; i < titles.size(); i++) {
                var t = titles.get(i);
                if (!area.contains(t.x(), t.z()) || t.charter().equals("收益封契")) continue;
                int x = left + (int) ((t.x() - area.west() + 0.5) * scale);
                int y = top + (int) ((t.z() - area.north() + 0.5) * scale);
                int depth = titleDepths.getOrDefault(t.id(), 0);
                setSafe(c, x, y, INK);
                if (depth == 0) {
                    setSafe(c, x - 1, y, ROAD_GOLD); setSafe(c, x + 1, y, ROAD_GOLD);
                    setSafe(c, x, y - 1, ROAD_GOLD); setSafe(c, x, y + 1, ROAD_GOLD);
                }
                if (depth <= 1 || scale >= 3.0) {
                    c.drawText(Math.clamp(x + 1, 2, 112), Math.clamp(y - 10, 16, 86),
                            MinecraftFont.Font, Integer.toString(i + 1));
                }
            }

            if (lens != null && lens.selection() != null) {
                var b = lens.selection();
                int x0 = left + (int) ((b.west() - area.west()) * scale), x1 = left + (int) ((b.east() - area.west() + 1) * scale);
                int y0 = top + (int) ((b.north() - area.north()) * scale), y1 = top + (int) ((b.south() - area.north() + 1) * scale);
                for (int x = x0; x <= x1; x++) { setSafe(c, x, y0, INK); setSafe(c, x, y1, INK); }
                for (int y = y0; y <= y1; y++) { setSafe(c, x0, y, INK); setSafe(c, x1, y, INK); }
            }

            c.drawText(6, 98, MapLegend.FONT, lens == null && layer == MapLayer.NESTED_FEUDAL ? "1王城  2伯领" : "北上");
            c.drawText(6, 113, MapLegend.FONT, lens == null
                    ? (layer == MapLayer.IMPERIAL_MEMBERS_MARKETS ? "帝国疆域" : "3主教驻地")
                    : lens.caption());
            drawn.put(uuid, revision);
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void drawEdgeBorder(MapCanvas c, String hereTitle, String hereRoot, String neighborTitle,
                                int xStart, int yStart, int xEnd, int yEnd) throws SQLException {
        if (Objects.equals(hereTitle, neighborTitle)) return;
        String neighborRoot = resolveRootPolity(neighborTitle);
        boolean outer = !Objects.equals(hereRoot, neighborRoot);
        for (int y = yStart; y <= yEnd; y++) {
            for (int x = xStart; x <= xEnd; x++) {
                if (outer) {
                    setSafe(c, x, y, INK);
                } else if (((x + y) & 1) == 0) {
                    setSafe(c, x, y, SUBFIEF_CRIMSON);
                }
            }
        }
    }

    private static void setSafe(MapCanvas c, int x, int y, Color col) {
        if (x >= 0 && x < 128 && y >= 16 && y < 96) {
            c.setPixelColor(x, y, col);
        }
    }
}
