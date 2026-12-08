package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ImperialEcologiesTest {
    @TempDir Path tmp;
    static final String EMPEROR = "00000000-0000-0000-0000-000000000030";
    static final String BURGHER = "00000000-0000-0000-0000-000000000031";
    static final String KNIGHT = "00000000-0000-0000-0000-000000000032";
    static final String ABBOT = "主教座堂";
    static final String MARGRAVE = "东境伯家";

    @Test void fiveConstitutionalEcologiesShapeMarketsImmigrationVogteiKnightEscortsAndCommunePhalanxes() throws Exception {
        try (var s = new RealmStore(tmp.resolve("ecologies.sqlite"))) {
            s.initialize("world", 0, 0, EMPEROR);
            s.update("INSERT OR REPLACE INTO setting VALUES('season','1')");
            var charters = new Charters(s);
            var eco = new ImperialEcologies(s, null);
            var prox = new ProximityControl(s, null);
            prox.ecologies = eco;
            var fiscal = new FiscalLedger(s);
            fiscal.ecologies = eco;
            var retinues = new RetinueWarfare(s, null);
            var logistics = new BulkLogistics(s, null);

            // 1. Default HRE classifications: 'march' is Princely March, 'abbey' is Ecclesiastical Abbey
            assertEquals(ImperialEcologies.Ecology.PRINCELY_MARCH, eco.ecologyOf("march"));
            assertEquals(ImperialEcologies.Ecology.ECCLESIASTICAL_ABBEY, eco.ecologyOf("abbey"));

            // 2. Kirchenvogtei: Abbey appoints Secular March as Church Advocate -> March receives 20% tithe protection share!
            eco.appointChurchAdvocate(ABBOT, "abbey", "march");
            fiscal.begin(1);
            assertTrue(fiscal.legacy("march") >= 3);
            assertEquals(13, fiscal.account("glebe", 1).due());

            // 3. Free Imperial City: 'Stadtluft macht frei' seasonal burgher influx + Market Access +25% + council election
            charters.patent(EMPEROR, "crown", "自由市", "frankfurt", "法兰克福自由市", BURGHER,
                    new Charters.Bounds(-6, 0, -5, 1), "帝国自由市特许");
            assertEquals(ImperialEcologies.Ecology.FREE_IMPERIAL_CITY, eco.ecologyOf("frankfurt"));
            assertTrue(eco.forbidsFeudalHeavyCavalry("frankfurt"));
            assertTrue(prox.marketAccess(-6, 0) > prox.marketAccess(-8, -8));

            var reg = new SettlementRegister(s);
            s.update("CREATE TABLE IF NOT EXISTS asylum(manor TEXT PRIMARY KEY)");
            reg.estate(new SettlementRegister.Manor("city_ward", "市民街坊", BURGHER, -6 * 16 + 8, 64, 8,
                    FirstHolding.yard(-6 * 16 + 8, 8), 100, 0, true), 300);
            s.update("INSERT INTO asylum VALUES('city_ward')");
            eco.onSeasonAdvance(2);
            assertEquals(125, reg.manor("city_ward").residents());

            eco.electCorporateMagistrate(BURGHER, "frankfurt", KNIGHT);
            assertEquals(KNIGHT, s.title("frankfurt").seal());

            // 4. Imperial Knights (Reichsritterschaft): +3 personal retinue cap & Armed Escort Charter (-50% road danger)
            charters.patent(EMPEROR, "crown", "采邑骑士", "sickingen", "锡金根骑士堡", KNIGHT,
                    new Charters.Bounds(3, 3, 4, 4), "帝国自由骑士直属");
            eco.adoptEcology(KNIGHT, "sickingen", ImperialEcologies.Ecology.IMPERIAL_KNIGHTS);
            assertTrue(retinues.maxRetinueCap(KNIGHT) >= 9);

            int dangerBefore = logistics.chunkDanger(4, 4, social.feudal.transport.RoadSurface.EARTH);
            eco.issueKnightEscortCharter(KNIGHT, "sickingen", "莱茵商帮");
            int dangerAfter = logistics.chunkDanger(4, 4, social.feudal.transport.RoadSurface.EARTH);
            assertTrue(dangerAfter <= dangerBefore / 2 + 1);

            // 5. Free Peasant Commune (Eidgenossenschaft): +35% pasture cap, Banalité exemption & Pike/Halberd phalanx bonus
            charters.patent(EMPEROR, "crown", "自由公社", "schwyz", "施维茨山林公社", BURGHER,
                    new Charters.Bounds(-4, -6, -3, -5), "山林自由特许");
            assertEquals(ImperialEcologies.Ecology.PEASANT_COMMUNE, eco.ecologyOf("schwyz"));
            assertEquals(135, eco.pastureCapPercent("schwyz"));
            assertTrue(eco.exemptFromBanaliteLoss("schwyz"));
            assertEquals(1.25, eco.unitHpMultiplier("schwyz", RetinueWarfare.UnitClass.SPEARMAN), 0.001);
            assertEquals(1.20, eco.unitDamageMultiplier("schwyz", RetinueWarfare.UnitClass.LANDSKNECHT), 0.001);
        }
    }

    @Test void wahlkapitulationBindsElectedEmperorAndReichsachtLiftsLandfriedeAgainstSanctuaryBreakers() throws Exception {
        try (var s = new RealmStore(tmp.resolve("constitution.sqlite"))) {
            s.initialize("world", 0, 0, "npc-皇廷署理");
            new Succession(s, new Charters(s), new FiscalLedger(s));
            var eco = new ImperialEcologies(s, null);
            var contracts = new FeudalContracts(s, null);
            var prox = new ProximityControl(s, null);
            prox.ecologies = eco;

            // Candidate Duke pledges Wahlkapitulation (guarantees Elector coinage & caps Crown Authority below IV)
            String candidate = "00000000-0000-0000-0000-000000000099";
            s.titleRow("bohemia", "波希米亚领", "公爵", "crown", "旗章封契", candidate, -20, 0);
            s.politics.newNation("bohemia", true, false);
            eco.pledgeWahlkapitulation(candidate, "bohemia", true, true, "保障诸选侯铸币权，任内不推绝对王权");

            // Candidate wins Imperial Election -> Wahlkapitulation activates, conferring COINAGE to Electors ('march', 'abbey')!
            s.politics.requestElection("bohemia", candidate);
            assertEquals(candidate, s.title("crown").seal());
            assertTrue(contracts.contract("march").has(FeudalContracts.Right.COINAGE));

            // Emperor raises Crown Authority II -> III (allowed), then next season breaks oath by pushing IV -> +35 Tyranny!
            s.update("INSERT OR REPLACE INTO setting VALUES('season','1')");
            contracts.setCrownAuthority("crown", candidate, 3);
            assertEquals(0, contracts.tyranny("crown"));
            s.update("INSERT OR REPLACE INTO setting VALUES('season','2')");
            contracts.setCrownAuthority("crown", candidate, 4);
            assertTrue(contracts.tyranny("crown") >= 35);

            // Aggressive prince attacks Ecclesiastical Sanctuary ('abbey') -> Gottesfrieden inflicts +30 Tyranny -> Reichsacht!
            s.titleRow("raider", "劫掠领", "伯爵", "crown", "直属特许", KNIGHT, 25, 0);
            s.politics.newNation("raider", true, false);
            s.update("INSERT INTO land VALUES(25,0,'raider')");
            contracts.modifyContract("raider", candidate, 2, 2, FeudalContracts.Right.WAR_RIGHT.mask, false);

            int accessBefore = prox.marketAccess(25, 0);
            contracts.verifyWarPermission("raider", "abbey", KNIGHT);
            assertTrue(contracts.tyranny("raider") >= 30);
            contracts.addTyranny("raider", 15); // reaches 45 -> eligible for Reichsacht

            eco.declareReichsacht(candidate, "raider", "冒犯修院圣所破坏帝国和平");
            assertTrue(eco.isUnderReichsacht("raider"));
            assertTrue(prox.marketAccess(25, 0) <= Math.max(10, accessBefore - 20));
            // Under Crown Authority IV, another prince WITHOUT WAR_RIGHT can still lawfully march against a Reichsacht outlaw!
            assertDoesNotThrow(() -> contracts.verifyWarPermission("march", "raider", MARGRAVE));
        }
    }
}
