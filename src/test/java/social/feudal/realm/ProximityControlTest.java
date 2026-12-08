package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProximityControlTest {
    @TempDir Path tmp;

    @Test void pavedRoadsAndWaterwaysProjectControlFarBeyondWildernessAndBrokenRoadsPenalize() throws Exception {
        try (var s = new RealmStore(tmp.resolve("prox.sqlite"))) {
            s.initialize("world", 0, 0, "emp");
            var pc = new ProximityControl(s, null);

            // In unpaved wilderness, proximity decays by 12 per chunk: 6 chunks away -> 100 - 72 = 28
            assertEquals(100, pc.chunkProximity("crown", 0, 0));
            assertEquals(28, pc.chunkProximity("crown", 6, 0));

            // Laying a paved masonry highway (-3 per chunk) raises 6-chunk proximity from 28 to 82!
            for (int x = 1; x <= 7; x++) pc.recordRoadGrade(x, 0, ProximityControl.RoadGrade.PAVED);
            assertEquals(82, pc.chunkProximity("crown", 6, 0));
            assertEquals(79, pc.chunkControl("crown", 7, 0));

            // Registering an unmended road break on chunk (3,0) imposes a -15 bottleneck downstream!
            new MarketBids(s);
            var rw = new RoadWorkBook(s);
            rw.survey("crown", "east_highway", new social.feudal.transport.HaulNetwork.Point(3 * 16 + 4, 64, 4));
            assertEquals(67, pc.chunkProximity("crown", 6, 0));

            // Waterway projection (-2 per chunk) beats land road
            for (int z = 1; z <= 6; z++) pc.recordRoadGrade(0, z, ProximityControl.RoadGrade.WATERWAY);
            assertEquals(88, pc.chunkProximity("crown", 0, 6));
        }
    }

    @Test void roadControlElevatesDistantDepotFiscalQuotaAndBiomesDriveScarcityPremiums() throws Exception {
        try (var s = new RealmStore(tmp.resolve("market.sqlite"))) {
            s.initialize("world", 0, 0, "emp");
            var pc = new ProximityControl(s, null);
            var fiscal = new FiscalLedger(s);
            fiscal.proximity = pc;

            // Without roads, depot 'ford' at (7,0) has 0 automated quota; paving highway raises quota via Control!
            for (int x = 1; x <= 7; x++) pc.recordRoadGrade(x, 0, ProximityControl.RoadGrade.PAVED);
            fiscal.begin(1);
            assertTrue(fiscal.quota("ford", 1) >= 12);

            // Biome RGO identification & inter-regional scarcity pricing
            assertEquals(ProximityControl.Zone.COAST_MARSH, ProximityControl.Zone.fromBiomeKey("mangrove_swamp"));
            assertEquals(ProximityControl.Zone.HIGHLAND_MOUNTAIN, ProximityControl.Zone.fromBiomeKey("jagged_peaks"));
            assertEquals(ProximityControl.Zone.RIVER_PLAINS, ProximityControl.Zone.fromBiomeKey("sunflower_plains"));

            pc.setZoneForChunk(0, 0, ProximityControl.Zone.COAST_MARSH);
            pc.setZoneForChunk(6, 0, ProximityControl.Zone.HIGHLAND_MOUNTAIN);
            int saltAtCoast = pc.recommendedPricePercent("官盐", 0, 0);
            int saltInMountains = pc.recommendedPricePercent("官盐", 6, 0);
            assertTrue(saltAtCoast <= 85);
            assertTrue(saltInMountains >= 170);

            int ironInMountains = pc.recommendedPricePercent("铁锭", 6, 0);
            int ironAtCoast = pc.recommendedPricePercent("铁锭", 0, 0);
            assertTrue(ironAtCoast > ironInMountains + 40);
        }
    }
}
