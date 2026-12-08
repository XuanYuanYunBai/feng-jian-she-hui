package social.feudal.realm;

import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.markers.*;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies real BlueMapAPI 2.8.2 MarkerSet/ShapeMarker/LineMarker/POIMarker generation
 * via BlueAtlas.publishToBlueMap(...) and exports real In-Game UI & BlueMap payloads
 * for screenshot verification.
 */
class LiveUiAndBlueMapProbeTest {
    @TempDir Path tmp;

    private static BlueMapMap mockBlueMap(Map<String, MarkerSet> holder) {
        return (BlueMapMap) Proxy.newProxyInstance(
                BlueMapMap.class.getClassLoader(),
                new Class<?>[]{BlueMapMap.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMarkerSets" -> holder;
                    case "getId" -> "world-hre-0190-3d";
                    case "getName" -> "神圣罗马帝国 · 河湾全域 3D";
                    default -> null;
                });
    }

    @Test
    void verifyBlueMapApiMarkersAndExportLiveUiPayloads() throws Exception {
        String captureEnv = System.getenv("FEUDAL_CAPTURE_DIR");
        Path capDir = (captureEnv != null && !captureEnv.isBlank()) ? Path.of(captureEnv) : tmp;
        Files.createDirectories(capDir);

        Path dbPath = capDir.resolve("live_empire.sqlite");
        if (!Files.exists(dbPath)) {
            dbPath = tmp.resolve("test_bluemap.sqlite");
            try (var init = new RealmStore(dbPath)) {
                init.initialize("w-test", 0, 0, "00000000-0000-0000-0000-000000000701");
            }
        }

        try (var s = new RealmStore(dbPath)) {
            var prox = new ProximityControl(s, null);
            var geo = new GeologicalWorldGen(s, null);
            var econ = new EconomicInfrastructure(s, null);
            var bur = new ImperialBureaucracy(s, null);
            var ecol = new ImperialEcologies(s, null);
            var res = new RegionalResourceOverhaul(s, null);
            new FlexibleStructures(s, null);
            var cw = new CampaignWarfare(s, null);
            var fc = new FeudalContracts(s, null);
            var logi = new BulkLogistics(s, null);

            prox.economy = econ;
            prox.bureaucracy = bur;
            prox.ecologies = ecol;
            prox.resources = res;
            prox.campaigns = cw;

            // Ensure rich flexible workshops, civic works, and feudal contracts exist in live DB
            if (s.number("SELECT count(*) FROM flexible_structure") == 0) {
                s.update("INSERT INTO flexible_structure(kind,owner,polity,x,y,z,cx,cz,tier) VALUES('STEEL_FOUNDRY','00000000-0000-0000-0000-000000000705','march',224,66,-12,14,-1,3)");
                s.update("INSERT INTO flexible_structure(kind,owner,polity,x,y,z,cx,cz,tier) VALUES('CAVALRY_STABLE','00000000-0000-0000-0000-000000000706','abbey',84,65,204,5,12,2)");
                s.update("INSERT INTO flexible_structure(kind,owner,polity,x,y,z,cx,cz,tier) VALUES('WAINWRIGHT_YARD','00000000-0000-0000-0000-000000000702','riverhome',-180,65,28,-12,1,2)");
            }
            if (s.number("SELECT count(*) FROM civic_work WHERE kind='MERCHANT_EXCHANGE'") == 0) {
                s.update("INSERT INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES('MERCHANT_EXCHANGE','hansaburg','00000000-0000-0000-0000-000000000707',-200,65,200,-13,13)");
                s.update("INSERT INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES('DEEPWATER_WHARF','hansaburg','00000000-0000-0000-0000-000000000707',-224,63,184,-14,12)");
                s.update("INSERT INTO civic_work(kind,polity,owner,x,y,z,cx,cz) VALUES('MUNICIPAL_GUILDHALL','crown','00000000-0000-0000-0000-000000000701',8,66,8,0,0)");
            }
            if (s.value("SELECT id FROM title WHERE id='eastbaron'") != null) {
                ecol.adoptEcology("00000000-0000-0000-0000-000000000707", "hansaburg", ImperialEcologies.Ecology.FREE_IMPERIAL_CITY);
                ecol.adoptEcology("00000000-0000-0000-0000-000000000706", "abbey", ImperialEcologies.Ecology.ECCLESIASTICAL_ABBEY);
                ecol.adoptEcology("00000000-0000-0000-0000-000000000705", "march", ImperialEcologies.Ecology.PRINCELY_MARCH);
                ecol.adoptEcology("00000000-0000-0000-0000-000000000702", "riverhome", ImperialEcologies.Ecology.PRINCELY_MARCH);
            }

            var routes = new LinkedHashMap<String, RealmService.PublicRoute>();
            routes.put("帝国东境铁马驿道", new RealmService.PublicRoute(false, List.of(
                    new social.feudal.transport.HaulNetwork.Point(-216, 65, 8),
                    new social.feudal.transport.HaulNetwork.Point(8, 65, 8),
                    new social.feudal.transport.HaulNetwork.Point(224, 65, 8)
            )));
            routes.put("汉萨河湾水运航线", new RealmService.PublicRoute(true, List.of(
                    new social.feudal.transport.HaulNetwork.Point(-224, 63, 184),
                    new social.feudal.transport.HaulNetwork.Point(-112, 63, 96),
                    new social.feudal.transport.HaulNetwork.Point(8, 63, 8)
            )));

            // 1. Build Snapshot & Publish directly to real BlueMapAPI 2.8.2 MarkerSet classes!
            var snap = BlueAtlas.buildSnapshot(s, prox, cw, econ, ecol, logi, routes, 19);
            assertEquals(17, snap.layers().size());
            assertTrue(snap.totalMarkers() >= 20, "Expected rich live markers, got " + snap.totalMarkers());

            var markerSets = new ConcurrentHashMap<String, MarkerSet>();
            BlueAtlas.publishToBlueMap(snap, List.of(mockBlueMap(markerSets)));
            assertEquals(17, markerSets.size());

            MarkerSet countrySet = markerSets.get("feudal-countries");
            assertNotNull(countrySet);
            assertFalse(countrySet.getMarkers().isEmpty());
            assertTrue(countrySet.getMarkers().values().iterator().next() instanceof ShapeMarker);

            // Export full BlueMap snapshot JSON for authentic WebUI rendering
            var bmJson = new StringBuilder(65536);
            bmJson.append("{\n  \"revision\": ").append(snap.revision())
                  .append(",\n  \"totalMarkers\": ").append(snap.totalMarkers())
                  .append(",\n  \"layers\": [\n");
            int lIdx = 0;
            for (var ld : snap.layers().values()) {
                if (lIdx++ > 0) bmJson.append(",\n");
                bmJson.append("    {\n")
                      .append("      \"key\": \"").append(esc(ld.key())).append("\",\n")
                      .append("      \"title\": \"").append(esc(ld.title())).append("\",\n")
                      .append("      \"defaultHidden\": ").append(ld.defaultHidden()).append(",\n")
                      .append("      \"count\": ").append(ld.totalMarkers()).append(",\n")
                      .append("      \"rects\": [");
                for (int i = 0; i < ld.rects().size(); i++) {
                    var r = ld.rects().get(i);
                    if (i > 0) bmJson.append(",");
                    bmJson.append(String.format(Locale.ROOT,
                            "{\"id\":\"%s\",\"label\":\"%s\",\"west\":%d,\"north\":%d,\"east\":%d,\"south\":%d,\"fillRgb\":%d,\"fillAlpha\":%.2f,\"lineRgb\":%d,\"lineWidth\":%d}",
                            esc(r.id()), esc(r.label()), r.west(), r.north(), r.east(), r.south(),
                            r.fillRgb(), r.fillAlpha(), r.lineRgb(), r.lineWidth()));
                }
                bmJson.append("],\n      \"lines\": [");
                for (int i = 0; i < ld.lines().size(); i++) {
                    var ln = ld.lines().get(i);
                    if (i > 0) bmJson.append(",");
                    bmJson.append("{\"id\":\"").append(esc(ln.id())).append("\",\"label\":\"").append(esc(ln.label()))
                          .append("\",\"lineRgb\":").append(ln.lineRgb()).append(",\"lineWidth\":").append(ln.lineWidth())
                          .append(",\"points\":[");
                    for (int p = 0; p < ln.points().size(); p++) {
                        double[] pt = ln.points().get(p);
                        if (p > 0) bmJson.append(",");
                        bmJson.append(String.format(Locale.ROOT, "[%.1f,%.1f,%.1f]", pt[0], pt[1], pt[2]));
                    }
                    bmJson.append("]}");
                }
                bmJson.append("],\n      \"pois\": [");
                for (int i = 0; i < ld.pois().size(); i++) {
                    var poi = ld.pois().get(i);
                    if (i > 0) bmJson.append(",");
                    bmJson.append(String.format(Locale.ROOT,
                            "{\"id\":\"%s\",\"label\":\"%s\",\"detail\":\"%s\",\"x\":%.1f,\"y\":%.1f,\"z\":%.1f,\"rgb\":%d}",
                            esc(poi.id()), esc(poi.label()), esc(poi.detailHtml()), poi.x(), poi.y(), poi.z(), poi.accentRgb()));
                }
                bmJson.append("]\n    }");
            }
            bmJson.append("\n  ]\n}\n");
            Files.writeString(capDir.resolve("live_bluemap_markers.json"), bmJson.toString(), StandardCharsets.UTF_8);

            // Export real In-Game UI Payloads (Weapons, Contract, Quotes, Steward Buttons)
            var uiJson = new StringBuilder(16384);
            uiJson.append("{\n  \"weapons\": [\n");
            var wSpecs = MedievalArmory.WeaponSpec.values();
            for (int i = 0; i < wSpecs.length; i++) {
                var w = wSpecs[i];
                if (i > 0) uiJson.append(",\n");
                uiJson.append(String.format(Locale.ROOT,
                        "    {\"id\":\"%s\",\"label\":\"%s\",\"mat\":\"%s\",\"ingots\":%d,\"reach\":%.1f,\"note\":\"%s\"}",
                        w.name(), esc(w.label), w.baseMaterial.name(), w.ironIngotsRequired, w.extraReach, esc(w.tacticalNote)));
            }
            uiJson.append("\n  ],\n  \"goodsQuotes\": [\n");
            var goods = RegionalResourceOverhaul.SpecialtyGood.values();
            for (int i = 0; i < goods.length; i++) {
                var g = goods[i];
                var q = res.discoverMarketQuote(g.label);
                if (i > 0) uiJson.append(",\n");
                uiJson.append(String.format(Locale.ROOT,
                        "    {\"name\":\"%s\",\"zone\":\"%s\",\"price\":%s,\"source\":\"%s\",\"summary\":\"%s\",\"devUse\":\"%s\",\"milUse\":\"%s\"}",
                        esc(g.label), esc(g.nativeZone.label),
                        q.silverPerUnit() == null ? "null" : String.format(Locale.ROOT, "%.2f", q.silverPerUnit()),
                        esc(q.mode().label), esc(q.summaryLine()), esc(g.devNote), esc(g.milNote)));
            }
            uiJson.append("\n  ]");
            if (s.value("SELECT id FROM title WHERE id='eastbaron'") != null) {
                var c = fc.contract("eastbaron");
                uiJson.append(",\n  \"sampleContract\": {")
                      .append("\"title\":\"东谷男爵领\",\"liege\":\"河湾公国\",")
                      .append("\"heerschild\":\"").append(esc(Charters.heerschildLabel("男爵"))).append("\",")
                      .append("\"tax\":\"").append(esc(c.tax().label)).append(" (").append(c.effectiveTaxPercent()).append("%)\",")
                      .append("\"levy\":\"").append(esc(c.levy().label)).append("\",")
                      .append("\"rights\":\"").append(esc(FeudalContracts.Right.formatMask(c.rights()))).append("\",")
                      .append("\"grievance\":").append(c.grievance())
                      .append("}");
            }
            uiJson.append("\n}\n");
            Files.writeString(capDir.resolve("live_ingame_ui.json"), uiJson.toString(), StandardCharsets.UTF_8);
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
