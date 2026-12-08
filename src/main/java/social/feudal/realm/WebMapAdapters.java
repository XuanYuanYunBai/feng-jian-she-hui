package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.*;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import static social.feudal.ui.Menus.*;

/**
 * Universal Multi-Plugin Real Web-Map Bridge:
 * Synchronizes BlueAtlas's 17 live HRE geopolitical, warfare, workshop, geology & market layers
 * seamlessly to BlueMap (via BlueAtlas), Dynmap (MarkerAPI), and Squaremap (LayerRegistry),
 * and provides an in-game Paper Dialog (/realm webmap) to inspect and force-sync map layers.
 */
public final class WebMapAdapters implements Runnable {
    private final RealmService realm;
    private int lastDynmapRevision = -1;
    private int lastSquaremapRevision = -1;
    private int lastMarkerTotal = 0;

    public WebMapAdapters(RealmService realm) {
        this.realm = realm;
    }

    public boolean isBlueMapLoaded() {
        return Bukkit.getPluginManager().getPlugin("BlueMap") != null;
    }

    public boolean isDynmapLoaded() {
        return Bukkit.getPluginManager().getPlugin("dynmap") != null;
    }

    public boolean isSquaremapLoaded() {
        return Bukkit.getPluginManager().getPlugin("squaremap") != null;
    }

    @Override
    public void run() {
        syncExternalMaps(false);
    }

    public BlueAtlas.WebMapSnapshot buildCurrentSnapshot() throws SQLException {
        var snap = BlueAtlas.buildSnapshot(
                realm.store, realm.proximity, realm.campaigns, realm.economy,
                realm.ecologies, realm.logistics, realm.publicRoutes, realm.mapRevision);
        lastMarkerTotal = snap.totalMarkers();
        return snap;
    }

    public int syncExternalMaps(boolean force) {
        int synced = 0;
        try {
            BlueAtlas.WebMapSnapshot snap = null;
            if (isBlueMapLoaded() && realm.blueAtlas != null) {
                if (force) realm.changed();
                realm.blueAtlas.run();
                snap = buildCurrentSnapshot();
                synced++;
            }
            if (isDynmapLoaded() && (force || lastDynmapRevision != realm.mapRevision)) {
                if (snap == null) snap = buildCurrentSnapshot();
                if (publishToDynmap(snap, realm.world)) {
                    lastDynmapRevision = realm.mapRevision;
                    synced++;
                }
            }
            if (isSquaremapLoaded() && (force || lastSquaremapRevision != realm.mapRevision)) {
                if (snap == null) snap = buildCurrentSnapshot();
                if (publishToSquaremap(snap, realm.world)) {
                    lastSquaremapRevision = realm.mapRevision;
                    synced++;
                }
            }
            if (snap == null) {
                buildCurrentSnapshot();
            }
        } catch (Exception e) {
            if (realm != null && realm.plugin != null) {
                realm.plugin.getLogger().log(Level.WARNING, "同步外部网页地图图层时发生异常", e);
            }
        }
        return synced;
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        if (a.length >= 2 && a[1].equalsIgnoreCase("sync")) {
            int count = syncExternalMaps(true);
            p.sendMessage("已重新构建 17 个封建政经与战区图层（共 " + lastMarkerTotal + " 枚空间图元），并推送到 "
                    + count + " 款已挂载的网页地图插件。");
        }
        openDialog(p);
    }

    public void openDialog(Player p) throws SQLException {
        var snap = buildCurrentSnapshot();
        var body = new ArrayList<DialogBody>();
        String bm = isBlueMapLoaded() ? "已挂载并实时同步 (3D WebGL)" : "未安装 (即插即用软依赖)";
        String dm = isDynmapLoaded() ? "已挂载并实时同步 (MarkerAPI)" : "未安装 (即插即用软依赖)";
        String sm = isSquaremapLoaded() ? "已挂载并实时同步 (LayerProvider)" : "未安装 (即插即用软依赖)";

        body.add(text("真实网页大地图三端适配状态：\n• BlueMap：" + bm + "\n• Dynmap：" + dm + "\n• Squaremap：" + sm));
        body.add(text("当前实时发布图层：" + snap.layers().size() + " 层　｜　活动空间矢量/POI 图元：" + snap.totalMarkers() + " 处（修订版 #" + snap.revision() + "）"));

        var summaryLines = new ArrayList<String>();
        for (var ld : snap.layers().values()) {
            if (ld.totalMarkers() > 0) {
                summaryLines.add(ld.title() + "（" + ld.totalMarkers() + "）");
            }
        }
        body.add(text("非空活跃图层明细：\n" + String.join("　｜　", summaryLines)));

        var buttons = new ArrayList<ActionButton>();
        buttons.add(command("立即强制刷新网页大地图", "realm webmap sync"));
        buttons.add(command("领取游戏内四层疆域图", "realm map"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "真实网页地图插件适配 · BlueMap / Dynmap / Squaremap", body, List.of(), buttons, 2);
    }

    /** Reflection-based zero-hard-dependency publisher for Dynmap MarkerAPI. */
    static boolean publishToDynmap(BlueAtlas.WebMapSnapshot snap, World world) {
        try {
            Plugin dyn = Bukkit.getPluginManager().getPlugin("dynmap");
            if (dyn == null || world == null) return false;
            Method getMarkerAPI = dyn.getClass().getMethod("getMarkerAPI");
            Object markerApi = getMarkerAPI.invoke(dyn);
            if (markerApi == null) return false;

            Class<?> apiCls = markerApi.getClass();
            Method getMarkerSet = apiCls.getMethod("getMarkerSet", String.class);
            Method createMarkerSet = apiCls.getMethod("createMarkerSet", String.class, String.class, Set.class, boolean.class);
            Method getMarkerIcon = apiCls.getMethod("getMarkerIcon", String.class);
            Object defaultIcon = getMarkerIcon.invoke(markerApi, "default");
            String worldName = world.getName();

            for (var ld : snap.layers().values()) {
                Object set = getMarkerSet.invoke(markerApi, ld.key());
                if (set != null) {
                    set.getClass().getMethod("deleteMarkerSet").invoke(set);
                }
                set = createMarkerSet.invoke(markerApi, ld.key(), ld.title(), null, false);
                if (set == null) continue;
                Class<?> setCls = set.getClass();
                setCls.getMethod("setHideByDefault", boolean.class).invoke(set, ld.defaultHidden());

                Method createArea = setCls.getMethod("createAreaMarker",
                        String.class, String.class, boolean.class, String.class, double[].class, double[].class, boolean.class);
                Method createLine = setCls.getMethod("createPolyLineMarker",
                        String.class, String.class, boolean.class, String.class, double[].class, double[].class, double[].class, boolean.class);
                Method createPoi = setCls.getMethod("createMarker",
                        String.class, String.class, boolean.class, String.class, double.class, double.class, double.class,
                        getMarkerIcon.getReturnType(), boolean.class);

                for (var r : ld.rects()) {
                    double[] xs = {r.west(), r.east(), r.east(), r.west()};
                    double[] zs = {r.north(), r.north(), r.south(), r.south()};
                    Object am = createArea.invoke(set, r.id(), r.detailHtml(), true, worldName, xs, zs, false);
                    if (am != null) {
                        am.getClass().getMethod("setFillStyle", double.class, int.class).invoke(am, (double) r.fillAlpha(), r.fillRgb());
                        am.getClass().getMethod("setLineStyle", int.class, double.class, int.class)
                                .invoke(am, Math.max(1, r.lineWidth()), r.lineWidth() > 0 ? 0.9 : 0.0, r.lineRgb());
                    }
                }
                for (var ln : ld.lines()) {
                    int n = ln.points().size();
                    double[] xs = new double[n], ys = new double[n], zs = new double[n];
                    for (int i = 0; i < n; i++) {
                        xs[i] = ln.points().get(i)[0];
                        ys[i] = ln.points().get(i)[1];
                        zs[i] = ln.points().get(i)[2];
                    }
                    Object pm = createLine.invoke(set, ln.id(), ln.label(), false, worldName, xs, ys, zs, false);
                    if (pm != null) {
                        pm.getClass().getMethod("setLineStyle", int.class, double.class, int.class)
                                .invoke(pm, ln.lineWidth(), 0.95, ln.lineRgb());
                    }
                }
                for (var p : ld.pois()) {
                    createPoi.invoke(set, p.id(), p.detailHtml(), true, worldName, p.x(), p.y(), p.z(), defaultIcon, false);
                }
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Reflection-based zero-hard-dependency publisher for Squaremap API. */
    static boolean publishToSquaremap(BlueAtlas.WebMapSnapshot snap, World world) {
        try {
            if (world == null) return false;
            Class<?> providerCls = Class.forName("xyz.jpenilla.squaremap.api.SquaremapProvider");
            Object api = providerCls.getMethod("get").invoke(null);
            Class<?> bukkitAdapter = Class.forName("xyz.jpenilla.squaremap.api.BukkitAdapter");
            Object worldId = bukkitAdapter.getMethod("worldIdentifier", World.class).invoke(null, world);
            Optional<?> optWorld = (Optional<?>) api.getClass().getMethod("getWorldIfEnabled", worldId.getClass()).invoke(api, worldId);
            if (optWorld.isEmpty()) return false;
            Object mapWorld = optWorld.get();
            Object registry = mapWorld.getClass().getMethod("layerRegistry").invoke(mapWorld);

            Class<?> keyCls = Class.forName("xyz.jpenilla.squaremap.api.Key");
            Method keyOf = keyCls.getMethod("of", String.class);
            Class<?> simpleLayerCls = Class.forName("xyz.jpenilla.squaremap.api.SimpleLayerProvider");
            Class<?> pointCls = Class.forName("xyz.jpenilla.squaremap.api.Point");
            Method pointOf = pointCls.getMethod("of", double.class, double.class);
            Class<?> markerCls = Class.forName("xyz.jpenilla.squaremap.api.marker.Marker");
            Method rectMethod = markerCls.getMethod("rectangle", pointCls, pointCls);

            for (var ld : snap.layers().values()) {
                Object key = keyOf.invoke(null, ld.key().replace('-', '_'));
                boolean has = (Boolean) registry.getClass().getMethod("hasEntry", keyCls).invoke(registry, key);
                if (has) registry.getClass().getMethod("unregister", keyCls).invoke(registry, key);

                Object builder = simpleLayerCls.getMethod("builder", String.class).invoke(null, ld.title());
                builder.getClass().getMethod("defaultHidden", boolean.class).invoke(builder, ld.defaultHidden());
                Object provider = builder.getClass().getMethod("build").invoke(builder);

                for (var r : ld.rects()) {
                    Object p1 = pointOf.invoke(null, (double) r.west(), (double) r.north());
                    Object p2 = pointOf.invoke(null, (double) r.east(), (double) r.south());
                    Object rect = rectMethod.invoke(null, p1, p2);
                    Object rKey = keyOf.invoke(null, ("r_" + r.id()).replaceAll("[^a-zA-Z0-9_]", "_"));
                    provider.getClass().getMethod("addMarker", keyCls, markerCls).invoke(provider, rKey, rect);
                }
                registry.getClass().getMethod("register", keyCls, Class.forName("xyz.jpenilla.squaremap.api.LayerProvider"))
                        .invoke(registry, key, provider);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }
}
