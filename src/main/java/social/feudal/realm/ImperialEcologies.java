package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Constitutional & Socio-Economic Ecologies within the Holy Roman Empire (神圣罗马帝国五大宪制社会生态):
 * 1. PRINCELY_MARCH (世俗诸侯与边疆藩侯领): Heavy lancer knights (-25% upkeep, +12% shock), castle fortification +20% HP, Ostsiedlung frontier growth.
 * 2. FREE_IMPERIAL_CITY (帝国自由市与商业同盟): Elected City Council/Bürgermeister, "Stadtluft macht frei" (+25 seasonal burgher immigration),
 *    Staple Right (强制转运过境商税), +25% Market Access, Crossbow militia (-30% cost, +15% dmg), bars feudal Lancer Knights.
 * 3. ECCLESIASTICAL_ABBEY (教会诸侯与帝国修道院): Chapter election + Scepter Investiture, Monastic Infirmary (-50% famine mortality, 0% pantry decay),
 *    Sanctuary Gottesfrieden (attackers suffer 2x Tyranny + Reichsacht eligibility), Kirchenvogtei (世俗护教官协定 20% tithe share).
 * 4. IMPERIAL_KNIGHTS (帝国自由骑士团): Compact immediate castle fiefs (<= 16 chunks), +3 personal elite retinue cap,
 *    Armed Caravan Escort Charters (武装护商镖契 Geleit: -50% road bandit danger), Ganerbschaft co-castle defense pacts.
 * 5. PEASANT_COMMUNE (林区自由农公社与誓约同盟): Landsgemeinde open-air election, Communal Allmende (+35% pasture cap, 0% Banalité workshop loss),
 *    Alpine Pike & Halberd Phalanx (+25% HP & +20% tactical combat damage for Spearmen & Landsknechts).
 * Plus HRE Top-Level Constitutional Law:
 * - Electoral Capitulations (选举敕约 Wahlkapitulation) binding newly elected Emperors.
 * - Imperial Ban & Execution (帝国禁令与征讨令 Reichsacht & Reichsexekution).
 */
public final class ImperialEcologies {
    public enum Ecology {
        PRINCELY_MARCH("世俗诸侯与边侯领", "Fürstentum & Markgrafschaft",
                "重装骑枪骑士补给 -25%、冲锋 +12%；城门工事耐久 +20%；开放东向招垦（Ostsiedlung）时庄民自然增长 +15%"),
        FREE_IMPERIAL_CITY("帝国自由市", "Freie und Reichsstadt",
                "市议会推举市长；「城市的空气使人自由」开放收容庄每季引流 +25 自由市民；市场准入 +25% 与强制转运税；重弩手成本 -30%（不募封建重骑）"),
        ECCLESIASTICAL_ABBEY("教会诸侯与修院领", "Hochstift & Reichsabtei",
                "教士团推举与权杖授职；修院医庐饥荒死亡减半且厅仓免潮损；享圣所庇护（违令侵攻受双倍暴政与帝国禁令）；可缔结世俗护教官（Kirchenvogtei）"),
        IMPERIAL_KNIGHTS("帝国自由骑士团", "Reichsritterschaft",
                "紧凑直属堡寨（≤16 区块）个人精锐随从上限 +3；可签发武装护商镖契（Geleit，辖境盗匪险度 -50%）；可结共管城堡同盟（Ganerbschaft）"),
        PEASANT_COMMUNE("林区自由农公社", "Freie Bauerngemeinde",
                "露天州民大会公选首领；公地草场（Allmende）畜牧承载 +35% 且免除庄园磨坊铁匠盘剥；长矛兵与剑戟兵生命 +25%、战力 +20%");

        public final String label;
        public final String germanTerm;
        public final String summary;

        Ecology(String label, String germanTerm, String summary) {
            this.label = label;
            this.germanTerm = germanTerm;
            this.summary = summary;
        }

        public static Ecology parse(String raw) {
            for (var e : values()) {
                if (e.name().equalsIgnoreCase(raw) || e.label.equals(raw)) return e;
            }
            throw new IllegalArgumentException("未知帝国生态体制：" + raw);
        }
    }

    public record Capitulation(String candidatePolity, boolean guaranteeElectorCoinage, boolean capCrownAuthority, String oath) {}
    public record ImperialBan(String targetPolity, String reason, int issuedSeason) {}

    private final RealmStore s;
    private final RealmService realm;

    public ImperialEcologies(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        s.update("""
            CREATE TABLE IF NOT EXISTS polity_ecology(
              polity TEXT PRIMARY KEY REFERENCES title(id),
              ecology TEXT NOT NULL,
              adopted_season INTEGER NOT NULL DEFAULT 0)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS church_vogtei(
              abbey_polity TEXT PRIMARY KEY REFERENCES title(id),
              vogt_polity TEXT NOT NULL REFERENCES title(id),
              tithe_share_pct INTEGER NOT NULL DEFAULT 20,
              season INTEGER NOT NULL)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS knight_escort_charter(
              knight_polity TEXT PRIMARY KEY REFERENCES title(id),
              beneficiary TEXT NOT NULL,
              until_season INTEGER NOT NULL)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS ganerbschaft_pact(
              knight_a TEXT NOT NULL REFERENCES title(id),
              knight_b TEXT NOT NULL REFERENCES title(id),
              season INTEGER NOT NULL,
              PRIMARY KEY(knight_a, knight_b))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS wahlkapitulation(
              candidate_polity TEXT PRIMARY KEY REFERENCES title(id),
              guarantee_coinage INTEGER NOT NULL DEFAULT 1,
              cap_crown_authority INTEGER NOT NULL DEFAULT 1,
              oath TEXT NOT NULL)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS active_wahlkapitulation(
              emperor_actor TEXT PRIMARY KEY,
              guarantee_coinage INTEGER NOT NULL,
              cap_crown_authority INTEGER NOT NULL,
              oath TEXT NOT NULL)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS reichsacht_ban(
              target_polity TEXT PRIMARY KEY REFERENCES title(id),
              reason TEXT NOT NULL,
              issued_season INTEGER NOT NULL)""");
    }

    private int currentSeason() throws SQLException {
        return s.number("SELECT v FROM setting WHERE k='season'");
    }

    // ==================== 1. Polity Ecology Classification & Evolution ====================

    public Ecology ecologyOf(String titleOrPolity) throws SQLException {
        if (titleOrPolity == null) return Ecology.PRINCELY_MARCH;
        String saved = s.value("SELECT ecology FROM polity_ecology WHERE polity=?", titleOrPolity);
        if (saved != null) return Ecology.valueOf(saved);

        String nation = s.politics.nation(titleOrPolity);
        if (nation != null && !nation.equals(titleOrPolity)) {
            String nationSaved = s.value("SELECT ecology FROM polity_ecology WHERE polity=?", nation);
            if (nationSaved != null) return Ecology.valueOf(nationSaved);
        }

        var t = s.title(titleOrPolity);
        return inferDefaultEcology(t);
    }

    public static Ecology inferDefaultEcology(RealmStore.Title t) {
        if (Charters.isEcclesiasticalRank(t.rank()) || "abbey".equals(t.id())) return Ecology.ECCLESIASTICAL_ABBEY;
        if ("自由市".equals(t.rank()) || "城市".equals(t.rank())) return Ecology.FREE_IMPERIAL_CITY;
        if ("自由公社".equals(t.rank())) return Ecology.PEASANT_COMMUNE;
        if ("采邑骑士".equals(t.rank())) return Ecology.IMPERIAL_KNIGHTS;
        return Ecology.PRINCELY_MARCH;
    }

    /** Adopts or reforms a polity's constitutional ecology once structural prerequisites are satisfied. */
    public void adoptEcology(String actor, String polity, Ecology target) throws SQLException {
        s.atomic(() -> {
            var t = new Charters(s).acts(polity, actor);
            require(!"crown".equals(polity), "皇室直领代表帝国至尊王权，不改组为地方城市或公社体制");
            int chunks = s.number("SELECT count(*) FROM land WHERE title=?", polity);
            switch (target) {
                case FREE_IMPERIAL_CITY -> {
                    boolean hasCharterRank = Set.of("自由市", "城市").contains(t.rank());
                    boolean hasMarket = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='stall'") != null
                            && s.number("SELECT count(*) FROM stall st JOIN land l ON l.x=(st.x>>4) AND l.z=(st.z>>4) WHERE l.title=?", polity) > 0;
                    require(hasCharterRank || hasMarket, "改组为【帝国自由市】须持有城市直属特许，或已在辖区内建成登记商站市集");
                }
                case IMPERIAL_KNIGHTS -> require(chunks <= 16, "【帝国自由骑士团】限紧凑堡寨采邑（辖地不超过 16 区块，当前 " + chunks + "）");
                case ECCLESIASTICAL_ABBEY -> require(Charters.isEcclesiasticalRank(t.rank()) || chunks <= 64,
                        "【教会诸侯/修院领】辖境不宜逾越教区规制");
                case PEASANT_COMMUNE -> require(Charters.heerschild(t.rank()) >= 4,
                        "第一至第三军盾高级诸侯不可自行退化为自由农公社");
                case PRINCELY_MARCH -> { }
            }
            s.update("INSERT OR REPLACE INTO polity_ecology VALUES(?,?,?)", polity, target.name(), currentSeason());
            s.politics.log(s.politics.imperial(polity) ? Politics.EMPIRE : null, polity,
                    "确立宪制社会生态：【" + target.label + "（" + target.germanTerm + "）】");
            return null;
        });
    }

    // ==================== 2. Ecology-Specific Institutions & Mechanics ====================

    /** Republican / Communal / Chapter non-dynastic election when a Free City, Commune, or Abbey selects a magistrate! */
    public void electCorporateMagistrate(String voterActor, String polity, String candidateActor) throws SQLException {
        Ecology eco = ecologyOf(polity);
        require(Set.of(Ecology.FREE_IMPERIAL_CITY, Ecology.PEASANT_COMMUNE, Ecology.ECCLESIASTICAL_ABBEY).contains(eco),
                "仅帝国自由市（市议会）、自由农公社（州民大会）与教会修院（教士团）实行团体法人推举制");
        var t = s.title(polity);
        boolean eligibleVoter = voterActor.equals(t.seal()) || Succession.VACANT.equals(t.seal());
        if (!eligibleVoter && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
            eligibleVoter = s.number("""
                SELECT count(*) FROM manor m JOIN land l ON l.x=(m.x>>4) AND l.z=(m.z>>4)
                WHERE l.title=? AND m.owner=?""", polity, voterActor) > 0;
        }
        require(eligibleVoter, "须为本邦现任执政或境内落籍庄主/市民代表方可参与推举");
        String officeTitle = switch (eco) {
            case FREE_IMPERIAL_CITY -> "市议会推举新任市长（Bürgermeister）";
            case PEASANT_COMMUNE -> "露天州民大会公选新任盟长（Landammann）";
            default -> "座堂教士团推举新任修院亲王（Domkapitel）";
        };
        s.update("UPDATE title SET lawful=?,seal=? WHERE id=?", candidateActor, candidateActor, polity);
        s.update("INSERT INTO instrument(title,period,event) VALUES(?,COALESCE((SELECT v FROM setting WHERE k='period'),1),?)",
                polity, officeTitle);
    }

    /** Kirchenvogtei (教会护教官协定): Ecclesiastical polity appoints a secular lord as armed Advocate sharing 20% tithe! */
    public void appointChurchAdvocate(String abbotActor, String abbeyPolity, String secularVogtPolity) throws SQLException {
        require(!abbeyPolity.equals(secularVogtPolity), "护教官须聘任另一世俗领邦");
        new Charters(s).acts(abbeyPolity, abbotActor);
        require(ecologyOf(abbeyPolity) == Ecology.ECCLESIASTICAL_ABBEY, "仅教会诸侯或修院领可设立护教官（Kirchenvogtei）");
        require(ecologyOf(secularVogtPolity) != Ecology.ECCLESIASTICAL_ABBEY, "护教官须由世俗武装领主担任");
        s.update("INSERT OR REPLACE INTO church_vogtei VALUES(?,?,20,?)", abbeyPolity, secularVogtPolity, currentSeason());
        s.politics.log(null, abbeyPolity, "聘任【" + s.title(secularVogtPolity).name() + "】为本院世俗护教官（Vogt，分润 20% 税粮）");
    }

    public String churchAdvocateOf(String abbeyPolity) throws SQLException {
        return s.value("SELECT vogt_polity FROM church_vogtei WHERE abbey_polity=?", abbeyPolity);
    }

    /** Reichsritterschaft Armed Escort Charter (武装护商镖契 Geleitsrecht): cuts road bandit danger by -50% for 2 seasons! */
    public void issueKnightEscortCharter(String knightActor, String knightPolity, String beneficiary) throws SQLException {
        new Charters(s).acts(knightPolity, knightActor);
        require(ecologyOf(knightPolity) == Ecology.IMPERIAL_KNIGHTS, "仅【帝国自由骑士团】享有古式护路镖契特权（Geleitsrecht）");
        int until = currentSeason() + 2;
        s.update("INSERT OR REPLACE INTO knight_escort_charter VALUES(?,?,?)", knightPolity, beneficiary, until);
        s.politics.log(null, knightPolity, "向【" + beneficiary + "】签发两季武装护商镖契（沿途盗匪险度减半）");
    }

    public boolean hasActiveKnightEscortNear(int cx, int cz) throws SQLException {
        int season = currentSeason();
        try (var q = s.sql("""
            SELECT t.x,t.z FROM knight_escort_charter k
            JOIN title t ON t.id=k.knight_polity
            WHERE k.until_season>=?""", season); var r = q.executeQuery()) {
            while (r.next()) {
                if (Math.abs(r.getInt(1) - cx) + Math.abs(r.getInt(2) - cz) <= 24) return true;
            }
        }
        return false;
    }

    /** Ganerbschaft (共管城堡同盟): two Imperial Knight estates pledge mutual fortress garrison & muster support! */
    public void pledgeGanerbschaft(String actorA, String knightA, String knightB) throws SQLException {
        require(!knightA.equals(knightB), "共管城堡同盟须联结两处不同骑士采邑");
        new Charters(s).acts(knightA, actorA);
        require(ecologyOf(knightA) == Ecology.IMPERIAL_KNIGHTS && ecologyOf(knightB) == Ecology.IMPERIAL_KNIGHTS,
                "共管城堡同盟（Ganerbschaft）限于帝国自由骑士采邑之间缔结");
        String first = knightA.compareTo(knightB) < 0 ? knightA : knightB;
        String second = knightA.compareTo(knightB) < 0 ? knightB : knightA;
        s.update("INSERT OR REPLACE INTO ganerbschaft_pact VALUES(?,?,?)", first, second, currentSeason());
    }

    public int ganerbschaftAllyCount(String knightPolity) throws SQLException {
        return s.number("SELECT count(*) FROM ganerbschaft_pact WHERE knight_a=? OR knight_b=?", knightPolity, knightPolity);
    }

    // ==================== 3. Cross-System Mechanical Modifiers ====================

    public int marketAccessModifier(String titleId) throws SQLException {
        if (titleId == null) return 0;
        String polity = s.politics.nation(titleId) == null ? titleId : s.politics.nation(titleId);
        int mod = 0;
        if (ecologyOf(polity) == Ecology.FREE_IMPERIAL_CITY) mod += 25;
        if (isUnderReichsacht(polity)) mod -= 40;
        return mod;
    }

    public int extraKnightRetinueCap(String actor) throws SQLException {
        for (var t : s.titles()) {
            if (actor.equals(t.seal()) && ecologyOf(t.id()) == Ecology.IMPERIAL_KNIGHTS) {
                return 3 + Math.min(2, ganerbschaftAllyCount(t.id()));
            }
        }
        return 0;
    }

    public boolean forbidsFeudalHeavyCavalry(String polity) throws SQLException {
        return polity != null && ecologyOf(polity) == Ecology.FREE_IMPERIAL_CITY;
    }

    public double unitHpMultiplier(String polity, RetinueWarfare.UnitClass unit) throws SQLException {
        if (polity == null) return 1.0;
        Ecology eco = ecologyOf(polity);
        if (eco == Ecology.PEASANT_COMMUNE && (unit == RetinueWarfare.UnitClass.SPEARMAN
                || unit == RetinueWarfare.UnitClass.LANDSKNECHT || unit == RetinueWarfare.UnitClass.PAVISE_HALBERDIER)) {
            return 1.25;
        }
        if (eco == Ecology.ECCLESIASTICAL_ABBEY && unit == RetinueWarfare.UnitClass.FIELD_MEDIC) {
            return 1.20;
        }
        if (eco == Ecology.PRINCELY_MARCH && (unit == RetinueWarfare.UnitClass.MOUNTED_KNIGHT || unit == RetinueWarfare.UnitClass.MOUNTED_ARBALESTER)) {
            return 1.12;
        }
        return 1.0;
    }

    public double unitDamageMultiplier(String polity, RetinueWarfare.UnitClass unit) throws SQLException {
        if (polity == null) return 1.0;
        Ecology eco = ecologyOf(polity);
        if (eco == Ecology.PEASANT_COMMUNE && (unit == RetinueWarfare.UnitClass.SPEARMAN || unit == RetinueWarfare.UnitClass.LANDSKNECHT)) {
            return 1.20;
        }
        if (eco == Ecology.FREE_IMPERIAL_CITY && (unit == RetinueWarfare.UnitClass.CROSSBOWMAN
                || unit == RetinueWarfare.UnitClass.HANDGONNER || unit == RetinueWarfare.UnitClass.PAVISE_HALBERDIER)) {
            return 1.15;
        }
        if (eco == Ecology.PRINCELY_MARCH && (unit == RetinueWarfare.UnitClass.MOUNTED_KNIGHT || unit == RetinueWarfare.UnitClass.MOUNTED_ARBALESTER)) {
            return 1.12;
        }
        return 1.0;
    }

    public int pastureCapPercent(String titleId) throws SQLException {
        return titleId != null && ecologyOf(titleId) == Ecology.PEASANT_COMMUNE ? 135 : 100;
    }

    public boolean exemptFromBanaliteLoss(String titleId) throws SQLException {
        return titleId != null && ecologyOf(titleId) == Ecology.PEASANT_COMMUNE;
    }

    /** Seasonal "Stadtluft macht frei" Free City immigration & Ostsiedlung frontier settler bonus! */
    public void onSeasonAdvance(int newSeason) throws SQLException {
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") == null) return;
        boolean hasAsylum = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='asylum'") != null;
        try (var q = s.sql("SELECT id,x,z,residents,housing FROM manor"); var r = q.executeQuery()) {
            while (r.next()) {
                String mid = r.getString(1);
                String ownerTitle = s.owner(r.getInt(2) >> 4, r.getInt(3) >> 4);
                if (ownerTitle == null) continue;
                int res = r.getInt(4), cap = r.getInt(5);
                if (res >= cap) continue;
                Ecology eco = ecologyOf(ownerTitle);
                if (eco == Ecology.FREE_IMPERIAL_CITY && hasAsylum
                        && s.number("SELECT count(*) FROM asylum WHERE manor=?", mid) > 0) {
                    int influx = Math.min(25, cap - res);
                    if (influx > 0) s.update("UPDATE manor SET residents=residents+? WHERE id=?", influx, mid);
                }
            }
        }
    }

    // ==================== 4. Wahlkapitulation (选举敕约) & Reichsacht (帝国禁令) ====================

    public void pledgeWahlkapitulation(String candidateActor, String candidatePolity,
                                       boolean guaranteeCoinage, boolean capCrownAuthority, String oath) throws SQLException {
        Politics.wording(oath, 120);
        new Charters(s).acts(candidatePolity, candidateActor);
        require(s.politics.member(Politics.EMPIRE, candidatePolity), "仅帝国成员邦君主可呈递《选帝敕约》");
        s.update("INSERT OR REPLACE INTO wahlkapitulation VALUES(?,?,?,?)",
                candidatePolity, guaranteeCoinage ? 1 : 0, capCrownAuthority ? 1 : 0, oath);
        s.politics.log(Politics.EMPIRE, candidatePolity, "呈递《选举敕约（Wahlkapitulation）》：" + oath);
    }

    /** Called when an Imperial candidate is elected Emperor, binding their Wahlkapitulation promises into law! */
    public void activateWahlkapitulationOnElection(String electedPolity, String emperorActor) throws SQLException {
        try (var q = s.sql("SELECT guarantee_coinage,cap_crown_authority,oath FROM wahlkapitulation WHERE candidate_polity=?", electedPolity);
             var r = q.executeQuery()) {
            if (!r.next()) return;
            boolean coinage = r.getInt(1) == 1;
            boolean capCrown = r.getInt(2) == 1;
            String oath = r.getString(3);
            s.update("INSERT OR REPLACE INTO active_wahlkapitulation VALUES(?,?,?,?)",
                    emperorActor, coinage ? 1 : 0, capCrown ? 1 : 0, oath);
            if (coinage && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feudal_contract'") != null) {
                try (var eq = s.sql("SELECT nation FROM member WHERE org=? AND elector=1", Politics.EMPIRE);
                     var er = eq.executeQuery()) {
                    while (er.next()) {
                        String elector = er.getString(1);
                        if (s.title(elector).parent() != null) {
                            s.update("INSERT OR IGNORE INTO feudal_contract(fief,tax_tier,levy_tier,rights) VALUES(?,2,2,0)", elector);
                            s.update("UPDATE feudal_contract SET rights = (rights | ?) WHERE fief=?",
                                    FeudalContracts.Right.COINAGE.mask, elector);
                        }
                    }
                }
            }
            s.politics.log(Politics.EMPIRE, electedPolity, "新皇即位，《选举敕约》自动生效" + (coinage ? "（诸选侯获颁铸币特权 Münzregal）" : ""));
        }
    }

    /** Checks if the reigning Emperor broke a sworn Wahlkapitulation by pushing Absolute Crown Authority (IV). */
    public void checkCapitulationBreach(String emperorActor, int targetCrownLevel) throws SQLException {
        if (targetCrownLevel < 4) return;
        int capped = s.number("SELECT cap_crown_authority FROM active_wahlkapitulation WHERE emperor_actor=?", emperorActor);
        if (capped != 1) return;
        if (realm != null && realm.contracts != null) {
            realm.contracts.addTyranny("crown", 35);
            try (var q = s.sql("SELECT t.seal FROM member m JOIN title t ON t.id=m.nation WHERE m.org=? AND m.elector=1", Politics.EMPIRE);
                 var r = q.executeQuery()) {
                while (r.next()) {
                    String electorSeal = r.getString(1);
                    if (!emperorActor.equals(electorSeal)) {
                        realm.contracts.grantHook(electorSeal, emperorActor, true, "违背《选举敕约》强行颁布绝对王权");
                    }
                }
            }
        } else if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='ruler_tyranny'") != null) {
            int cur = s.number("SELECT tyranny FROM ruler_tyranny WHERE polity='crown'");
            s.update("INSERT OR REPLACE INTO ruler_tyranny VALUES('crown',?)", Math.min(200, cur + 35));
        }
    }

    /** Declares Imperial Ban (帝国禁令 Reichsacht) against a grave peace-breaker or rebel inside the Empire. */
    public void declareReichsacht(String emperorActor, String targetPolity, String reason) throws SQLException {
        Politics.wording(reason, 120);
        new Charters(s).acts("crown", emperorActor);
        require(!"crown".equals(targetPolity) && s.politics.imperial(targetPolity), "帝国禁令（Reichsacht）仅适用于帝国境内违令邦领");
        int targetTyranny = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='ruler_tyranny'") == null ? 0
                : s.number("SELECT tyranny FROM ruler_tyranny WHERE polity=?", targetPolity);
        boolean inRebellion = "叛乱".equals(s.value("SELECT state FROM fief_term WHERE title=?", targetPolity));
        require(targetTyranny >= 40 || inRebellion, "颁布帝国禁令须目标领主暴政达 40（如侵攻教会圣所、撕毁和平令）或公然拒还叛乱");
        s.update("INSERT OR REPLACE INTO reichsacht_ban VALUES(?,?,?)", targetPolity, reason, currentSeason());
        s.politics.log(Politics.EMPIRE, targetPolity, "皇帝颁布《帝国禁令（Reichsacht）》：" + reason + "（市场准入 -40%，诸邦可合法征讨）");
    }

    public void liftReichsacht(String emperorActor, String targetPolity) throws SQLException {
        new Charters(s).acts("crown", emperorActor);
        require(s.update("DELETE FROM reichsacht_ban WHERE target_polity=?", targetPolity) == 1, "该领邦当前未受帝国禁令");
        s.politics.log(Politics.EMPIRE, targetPolity, "帝国解除对【" + s.title(targetPolity).name() + "】之禁令");
    }

    public boolean isUnderReichsacht(String polity) throws SQLException {
        return polity != null && s.number("SELECT count(*) FROM reichsacht_ban WHERE target_polity=?", polity) > 0;
    }

    /** Records unlawful aggression against an Ecclesiastical Sanctuary (Gottesfrieden violation -> +30 double Tyranny!). */
    public void checkSanctuaryViolation(String attackerPolity, String defenderPolity) throws SQLException {
        if (attackerPolity == null || defenderPolity == null) return;
        if (ecologyOf(defenderPolity) != Ecology.ECCLESIASTICAL_ABBEY) return;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='ruler_tyranny'") != null) {
            int cur = s.number("SELECT tyranny FROM ruler_tyranny WHERE polity=?", attackerPolity);
            s.update("INSERT OR REPLACE INTO ruler_tyranny VALUES(?,?)", attackerPolity, Math.min(200, cur + 30));
        }
        s.politics.log(Politics.EMPIRE, attackerPolity,
                "违背《上帝和平令（Gottesfrieden）》兴兵侵扰教会圣所【" + s.title(defenderPolity).name() + "】，暴政激增 +30！");
    }

    // ==================== 5. Player Dialog & Command Interface ====================

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        String sub = a.length >= 2 ? a[1].toLowerCase(Locale.ROOT) : "menu";
        switch (sub) {
            case "adopt" -> {
                RealmService.usage(a.length == 4, "ecology adopt <领邦ID> <生态代号>");
                adoptEcology(actor, a[2], Ecology.parse(a[3]));
                realm.changed();
                p.sendMessage(Component.text("◆ 已确立【" + s.title(a[2]).name() + "】生态体制为：" + Ecology.parse(a[3]).label, NamedTextColor.GOLD));
                openEcologyDialog(p, a[2]);
            }
            case "elect" -> {
                RealmService.usage(a.length == 4, "ecology elect <领邦ID> <当选玩家名>");
                electCorporateMagistrate(actor, a[2], realm.charters.grantee(a[3]));
                realm.changed();
                openEcologyDialog(p, a[2]);
            }
            case "vogtei" -> {
                RealmService.usage(a.length == 4, "ecology vogtei <修院领ID> <世俗护教官领ID>");
                appointChurchAdvocate(actor, a[2], a[3]);
                realm.changed();
                openEcologyDialog(p, a[2]);
            }
            case "escort" -> {
                RealmService.usage(a.length == 4, "ecology escort <骑士领ID> <受护商帮或货线名>");
                issueKnightEscortCharter(actor, a[2], a[3]);
                p.sendMessage(Component.text("◆ 武装护商镖契（Geleitsbrief）已签发，辖境周边 24 区块货线盗匪险度减半！", NamedTextColor.GOLD));
                openEcologyDialog(p, a[2]);
            }
            case "ganerbschaft" -> {
                RealmService.usage(a.length == 4, "ecology ganerbschaft <本骑士领ID> <盟友骑士领ID>");
                pledgeGanerbschaft(actor, a[2], a[3]);
                openEcologyDialog(p, a[2]);
            }
            case "capitulation" -> {
                RealmService.usage(a.length >= 3, "ecology capitulation <竞选领邦ID> [誓词]");
                String oath = a.length >= 4 ? String.join(" ", Arrays.copyOfRange(a, 3, a.length))
                        : "恪守金玺宪章，保障诸选侯铸币特权，任内不强推绝对王权";
                pledgeWahlkapitulation(actor, a[2], true, true, oath);
                p.sendMessage(Component.text("◆ 《选举敕约（Wahlkapitulation）》已备案于帝国选侯院！", NamedTextColor.GOLD));
                openEcologyDialog(p, a[2]);
            }
            case "ban" -> {
                RealmService.usage(a.length >= 4, "ecology ban <违令邦ID> <理由>");
                String reason = String.join(" ", Arrays.copyOfRange(a, 3, a.length));
                declareReichsacht(actor, a[2], reason);
                realm.changed();
                Bukkit.broadcast(Component.text("◆ 帝国禁令（Reichsacht）：皇帝宣告【" + s.title(a[2]).name()
                        + "】破坏帝国和平（" + reason + "），剥夺和平保护并实施商业封锁！", NamedTextColor.RED));
                openEcologyDialog(p, a[2]);
            }
            case "unban" -> {
                RealmService.usage(a.length == 3, "ecology unban <领邦ID>");
                liftReichsacht(actor, a[2]);
                realm.changed();
                openEcologyDialog(p, a[2]);
            }
            default -> openEcologyDialog(p, a.length >= 2 && s.safeTitleName(a[1], null) != null ? a[1] : null);
        }
    }

    public void openEcologyDialog(Player p, String explicitPolity) throws SQLException {
        String actor = p.getUniqueId().toString();
        String polity = explicitPolity;
        if (polity == null) {
            int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
            String owner = s.owner(cx, cz);
            if (owner != null) polity = s.politics.nation(owner) == null ? owner : s.politics.nation(owner);
            if (polity == null) polity = s.value("SELECT id FROM title WHERE seal=? LIMIT 1", actor);
            if (polity == null) polity = "march";
        }
        var t = s.title(polity);
        Ecology eco = ecologyOf(polity);
        boolean isRuler = actor.equals(t.seal()) && actor.equals(t.lawful());
        boolean banned = isUnderReichsacht(polity);

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("【" + t.name() + "】军盾位阶：" + Charters.heerschildLabel(t.rank())
                + (banned ? "　｜　【受帝国禁令 Reichsacht 制裁中！】" : "")));
        body.add(text("当前宪制与社会生态：【" + eco.label + "（" + eco.germanTerm + "）】\n" + eco.summary));

        String vogt = churchAdvocateOf(polity);
        if (vogt != null) body.add(text("在任世俗护教官（Vogt）：" + s.title(vogt).name() + "（分润 20% 税粮并承担护院军责）"));

        String activeOath = s.value("SELECT oath FROM active_wahlkapitulation LIMIT 1");
        if (activeOath != null) body.add(text("现行皇室《选举敕约》：" + activeOath));

        if (isRuler && !"crown".equals(polity)) {
            for (var candidate : Ecology.values()) {
                if (candidate != eco) {
                    buttons.add(command("改组为" + candidate.label, "realm ecology adopt " + polity + " " + candidate.name()));
                }
            }
            if (eco == Ecology.IMPERIAL_KNIGHTS) {
                buttons.add(command("签发两季护商镖契", "realm ecology escort " + polity + " 帝国通商货线"));
            }
            if (s.politics.member(Politics.EMPIRE, polity)) {
                buttons.add(command("呈递选帝《选举敕约》", "realm ecology capitulation " + polity));
            }
        }
        if (actor.equals(s.title("crown").seal()) && !"crown".equals(polity)) {
            if (banned) buttons.add(command("解除帝国禁令", "realm ecology unban " + polity));
            else buttons.add(command("颁布帝国禁令 (Reichsacht)", "realm ecology ban " + polity + " 破坏帝国永久和平令"));
        }
        buttons.add(command("宫廷五官与代诉官署", "realm office " + polity));
        buttons.add(command("庄园踏勘与渐进领地化", "realm territorialize"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "帝国宪制生态 · " + t.name(), body, List.of(), buttons, 2);
    }
}
