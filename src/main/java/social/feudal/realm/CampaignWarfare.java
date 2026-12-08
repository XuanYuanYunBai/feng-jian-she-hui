package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Territorial Campaign Warfare deeply coupled with peacetime Territory Construction & Regional Logistics:
 * 1. Four lawful HRE Casus Belli: Border Claim (Grenzstreit), Trade Unlock (Handelsfehde against Embargoes),
 *    Liberation / Diffidatio (Befreiungsfehde), and Imperial Execution (Reichsexekution against Reichsacht outlaws).
 * 2. Fortification Score & Zone of Control (ZOC >= 40): Real physical gates, Shell-Lime-Mortar stone curtain walls,
 *    sealed underground granaries, barracks, bailiwicks, and paved roads determine defensive strength and project
 *    a 3x3-chunk ZOC that prevents enemy armies from bypassing border castles to snipe interior lands or capitals!
 * 3. Physical Field Siege Camps (Wagenburg: Ration Barrel + Lit Campfire + Banner + Palisade) & Road Supply Lines:
 *    Armies fighting out of supply suffer -35% combat power and cannot occupy territory; defenders can raid camps!
 * 4. Chunk War Devastation (0-100%) & Composite Material Post-War Reconstruction (Heartwood + Lime Mortar + Iron Brace).
 * 5. Dynamic Warscore (-100..+100) from pitched battles, gate breaches, camp raids & sector occupation -> Peace Treaties.
 */
public final class CampaignWarfare implements Listener {
    public static final int ZOC_FORT_THRESHOLD = 40;

    public enum CasusBelli {
        BORDER_CLAIM("边境争端", "Grenzstreit · 争夺毗邻接壤边区地界"),
        TRADE_UNLOCK("商路破锁", "Handelsfehde · 打破对方颁布的商业禁运令，强行重开贸易"),
        LIBERATION_DIFFIDATIO("撤誓抗暴", "Befreiungsfehde · 封君违契暴政后合法抗命自立"),
        IMPERIAL_EXECUTION("帝国讨逆", "Reichsexekution · 奉诏讨伐身负帝国禁令或叛乱之诸侯"),
        DYNASTIC_CLAIM("王朝宣称", "Erbfolgekrieg · 凭跨邦联姻血亲盟约或绝嗣继承宣称权争夺领邦爵位");

        public final String label;
        public final String summary;
        CasusBelli(String label, String summary) {
            this.label = label;
            this.summary = summary;
        }

        public static CasusBelli parse(String raw) {
            if (raw == null) return BORDER_CLAIM;
            for (var cb : values()) {
                if (cb.name().equalsIgnoreCase(raw) || cb.label.equals(raw)) return cb;
            }
            throw new IllegalArgumentException("未知宣战理由：" + raw);
        }
    }

    public enum PeaceTerms {
        WHITE_PEACE("白和罢兵", 0, "双方撤回占领军，缔结两季休战协定"),
        OPEN_TRADE_REPARATIONS("赔款通商", 25, "废除双方一切商业禁运令，战败方赔付公库银币或签下赔款契"),
        ANNEX_BORDER("割让边区", 40, "战胜方正式吞并至多 3 处已占领的非治所接壤区块"),
        SUBJUGATE_OR_LIBERATE("城下之盟", 75, "强制确立宗藩臣服、承认撤誓独立或执行帝国讨逆改立");

        public final String label;
        public final int requiredWarscore;
        public final String summary;

        PeaceTerms(String label, int requiredWarscore, String summary) {
            this.label = label;
            this.requiredWarscore = requiredWarscore;
            this.summary = summary;
        }

        public static PeaceTerms parse(String raw) {
            for (var pt : values()) {
                if (pt.name().equalsIgnoreCase(raw) || pt.label.equals(raw)) return pt;
            }
            throw new IllegalArgumentException("未知和约条款：" + raw);
        }
    }

    public record SectorDefense(
            int gateScore,
            int masonryScore,
            int granaryEndurance,
            int garrisonBonus,
            int roadLogisticsBonus,
            boolean hasIntactGate
    ) {
        public int totalScore() {
            return gateScore + masonryScore + granaryEndurance + garrisonBonus + roadLogisticsBonus;
        }

        public boolean projectsZoc() {
            return totalScore() >= ZOC_FORT_THRESHOLD;
        }
    }

    public record WarSummary(int id, String attacker, String defender, CasusBelli cb,
                             int warscore, String state, int startedSeason, String outcome) {}

    private final RealmStore s;
    private final RealmService realm;

    public CampaignWarfare(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;

        s.update("""
            CREATE TABLE IF NOT EXISTS campaign_war(
              id INTEGER PRIMARY KEY,
              attacker TEXT NOT NULL REFERENCES title(id),
              defender TEXT NOT NULL REFERENCES title(id),
              casus_belli TEXT NOT NULL,
              warscore INTEGER NOT NULL DEFAULT 0,
              state TEXT NOT NULL DEFAULT '交战中',
              started_season INTEGER NOT NULL DEFAULT 0,
              outcome TEXT)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS campaign_ally(
              war_id INTEGER NOT NULL REFERENCES campaign_war(id),
              polity TEXT NOT NULL REFERENCES title(id),
              side TEXT NOT NULL,
              PRIMARY KEY(war_id, polity)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS campaign_occupation(
              war_id INTEGER NOT NULL REFERENCES campaign_war(id),
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              occupier_polity TEXT NOT NULL REFERENCES title(id),
              occupied_season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS campaign_camp(
              id INTEGER PRIMARY KEY,
              war_id INTEGER NOT NULL REFERENCES campaign_war(id),
              polity TEXT NOT NULL REFERENCES title(id),
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              x INTEGER NOT NULL,
              y INTEGER NOT NULL,
              z INTEGER NOT NULL,
              ration_points INTEGER NOT NULL DEFAULT 24,
              intact INTEGER NOT NULL DEFAULT 1)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_fortification(
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              masonry_tier INTEGER NOT NULL DEFAULT 0,
              mortar_reinforced INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_devastation(
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              devastation INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS campaign_truce(
              polity_a TEXT NOT NULL,
              polity_b TEXT NOT NULL,
              until_season INTEGER NOT NULL,
              PRIMARY KEY(polity_a, polity_b)) WITHOUT ROWID""");

        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    // ==================== CASUS BELLI & WAR DECLARATION ====================

    private static String truceKeyA(String a, String b) { return a.compareTo(b) <= 0 ? a : b; }
    private static String truceKeyB(String a, String b) { return a.compareTo(b) <= 0 ? b : a; }

    public boolean hasActiveTruce(String polityA, String polityB, int currentSeason) throws SQLException {
        String ka = truceKeyA(polityA, polityB), kb = truceKeyB(polityA, polityB);
        String until = s.value("SELECT until_season FROM campaign_truce WHERE polity_a=? AND polity_b=?", ka, kb);
        return until != null && Integer.parseInt(until) > currentSeason;
    }

    public boolean arePolitiesAdjacent(String polityA, String polityB) throws SQLException {
        return s.number("""
            SELECT count(*) FROM land a JOIN land b
            ON abs(a.x - b.x) + abs(a.z - b.z) = 1
            WHERE (a.title=? OR a.title IN (SELECT id FROM title WHERE parent=?))
              AND (b.title=? OR b.title IN (SELECT id FROM title WHERE parent=?))""",
                polityA, polityA, polityB, polityB) > 0;
    }

    public int declareCampaign(String attackerPolity, String defenderPolity, String actor,
                               CasusBelli cb, int currentSeason) throws SQLException {
        require(!attackerPolity.equals(defenderPolity), "不可向本领自身宣战");
        var att = s.title(attackerPolity);
        var def = s.title(defenderPolity);
        require(actor.equals(att.seal()), "须由宣战领邦的实际持印人颁布讨伐檄文");
        require(!hasActiveTruce(attackerPolity, defenderPolity, currentSeason), "双方尚在停战盟约期内，不得背盟毁约");
        require(findActiveWarBetween(attackerPolity, defenderPolity) == 0, "双方已处于交战状态");

        // Enforce Ewiger Landfriede (Crown Authority Level 4) if sharing the same overlord
        if (att.parent() != null && att.parent().equals(def.parent())
                && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='crown_authority'") != null) {
            FeudalContracts fc = realm != null && realm.contracts != null ? realm.contracts : new FeudalContracts(s, null);
            if (cb != CasusBelli.IMPERIAL_EXECUTION && cb != CasusBelli.LIBERATION_DIFFIDATIO) {
                fc.verifyWarPermission(attackerPolity, defenderPolity, actor);
            }
        }

        // Validate specific Casus Belli prerequisites
        switch (cb) {
            case BORDER_CLAIM -> require(arePolitiesAdjacent(attackerPolity, defenderPolity),
                    "发动【边境争端】须双方疆域存在至少一处接壤区块");
            case TRADE_UNLOCK -> {
                boolean embargoed = false;
                if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='trade_embargo'") != null) {
                    embargoed = s.number("SELECT count(*) FROM trade_embargo WHERE issuer_polity=? AND target_polity=?",
                            defenderPolity, attackerPolity) > 0;
                }
                require(embargoed, "发动【商路破锁】须对方正对本邦实施商业禁运令");
            }
            case LIBERATION_DIFFIDATIO -> {
                boolean lawfulDiff = false;
                if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='fief_term'") != null) {
                    String st = s.value("SELECT state FROM fief_term WHERE title=?", attackerPolity);
                    lawfulDiff = "合法撤誓".equals(st) || "叛乱".equals(st);
                }
                if (!lawfulDiff && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='tyranny'") != null) {
                    lawfulDiff = defenderPolity.equals(att.parent())
                            && s.number("SELECT score FROM tyranny WHERE ruler=?", def.seal()) >= 40;
                }
                require(lawfulDiff, "发动【撤誓抗暴】须先履行合法撤誓（Diffidatio）或封君暴政值达 40");
            }
            case IMPERIAL_EXECUTION -> {
                boolean outlaw = false;
                if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='reichsacht_ban'") != null) {
                    outlaw = s.number("SELECT count(*) FROM reichsacht_ban WHERE target_polity=?", defenderPolity) > 0;
                }
                if (!outlaw && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='imperial_ban'") != null) {
                    outlaw = s.number("SELECT count(*) FROM imperial_ban WHERE target_title=?", defenderPolity) > 0;
                }
                if (!outlaw && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='fief_term'") != null) {
                    outlaw = "叛乱".equals(s.value("SELECT state FROM fief_term WHERE title=?", defenderPolity));
                }
                require(outlaw, "发动【帝国讨逆】须目标诸侯已被判处帝国禁令（Reichsacht）或公开叛乱");
            }
            case DYNASTIC_CLAIM -> {
                boolean hasClaim = s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='dynastic_claim'") != null
                        && s.number("SELECT count(*) FROM dynastic_claim WHERE claimant_polity=? AND target_polity=? AND active=1",
                        attackerPolity, defenderPolity) > 0;
                require(hasClaim, "发动【王朝宣称】须先在金玺选侯院 (/realm electors) 核准跨邦联姻或绝嗣继承宣称权");
            }
        }

        int warId = s.atomic(() -> {
            s.update("""
                INSERT INTO campaign_war(attacker,defender,casus_belli,warscore,state,started_season)
                VALUES(?,?,?,0,'交战中',?)""",
                    attackerPolity, defenderPolity, cb.name(), currentSeason);
            int id = s.number("SELECT last_insert_rowid()");
            s.update("INSERT OR REPLACE INTO campaign_ally VALUES(?,?,'ATTACKER')", id, attackerPolity);
            s.update("INSERT OR REPLACE INTO campaign_ally VALUES(?,?,'DEFENDER')", id, defenderPolity);
            return id;
        });

        if (realm != null) {
            if (realm.retinues != null) realm.retinues.invalidateWarCache();
            Bukkit.broadcast(Component.text("◆ 战鼓震天：【" + att.name() + "】以「" + cb.label
                    + "」为名，向【" + def.name() + "】正式宣战（战役 #" + warId + "）！", NamedTextColor.RED));
        }
        return warId;
    }

    public void joinCampaignAsAlly(int warId, String allyPolity, String actor, boolean joinAttacker) throws SQLException {
        require("交战中".equals(s.value("SELECT state FROM campaign_war WHERE id=?", warId)), "该场战役已结束");
        require(actor.equals(s.title(allyPolity).seal()), "须由参战领邦持印人签署盟书");
        require(s.number("SELECT count(*) FROM campaign_ally WHERE war_id=? AND polity=?", warId, allyPolity) == 0, "本邦已在该战役序列中");
        s.update("INSERT INTO campaign_ally VALUES(?,?,?)", warId, allyPolity, joinAttacker ? "ATTACKER" : "DEFENDER");
        if (realm != null && realm.retinues != null) realm.retinues.invalidateWarCache();
    }

    public int findActiveWarBetween(String polityA, String polityB) throws SQLException {
        return s.number("""
            SELECT coalesce(max(w.id), 0) FROM campaign_war w
            JOIN campaign_ally aa ON aa.war_id=w.id
            JOIN campaign_ally ab ON ab.war_id=w.id
            WHERE w.state='交战中' AND aa.polity=? AND ab.polity=? AND aa.side<>ab.side""",
                polityA, polityB);
    }

    public boolean areCommandersAtCampaignWar(String cmdA, String cmdB) throws SQLException {
        if (cmdA == null || cmdB == null || cmdA.equals(cmdB)) return false;
        return s.number("""
            SELECT count(*) FROM campaign_war w
            JOIN campaign_ally aa ON aa.war_id=w.id
            JOIN campaign_ally ab ON ab.war_id=w.id
            JOIN title ta ON (ta.id=aa.polity OR ta.parent=aa.polity)
            JOIN title tb ON (tb.id=ab.polity OR tb.parent=ab.polity)
            WHERE w.state='交战中' AND aa.side<>ab.side AND ta.seal=? AND tb.seal=?""",
                cmdA, cmdB) > 0;
    }

    // ==================== TERRITORY CONSTRUCTION -> FORTIFICATION & ZOC ====================

    public void upgradeChunkFortification(int cx, int cz, int masonryTier, boolean mortarReinforced) throws SQLException {
        s.update("INSERT OR REPLACE INTO chunk_fortification VALUES(?,?,?,?)",
                cx, cz, Math.clamp(masonryTier, 0, 3), mortarReinforced ? 1 : 0);
    }

    /**
     * Evaluates how well a chunk is fortified by peacetime territory construction:
     * - Registered Portcullis Gates (fort_gate)
     * - Stone Curtain Walls & Coast-Marsh Shell Lime Mortar masonry (chunk_fortification)
     * - Sealed Underground Granaries (granary_cellar -> Siege Holdout Endurance)
     * - Manor Barracks, Local Bailiwicks & Court Pillars
     * - Paved Military Supply Roads
     */
    public SectorDefense evaluateSectorDefense(int cx, int cz) throws SQLException {
        int gateScore = 0;
        boolean intactGate = false;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='fort_gate'") != null) {
            int intact = s.number("SELECT count(*) FROM fort_gate WHERE (wx>>4)=? AND (wz>>4)=? AND hp>0", cx, cz);
            if (intact > 0) {
                gateScore = 35;
                intactGate = true;
            } else if (s.number("SELECT count(*) FROM fort_gate WHERE (wx>>4)=? AND (wz>>4)=?", cx, cz) > 0) {
                gateScore = 8;
            }
        }

        int tier = s.number("SELECT masonry_tier FROM chunk_fortification WHERE cx=? AND cz=?", cx, cz);
        int mortar = s.number("SELECT mortar_reinforced FROM chunk_fortification WHERE cx=? AND cz=?", cx, cz);
        int masonryScore = tier * 10 + (mortar > 0 ? 12 : 0);

        int granaryScore = 0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='granary_cellar'") != null) {
            int cellars = s.number("SELECT count(*) FROM granary_cellar WHERE (x>>4)=? AND (z>>4)=?", cx, cz);
            int mortared = 0;
            try {
                mortared = s.number("SELECT count(*) FROM granary_cellar WHERE (x>>4)=? AND (z>>4)=? AND mortar_sealed=1", cx, cz);
            } catch (SQLException ignored) { }
            // Also include cellars of an enclosing manor spanning this chunk
            if (cellars == 0 && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null) {
                int bx = cx * 16 + 8, bz = cz * 16 + 8;
                cellars = s.number("""
                    SELECT count(*) FROM granary_cellar g JOIN manor m ON m.id=g.manor
                    WHERE m.west<=? AND m.east>=? AND m.north<=? AND m.south>=?""", bx, bx, bz, bz);
            }
            granaryScore = Math.min(45, cellars * 15 + mortared * 10);
        }

        int garrisonBonus = 0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='barracks'") != null) {
            int bx = cx * 16 + 8, bz = cz * 16 + 8;
            boolean hasBarracks = s.number("SELECT count(*) FROM barracks WHERE (x>>4)=? AND (z>>4)=?", cx, cz) > 0
                    || (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null
                    && s.number("""
                        SELECT count(*) FROM barracks b JOIN manor m ON m.id=b.manor
                        WHERE m.west<=? AND m.east>=? AND m.north<=? AND m.south>=?""", bx, bx, bz, bz) > 0);
            if (hasBarracks) garrisonBonus += 15;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='bailiwick'") != null) {
            if (s.number("SELECT count(*) FROM bailiwick WHERE seat_cx=? AND seat_cz=?", cx, cz) > 0) garrisonBonus += 10;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='court_pillar'") != null) {
            if (s.number("SELECT count(*) FROM court_pillar WHERE cx=? AND cz=?", cx, cz) > 0) garrisonBonus += 8;
        }

        int roadBonus = 0;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_road'") != null) {
            String rg = s.value("SELECT grade FROM chunk_road WHERE cx=? AND cz=?", cx, cz);
            if ("PAVED".equals(rg) || "WATERWAY".equals(rg)) roadBonus = 10;
            else if ("EARTH_GRAVEL".equals(rg)) roadBonus = 5;
        }

        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='domain_edict'") != null) {
            String owner = s.owner(cx, cz);
            if (owner != null) {
                String pol = s.politics.nation(owner) == null ? owner : s.politics.nation(owner);
                if ("HEERESREFORM".equals(s.value("SELECT focus FROM domain_edict WHERE polity=?", pol))) {
                    garrisonBonus += 10;
                }
            }
        }
        return new SectorDefense(gateScore, masonryScore, granaryScore, garrisonBonus, roadBonus, intactGate);
    }

    /**
     * Zone of Control (ZOC) Check:
     * An unfortified interior chunk (or the enemy Capital) CANNOT be occupied while an adjacent (3x3 Chebyshev)
     * friendly fortress chunk (Defense >= 40) remains uncaptured! Invaders must lay siege to the border fort first.
     */
    public boolean isProtectedByAdjacentZocFort(int warId, String defenderPolity, int targetCx, int targetCz) throws SQLException {
        SectorDefense targetDef = evaluateSectorDefense(targetCx, targetCz);
        var seat = s.title(defenderPolity);
        boolean isCapital = (seat.x() == targetCx && seat.z() == targetCz);
        // A border fortress itself can be directly besieged (unless it is the Capital guarded by an outer ring fort!)
        if (targetDef.projectsZoc() && !isCapital) {
            return false;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int nx = targetCx + dx, nz = targetCz + dz;
                String owner = s.owner(nx, nz);
                if (owner == null || !belongsToSide(warId, owner, defenderPolity)) continue;
                if (isChunkOccupiedInWar(warId, nx, nz)) continue;
                if (evaluateSectorDefense(nx, nz).projectsZoc()) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean belongsToSide(int warId, String chunkTitle, String referencePolity) throws SQLException {
        String refSide = s.value("SELECT side FROM campaign_ally WHERE war_id=? AND polity=?", warId, referencePolity);
        if (refSide == null) return chunkTitle.equals(referencePolity);
        String chunkRoot = s.politics.nation(chunkTitle);
        if (chunkRoot == null) chunkRoot = chunkTitle;
        return refSide.equals(s.value("SELECT side FROM campaign_ally WHERE war_id=? AND polity=?", warId, chunkTitle))
                || refSide.equals(s.value("SELECT side FROM campaign_ally WHERE war_id=? AND polity=?", warId, chunkRoot));
    }

    public boolean isChunkOccupiedInWar(int warId, int cx, int cz) throws SQLException {
        return s.number("SELECT count(*) FROM campaign_occupation WHERE war_id=? AND cx=? AND cz=?", warId, cx, cz) > 0;
    }

    public boolean isChunkHostileOccupied(int cx, int cz, String ownerTitle) throws SQLException {
        String occ = s.value("SELECT occupier_polity FROM campaign_occupation WHERE cx=? AND cz=?", cx, cz);
        return occ != null && !occ.equals(ownerTitle);
    }

    // ==================== FIELD SIEGE CAMPS (WAGENBURG) & PHYSICAL SUPPLY LINES ====================

    public int establishSiegeCamp(int warId, String polity, int x, int y, int z, int initialRationPoints) throws SQLException {
        require("交战中".equals(s.value("SELECT state FROM campaign_war WHERE id=?", warId)), "须在生效的战役中扎设战地营垒");
        require(s.number("SELECT count(*) FROM campaign_ally WHERE war_id=? AND polity=?", warId, polity) > 0, "本邦未参与该场战役");
        int cx = x >> 4, cz = z >> 4;
        s.update("""
            INSERT INTO campaign_camp(war_id,polity,cx,cz,x,y,z,ration_points,intact)
            VALUES(?,?,?,?,?,?,?,?,1)""",
                warId, polity, cx, cz, x, y, z, Math.max(6, initialRationPoints));
        return s.number("SELECT last_insert_rowid()");
    }

    public void destroySiegeCamp(int campId, String raiderPolity) throws SQLException {
        Integer warId = null;
        String campOwner = null;
        try (var q = s.sql("SELECT war_id,polity FROM campaign_camp WHERE id=? AND intact=1", campId);
             var r = q.executeQuery()) {
            if (r.next()) {
                warId = r.getInt(1);
                campOwner = r.getString(2);
            }
        }
        if (warId == null) return;
        s.update("UPDATE campaign_camp SET intact=0,ration_points=0 WHERE id=?", campId);
        String campSide = s.value("SELECT side FROM campaign_ally WHERE war_id=? AND polity=?", warId, campOwner);
        // Destroying attacker's camp shifts warscore -12 (toward defender); destroying defender's camp shifts +12!
        int delta = "ATTACKER".equals(campSide) ? -12 : 12;
        adjustWarscore(warId, delta);
    }

    /**
     * Evaluates whether an army of `polity` fighting at `(armyCx, armyCz)` has an active Supply Line:
     * 1. Inside friendly un-occupied homeland territory -> In Supply!
     * 2. Supported by an intact, stocked Field Siege Camp (`campaign_camp` with `ration_points > 0`) within 6 chunks
     *    that is not blocked by an intervening unbreached enemy ZOC fort -> In Supply!
     * 3. Connected by an unbroken chain (<= 10 steps) of friendly territory, friendly-occupied chunks,
     *    or paved/waterway roads back to a friendly seat/depot -> In Supply!
     */
    public boolean hasActiveSupplyLine(int warId, String polity, int armyCx, int armyCz) throws SQLException {
        String side = s.value("SELECT side FROM campaign_ally WHERE war_id=? AND polity=?", warId, polity);
        if (side == null) return true;

        // 1. Friendly un-occupied homeland
        String hereOwner = s.owner(armyCx, armyCz);
        if (hereOwner != null && belongsToSide(warId, hereOwner, polity) && !isChunkHostileOccupied(armyCx, armyCz, hereOwner)) {
            return true;
        }

        // 2. Nearby stocked Field Siege Camp (Wagenburg) on our side
        try (var q = s.sql("""
            SELECT c.cx, c.cz FROM campaign_camp c
            JOIN campaign_ally a ON a.war_id=c.war_id AND a.polity=c.polity
            WHERE c.war_id=? AND a.side=? AND c.intact=1 AND c.ration_points>0""", warId, side);
             var r = q.executeQuery()) {
            while (r.next()) {
                int dist = Math.max(Math.abs(r.getInt(1) - armyCx), Math.abs(r.getInt(2) - armyCz));
                if (dist <= 6) return true;
            }
        }

        // 3. BFS supply trace along friendly-occupied chunks or paved/waterway corridors (max 10 chunks)
        var queue = new ArrayDeque<int[]>();
        var visited = new HashSet<Long>();
        queue.add(new int[]{armyCx, armyCz, 0});
        visited.add(RealmStore.chunkKey(armyCx, armyCz));
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        while (!queue.isEmpty()) {
            int[] cur = queue.poll();
            int cx = cur[0], cz = cur[1], depth = cur[2];
            if (depth >= 10) continue;

            for (int[] d : dirs) {
                int nx = cx + d[0], nz = cz + d[1];
                long nk = RealmStore.chunkKey(nx, nz);
                if (!visited.add(nk)) continue;

                String owner = s.owner(nx, nz);
                if (owner != null && belongsToSide(warId, owner, polity) && !isChunkHostileOccupied(nx, nz, owner)) {
                    return true; // Reached friendly homeland border!
                }
                boolean friendlyOccupied = s.number("""
                    SELECT count(*) FROM campaign_occupation o
                    JOIN campaign_ally a ON a.war_id=o.war_id AND a.polity=o.occupier_polity
                    WHERE o.war_id=? AND o.cx=? AND o.cz=? AND a.side=?""", warId, nx, nz, side) > 0;
                boolean supplyRoad = false;
                if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_road'") != null) {
                    String rg = s.value("SELECT grade FROM chunk_road WHERE cx=? AND cz=?", nx, nz);
                    supplyRoad = ("PAVED".equals(rg) || "WATERWAY".equals(rg) || "EARTH_GRAVEL".equals(rg))
                            && (owner == null || !evaluateSectorDefense(nx, nz).projectsZoc());
                }
                if (friendlyOccupied || supplyRoad) {
                    queue.add(new int[]{nx, nz, depth + 1});
                }
            }
        }
        return false;
    }

    /** Combat effectiveness multiplier from supply lines: 1.0 when supplied, 0.65 (-35%) when out of supply! */
    public double supplyCombatMultiplier(String commanderActor, int cx, int cz) {
        try {
            String polity = s.value("SELECT id FROM title WHERE seal=? ORDER BY parent IS NOT NULL, id LIMIT 1", commanderActor);
            if (polity == null) return 1.0;
            String root = s.politics.nation(polity);
            if (root != null) polity = root;
            Integer warId = null;
            try (var q = s.sql("""
                SELECT w.id FROM campaign_war w JOIN campaign_ally a ON a.war_id=w.id
                WHERE w.state='交战中' AND a.polity=? ORDER BY w.id DESC LIMIT 1""", polity);
                 var r = q.executeQuery()) {
                if (r.next()) warId = r.getInt(1);
            }
            if (warId == null) return 1.0;
            return hasActiveSupplyLine(warId, polity, cx, cz) ? 1.0 : 0.65;
        } catch (SQLException e) {
            return 1.0;
        }
    }

    // ==================== OCCUPATION, DEVASTATION, WARSCORE & PEACE TREATIES ====================

    public void occupySector(int warId, String occupierPolity, int cx, int cz, int currentSeason) throws SQLException {
        require("交战中".equals(s.value("SELECT state FROM campaign_war WHERE id=?", warId)), "战役未处于交战状态");
        String side = s.value("SELECT side FROM campaign_ally WHERE war_id=? AND polity=?", warId, occupierPolity);
        require(side != null, "本邦未参与此战役");

        String chunkOwner = s.owner(cx, cz);
        require(chunkOwner != null && !belongsToSide(warId, chunkOwner, occupierPolity), "目标区块并非敌方领土");
        require(!isChunkOccupiedInWar(warId, cx, cz), "该区块已被占领");

        SectorDefense def = evaluateSectorDefense(cx, cz);
        require(!def.hasIntactGate(), "该区块尚有完好的【铁栅城门】，须先以攻城槌、工兵或投石机破门方可夺占！");

        String enemyRoot = s.politics.nation(chunkOwner);
        if (enemyRoot == null) enemyRoot = chunkOwner;
        require(!isProtectedByAdjacentZocFort(warId, enemyRoot, cx, cz),
                "该腹地受邻近未攻克的【边堡要塞控制区（ZOC，城防 ≥40）】屏护，须先拔除外围边堡方可深入占领！");

        require(hasActiveSupplyLine(warId, occupierPolity, cx, cz),
                "大军粮道断绝！请先在六区块内扎设存粮【战地车营（Wagenburg）】或打通后方铺装驿道粮线！");

        s.update("INSERT OR REPLACE INTO campaign_occupation VALUES(?,?,?,?,?)", warId, cx, cz, occupierPolity, currentSeason);
        inflictDevastation(cx, cz, 18);

        var enemySeat = s.title(enemyRoot);
        boolean isCap = enemySeat.x() == cx && enemySeat.z() == cz;
        // Sealed Granaries cushion siege warscore shock!
        int baseGain = isCap ? 32 : (def.granaryEndurance() >= 30 ? 7 : 11);
        int signedDelta = "ATTACKER".equals(side) ? baseGain : -baseGain;
        adjustWarscore(warId, signedDelta);
        if (realm != null) realm.changed();
    }

    public int chunkDevastation(int cx, int cz) throws SQLException {
        return s.number("SELECT devastation FROM chunk_devastation WHERE cx=? AND cz=?", cx, cz);
    }

    public int inflictDevastation(int cx, int cz, int add) throws SQLException {
        int cur = chunkDevastation(cx, cz);
        int next = Math.clamp(cur + add, 0, 100);
        s.update("INSERT OR REPLACE INTO chunk_devastation VALUES(?,?,?)", cx, cz, next);
        return next;
    }

    public int reconstructDevastation(int cx, int cz, int reduction) throws SQLException {
        int cur = chunkDevastation(cx, cz);
        int next = Math.clamp(cur - Math.max(1, reduction), 0, 100);
        if (next == 0) s.update("DELETE FROM chunk_devastation WHERE cx=? AND cz=?", cx, cz);
        else s.update("INSERT OR REPLACE INTO chunk_devastation VALUES(?,?,?)", cx, cz, next);
        return next;
    }

    public int adjustWarscore(int warId, int deltaForAttacker) throws SQLException {
        int cur = s.number("SELECT warscore FROM campaign_war WHERE id=?", warId);
        int next = Math.clamp(cur + deltaForAttacker, -100, 100);
        s.update("UPDATE campaign_war SET warscore=? WHERE id=?", next, warId);
        return next;
    }

    public void recordBattleCasualty(String killerCommander, String fallenCommander,
                                     RetinueWarfare.UnitClass unitClass, int cx, int cz) {
        try {
            if (killerCommander == null || fallenCommander == null) return;
            Integer warId = null;
            String killerSide = null;
            try (var q = s.sql("""
                SELECT w.id, ak.side FROM campaign_war w
                JOIN campaign_ally ak ON ak.war_id=w.id
                JOIN campaign_ally af ON af.war_id=w.id
                JOIN title tk ON (tk.id=ak.polity OR tk.parent=ak.polity)
                JOIN title tf ON (tf.id=af.polity OR tf.parent=af.polity)
                WHERE w.state='交战中' AND ak.side<>af.side AND tk.seal=? AND tf.seal=?
                ORDER BY w.id DESC LIMIT 1""", killerCommander, fallenCommander);
                 var r = q.executeQuery()) {
                if (r.next()) {
                    warId = r.getInt(1);
                    killerSide = r.getString(2);
                }
            }
            if (warId == null) return;
            int pts = (unitClass == RetinueWarfare.UnitClass.MOUNTED_KNIGHT
                    || unitClass == RetinueWarfare.UnitClass.LANDSKNECHT
                    || unitClass == RetinueWarfare.UnitClass.PAVISE_HALBERDIER
                    || unitClass == RetinueWarfare.UnitClass.HANDGONNER) ? 4 : 2;
            adjustWarscore(warId, "ATTACKER".equals(killerSide) ? pts : -pts);
            inflictDevastation(cx, cz, 2);
        } catch (SQLException ignored) { }
    }

    public void recordGateBreach(String defenderPolity, int cx, int cz) {
        try {
            try (var q = s.sql("""
                SELECT w.id, a.side FROM campaign_war w
                JOIN campaign_ally a ON a.war_id=w.id
                WHERE w.state='交战中' AND (a.polity=? OR ? IN (SELECT id FROM title WHERE parent=a.polity))""",
                    defenderPolity, defenderPolity);
                 var r = q.executeQuery()) {
                while (r.next()) {
                    int warId = r.getInt(1);
                    String defSide = r.getString(2);
                    adjustWarscore(warId, "DEFENDER".equals(defSide) ? 15 : -15);
                }
            }
            inflictDevastation(cx, cz, 15);
        } catch (SQLException ignored) { }
    }

    public String settlePeace(int warId, PeaceTerms terms, String actor, int currentSeason) throws SQLException {
        WarSummary war = getWar(warId);
        require("交战中".equals(war.state()), "该场战役已缔结和约");
        String attSeal = s.title(war.attacker()).seal();
        String defSeal = s.title(war.defender()).seal();
        require(actor.equals(attSeal) || actor.equals(defSeal), "须由交战主盟国持印人签署和约");

        boolean attackerWinning = war.warscore() >= 0;
        String victor = attackerWinning ? war.attacker() : war.defender();
        String loser = attackerWinning ? war.defender() : war.attacker();
        int absScore = Math.abs(war.warscore());

        if (terms != PeaceTerms.WHITE_PEACE) {
            require(absScore >= terms.requiredWarscore || actor.equals(s.title(loser).seal()),
                    "当前战果分（" + war.warscore() + "）尚未达到强加【" + terms.label + "】所需的 ±" + terms.requiredWarscore + "（或由战败方主动乞和）");
        }

        String summaryNote = switch (terms) {
            case WHITE_PEACE -> "双方白和罢兵，恢复战前疆界";
            case OPEN_TRADE_REPARATIONS -> {
                if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='trade_embargo'") != null) {
                    RegionalResourceOverhaul res = realm != null && realm.resources != null
                            ? realm.resources : new RegionalResourceOverhaul(s, null);
                    res.liftAllEmbargoesBetween(war.attacker(), war.defender());
                }
                yield s.title(loser).name() + " 废除一切商业禁运、重开自由商路并赔付军费";
            }
            case ANNEX_BORDER -> {
                var loserSeat = s.title(loser);
                var annexed = new ArrayList<int[]>();
                try (var q = s.sql("""
                    SELECT cx, cz FROM campaign_occupation
                    WHERE war_id=? AND occupier_polity=? ORDER BY occupied_season ASC""", warId, victor);
                     var r = q.executeQuery()) {
                    while (r.next() && annexed.size() < 3) {
                        int cx = r.getInt(1), cz = r.getInt(2);
                        if (cx == loserSeat.x() && cz == loserSeat.z()) continue; // Preserve capital seat chunk
                        annexed.add(new int[]{cx, cz});
                    }
                }
                require(!annexed.isEmpty(), "割让边区须战胜方至少实际占领一处非治所边区地块");
                for (int[] c : annexed) {
                    s.update("UPDATE land SET title=? WHERE x=? AND z=?", victor, c[0], c[1]);
                }
                yield s.title(victor).name() + " 依战果正式割取并入 " + annexed.size() + " 处占领边区";
            }
            case SUBJUGATE_OR_LIBERATE -> {
                if (war.cb() == CasusBelli.LIBERATION_DIFFIDATIO && victor.equals(war.attacker())) {
                    if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='fief_term'") != null) {
                        s.update("UPDATE fief_term SET state='合法撤誓' WHERE title=?", war.attacker());
                    }
                    yield s.title(war.attacker()).name() + " 抗暴获胜，确立自主宪制地位";
                } else if (war.cb() == CasusBelli.IMPERIAL_EXECUTION && victor.equals(war.attacker())) {
                    if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='imperial_ban'") != null) {
                        s.update("DELETE FROM imperial_ban WHERE target_title=?", war.defender());
                    }
                    yield s.title(war.defender()).name() + " 伏法受降，帝国宪制秩序重归安定";
                } else {
                    if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='trade_embargo'") != null) {
                        new RegionalResourceOverhaul(s, null).liftAllEmbargoesBetween(war.attacker(), war.defender());
                    }
                    yield s.title(loser).name() + " 订立城下之盟，向 " + s.title(victor).name() + " 称臣纳贡并开放全境商路";
                }
            }
        };

        String ka = truceKeyA(war.attacker(), war.defender()), kb = truceKeyB(war.attacker(), war.defender());
        s.atomic(() -> {
            s.update("UPDATE campaign_war SET state='已议和', outcome=? WHERE id=?", summaryNote, warId);
            s.update("DELETE FROM campaign_occupation WHERE war_id=?", warId);
            s.update("UPDATE campaign_camp SET intact=0 WHERE war_id=?", warId);
            s.update("INSERT OR REPLACE INTO campaign_truce VALUES(?,?,?)", ka, kb, currentSeason + 2);
            return null;
        });

        if (realm != null) {
            if (realm.retinues != null) {
                realm.retinues.invalidateWarCache();
                realm.retinues.demobilizeAllEmergencyLevies();
            }
            realm.changed();
            Bukkit.broadcast(Component.text("◆ 金戈止息：战役 #" + warId + " 缔结【" + terms.label + "】—— " + summaryNote + "！", NamedTextColor.GREEN));
        }
        return summaryNote;
    }

    public WarSummary getWar(int warId) throws SQLException {
        try (var q = s.sql("SELECT id,attacker,defender,casus_belli,warscore,state,started_season,outcome FROM campaign_war WHERE id=?", warId);
             var r = q.executeQuery()) {
            require(r.next(), "未找到战役 #" + warId);
            return new WarSummary(r.getInt(1), r.getString(2), r.getString(3), CasusBelli.parse(r.getString(4)),
                    r.getInt(5), r.getString(6), r.getInt(7), r.getString(8));
        }
    }

    // ==================== DIEGETIC 3D WORLD INTERACTIONS ====================

    private static int countRationPointsInBarrel(Barrel barrel, AgrarianClimate climate) {
        int pts = 0;
        Inventory inv = barrel.getInventory();
        for (ItemStack st : inv.getContents()) {
            if (st == null || st.isEmpty()) continue;
            if (climate != null && climate.isPreservedRation(st)) pts += st.getAmount() * 4;
            else if (st.getType() == Material.BREAD || st.getType() == Material.COOKED_BEEF || st.getType() == Material.BAKED_POTATO) {
                pts += st.getAmount() * 2;
            }
            else if (st.getType() == Material.RAIL && st.hasItemMeta()) {
                pts += st.getAmount() * 18; // Wainwright Kit armored Wagenburg supply bonus
            }
            else if (st.getType() == Material.WHITE_CARPET && st.hasItemMeta()) {
                pts += st.getAmount() * 12; // Broadcloth Pavilion tent morale/supply bonus
            }
        }
        return pts;
    }

    /**
     * Diegetic 3D Battlefield Actions:
     * 1. Sneak + Right-Click a Banner atop/beside a stocked Ration Barrel + Lit Campfire + >=6 Fences/Walls -> Erect Field Siege Camp (Wagenburg)!
     * 2. Sneak + Right-Click Stone Bricks / Cobblestone Walls while holding Shell Lime Mortar -> Reinforce Chunk Curtain Wall Fortification!
     */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onBattlefieldInteract(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Player p = e.getPlayer();
        Block b = e.getClickedBlock();
        if (b.getWorld() != realm.world || !p.isSneaking()) return;
        ItemStack held = p.getInventory().getItemInMainHand();

        // 1. Reinforce Stone Curtain Wall with Coast-Marsh Shell Lime Mortar!
        if (realm.resources != null && realm.resources.isSpecialty(held, RegionalResourceOverhaul.SpecialtyGood.LIME_MORTAR)) {
            String bn = b.getType().name();
            if (bn.contains("STONE_BRICK") || bn.contains("DEEPSLATE_BRICK") || Tag.WALLS.isTagged(b.getType())) {
                e.setCancelled(true);
                try {
                    int cx = b.getX() >> 4, cz = b.getZ() >> 4;
                    String owner = s.owner(cx, cz);
                    require(owner != null, "须在已建领区块砌筑海贝灰浆城垣");
                    int masonryBlocks = scanChunkMasonryBlocks(b.getChunk(), b.getY());
                    require(masonryBlocks >= 20, "当前区块石砖/城墙构件不足 20 块（实测 " + masonryBlocks + " 块），请先砌筑实体城墙雉堞");
                    int tier = Math.min(3, masonryBlocks / 20);
                    held.subtract();
                    upgradeChunkFortification(cx, cz, tier, true);
                    SectorDefense sd = evaluateSectorDefense(cx, cz);
                    b.getWorld().playSound(b.getLocation(), Sound.BLOCK_STONE_PLACE, 1.0f, 0.9f);
                    p.sendActionBar(Component.text("海贝灰浆灌缝固城 · 本区城防分升至 " + sd.totalScore()
                            + (sd.projectsZoc() ? "【已激活 3×3 要塞控制区 ZOC！】" : "（满 40 分激活要塞控制区 ZOC）"), NamedTextColor.GOLD));
                } catch (IllegalArgumentException | SQLException ex) {
                    p.sendActionBar(Component.text(ex.getMessage(), NamedTextColor.RED));
                }
                return;
            }
        }

        // 2. Erect Field Siege Camp (Wagenburg) by Sneak + Empty-Hand Right-Clicking a Banner beside Barrel + Lit Campfire + Palisade
        if (held.isEmpty() && Tag.BANNERS.isTagged(b.getType())) {
            try {
                Barrel supplyBarrel = null;
                boolean hasCampfire = false;
                int palisades = 0;
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dy = -2; dy <= 2; dy++) {
                        for (int dz = -3; dz <= 3; dz++) {
                            Block nb = b.getRelative(dx, dy, dz);
                            if (nb.getType() == Material.BARREL && nb.getState() instanceof Barrel br) supplyBarrel = br;
                            if ((nb.getType() == Material.CAMPFIRE || nb.getType() == Material.SOUL_CAMPFIRE)
                                    && nb.getBlockData() instanceof Campfire cf && cf.isLit()) hasCampfire = true;
                            if (Tag.FENCES.isTagged(nb.getType()) || Tag.WALLS.isTagged(nb.getType()) || Tag.LOGS.isTagged(nb.getType())) {
                                palisades++;
                            }
                        }
                    }
                }
                if (supplyBarrel == null || !hasCampfire || palisades < 6) return;
                String actor = p.getUniqueId().toString();
                String polity = s.value("SELECT id FROM title WHERE seal=? ORDER BY parent IS NOT NULL, id LIMIT 1", actor);
                if (polity == null) return;
                String root = s.politics.nation(polity);
                if (root != null) polity = root;
                Integer warId = null;
                try (var q = s.sql("""
                    SELECT w.id FROM campaign_war w JOIN campaign_ally a ON a.war_id=w.id
                    WHERE w.state='交战中' AND a.polity=? ORDER BY w.id DESC LIMIT 1""", polity);
                     var r = q.executeQuery()) {
                    if (r.next()) warId = r.getInt(1);
                }
                if (warId == null) return;

                e.setCancelled(true);
                int rationPts = countRationPointsInBarrel(supplyBarrel, realm.climate);
                if (rationPts < 12) {
                    p.sendActionBar(Component.text("扎设【战地车营（Wagenburg）】须在军需木桶内存放至少 6 份口粮（或 3 份盐腌军粮）！", NamedTextColor.RED));
                    return;
                }
                int campId = establishSiegeCamp(warId, polity, supplyBarrel.getX(), supplyBarrel.getY(), supplyBarrel.getZ(), rationPts);
                b.getWorld().playSound(b.getLocation(), Sound.ITEM_GOAT_HORN_SOUND_0, 1.3f, 0.9f);
                b.getWorld().spawnParticle(Particle.CAMPFIRE_SIGNAL_SMOKE, b.getLocation().add(0.5, 1.5, 0.5), 25, 0.4, 1.0, 0.4, 0.02);
                p.sendMessage(Component.text("◆ 战地车营 #" + campId + " 扎设完毕（存粮补给值 " + rationPts
                        + "）！方圆六区块内远征军获得完整粮道支撑！", NamedTextColor.GOLD));
            } catch (SQLException ignored) { }
        }
    }

    /** Defenders breaking an enemy Field Siege Camp Barrel raid & burn the supply depot (+12 Warscore)! */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRaidEnemyCampBarrel(BlockBreakEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world || e.getBlock().getType() != Material.BARREL) return;
        Block b = e.getBlock();
        try {
            Integer campId = null;
            String campPolity = null;
            try (var q = s.sql("SELECT id,polity FROM campaign_camp WHERE x=? AND y=? AND z=? AND intact=1",
                    b.getX(), b.getY(), b.getZ()); var r = q.executeQuery()) {
                if (r.next()) {
                    campId = r.getInt(1);
                    campPolity = r.getString(2);
                }
            }
            if (campId == null) return;
            String raiderPolity = s.value("SELECT id FROM title WHERE seal=? LIMIT 1", e.getPlayer().getUniqueId().toString());
            destroySiegeCamp(campId, raiderPolity);
            b.getWorld().spawnParticle(Particle.LAVA, b.getLocation().add(0.5, 0.8, 0.5), 28, 0.4, 0.4, 0.4);
            b.getWorld().playSound(b.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 1.0f, 0.9f);
            Bukkit.broadcast(Component.text("◆ 奇袭断粮：" + e.getPlayer().getName() + " 焚毁了【"
                    + s.safeTitleName(campPolity, campPolity) + "】的前线战地粮营 #" + campId + "（战果分 +12，敌军陷入断粮）！", NamedTextColor.GOLD));
        } catch (SQLException ignored) { }
    }

    private static int scanChunkMasonryBlocks(Chunk chunk, int centerY) {
        int count = 0;
        int minY = Math.max(chunk.getWorld().getMinHeight(), centerY - 6);
        int maxY = Math.min(chunk.getWorld().getMaxHeight() - 1, centerY + 10);
        for (int y = minY; y <= maxY; y++) {
            for (int x = 0; x < 16; x += 2) {
                for (int z = 0; z < 16; z += 2) {
                    Material m = chunk.getBlock(x, y, z).getType();
                    String n = m.name();
                    if (n.contains("STONE_BRICK") || n.contains("DEEPSLATE_BRICK") || Tag.WALLS.isTagged(m)) {
                        count += 2;
                        if (count >= 64) return count;
                    }
                }
            }
        }
        return count;
    }

    // ==================== COMMANDS & DIALOGS (/realm war) ====================

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        String myPolity = s.value("SELECT id FROM title WHERE seal=? ORDER BY parent IS NOT NULL, id LIMIT 1", actor);
        if (myPolity != null && s.politics.nation(myPolity) != null) myPolity = s.politics.nation(myPolity);

        if (a.length >= 2) {
            switch (a[1]) {
                case "declareform" -> {
                    require(myPolity != null, "须先执掌领邦印信方可正式宣战");
                    DiplomacyDesk.form(p, "颁布讨伐檄文 · 发动领土战役",
                            "可选理由：边境争端（需接壤）、商路破锁（需对方禁运本邦）、撤誓抗暴（需合法撤誓或封君暴政≥40）、帝国讨逆（讨伐受帝国禁令者）。",
                            "realm war declare " + myPolity,
                            List.of(
                                    new DiplomacyDesk.Field("target", "敌方领邦代号", "", 24),
                                    new DiplomacyDesk.Field("cb", "宣战理由（边境争端 / 商路破锁 / 撤誓抗暴 / 帝国讨逆）", "边境争端", 24)));
                    return;
                }
                case "declare" -> {
                    RealmService.usage(a.length >= 5, "war declare 本邦 敌邦 宣战理由");
                    int id = declareCampaign(a[2], a[3], actor, CasusBelli.parse(a[4]), realm.manors.register.season());
                    openWarDialog(p, id);
                    return;
                }
                case "occupy" -> {
                    RealmService.usage(a.length == 3, "war occupy 战役号");
                    require(myPolity != null, "须执掌参战领邦印信");
                    int warId = Integer.parseInt(a[2]);
                    // Verify battlefield superiority in 32-block radius around player
                    int friendlyPower = 1, enemyPower = 0;
                    for (Mannequin m : realm.world.getNearbyEntitiesByType(Mannequin.class, p.getLocation(), 32.0)) {
                        String cmd = m.getPersistentDataContainer().get(new NamespacedKey(realm.plugin, "retinue_commander"), PersistentDataType.STRING);
                        if (cmd == null) continue;
                        if (cmd.equals(actor)) friendlyPower += 2;
                        else if (areCommandersAtCampaignWar(actor, cmd)) enemyPower += 2;
                    }
                    for (Player other : realm.world.getNearbyPlayers(p.getLocation(), 32.0)) {
                        if (other != p && areCommandersAtCampaignWar(actor, other.getUniqueId().toString())) enemyPower += 2;
                    }
                    require(friendlyPower > enemyPower, "敌军守备兵力尚占优势（敌 " + enemyPower + " : 我 " + friendlyPower + "），请先在野战击溃守军！");
                    occupySector(warId, myPolity, cx, cz, realm.manors.register.season());
                    Bukkit.broadcast(Component.text("◆ 疆土易手：【" + s.title(myPolity).name() + "】攻占了区块 (" + cx + ", " + cz + ")！", NamedTextColor.GOLD));
                    openWarDialog(p, warId);
                    return;
                }
                case "fortify" -> {
                    String owner = s.owner(cx, cz);
                    require(owner != null && actor.equals(s.title(owner).seal()), "须由本区块持印领主核验城垣工事");
                    int masonry = scanChunkMasonryBlocks(p.getLocation().getChunk(), p.getLocation().getBlockY());
                    require(masonry >= 20, "本区块石砖与城墙垛口不足 20 块（当前 " + masonry + " 块），请砌筑实体石墙后再核验");
                    int tier = Math.min(3, masonry / 20);
                    boolean hasMortar = s.number("SELECT mortar_reinforced FROM chunk_fortification WHERE cx=? AND cz=?", cx, cz) > 0;
                    upgradeChunkFortification(cx, cz, tier, hasMortar);
                    SectorDefense sd = evaluateSectorDefense(cx, cz);
                    p.sendMessage("已核验本区石砌城垣（等级 " + tier + "）· 综合城防分 " + sd.totalScore()
                            + (sd.projectsZoc() ? "【已投射 3×3 要塞控制区 ZOC！】" : "（执海岸特产「海贝灰浆」潜行右键城墙，或增设铁栅门/粮窖/兵营满 40 分即可投射 ZOC）"));
                    openOverviewDialog(p);
                    return;
                }
                case "rebuild" -> {
                    int dev = chunkDevastation(cx, cz);
                    require(dev > 0, "当前区块未受战火焦土破坏（焦土度 0%）");
                    boolean usedHeartwood = false, usedMortar = false;
                    var inv = p.getInventory();
                    if (realm.resources != null) {
                        for (int i = 0; i < inv.getSize(); i++) {
                            ItemStack st = inv.getItem(i);
                            if (!usedHeartwood && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.STRUCTURAL_HEARTWOOD)) {
                                inv.setItem(i, st.getAmount() == 1 ? null : st.asQuantity(st.getAmount() - 1));
                                usedHeartwood = true;
                            } else if (!usedMortar && realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.LIME_MORTAR)) {
                                inv.setItem(i, st.getAmount() == 1 ? null : st.asQuantity(st.getAmount() - 1));
                                usedMortar = true;
                            }
                        }
                    }
                    if (!usedHeartwood) {
                        require(inv.contains(Material.OAK_LOG, 8) || inv.contains(Material.COBBLESTONE, 16),
                                "抚恤重建焦土需携带林区【栋梁硬木 ×1】（或原木 ×8 / 圆石 ×16；配海岸【海贝灰浆】重建效果翻倍）");
                        if (inv.contains(Material.OAK_LOG, 8)) inv.removeItem(new ItemStack(Material.OAK_LOG, 8));
                        else inv.removeItem(new ItemStack(Material.COBBLESTONE, 16));
                    }
                    int cut = 25 + (usedHeartwood ? 10 : 0) + (usedMortar ? 15 : 0);
                    int left = reconstructDevastation(cx, cz, cut);
                    p.sendMessage("已投入建材修缮焦土农田与屋舍 · 本区战火焦土度降至 " + left + "%！");
                    openOverviewDialog(p);
                    return;
                }
                case "peace" -> {
                    RealmService.usage(a.length == 4, "war peace 战役号 条款");
                    int warId = Integer.parseInt(a[2]);
                    settlePeace(warId, PeaceTerms.parse(a[3]), actor, realm.manors.register.season());
                    openWarDialog(p, warId);
                    return;
                }
                case "view" -> {
                    openWarDialog(p, Integer.parseInt(a[2]));
                    return;
                }
            }
        }
        openOverviewDialog(p);
    }

    private void openOverviewDialog(Player p) throws SQLException {
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        SectorDefense sd = evaluateSectorDefense(cx, cz);
        int dev = chunkDevastation(cx, cz);

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("脚下区块 (" + cx + ", " + cz + ") 综合城防分：" + sd.totalScore()
                + (sd.projectsZoc() ? "　【要塞控制区 ZOC 已激活（屏护周围 3×3 区块）】" : "　（未满 40 分，无 ZOC 屏护）")
                + "　｜　战火焦土度 " + dev + "%"));
        body.add(text("城防构成（平时建设直通战时防务）：铁栅城门 +" + sd.gateScore() + " ｜ 石墙与海贝灰浆 +" + sd.masonryScore()
                + " ｜ 地下密封粮窖耐围 +" + sd.granaryEndurance() + " ｜ 兵营与代诉官署 +" + sd.garrisonBonus()
                + " ｜ 铺装军道 +" + sd.roadLogisticsBonus()));
        body.add(text("""
            战役进行法则：
            1. 要塞控制区（ZOC）：任何城防分 ≥40 的边堡要塞将锁死周围 3×3 区块，敌军无法绕过边堡偷袭腹地或首都，必须正面攻坚破门！
            2. 战地车营（Wagenburg）与实物粮线：远征军须打通铺装道路，或在存粮木桶+点燃营火+至少6处木栅旁立战旗【潜行空手右键战旗】扎设战地粮营；一旦粮营被奇袭焚毁（+12战果），孤军伤害锐减 35% 且无法占领土地！"""));

        try (var q = s.sql("SELECT id,attacker,defender,casus_belli,warscore FROM campaign_war WHERE state='交战中' ORDER BY id DESC LIMIT 6");
             var r = q.executeQuery()) {
            boolean any = false;
            while (r.next()) {
                any = true;
                int id = r.getInt(1);
                String att = s.safeTitleName(r.getString(2), r.getString(2));
                String def = s.safeTitleName(r.getString(3), r.getString(3));
                CasusBelli cb = CasusBelli.parse(r.getString(4));
                int ws = r.getInt(5);
                body.add(text("战役 #" + id + " 【" + cb.label + "】 " + att + " ⚔ " + def + "　｜　战果分 " + (ws >= 0 ? "+" : "") + ws));
                buttons.add(command("战局与占领 · #" + id, "realm war view " + id));
            }
            if (!any) body.add(text("当前帝国境内暂无全面领土战役。"));
        }

        buttons.add(command("核验脚下石墙城防", "realm war fortify"));
        if (dev > 0) buttons.add(command("投入硬木灰浆重建焦土", "realm war rebuild"));
        buttons.add(command("颁布檄文 · 发动战役", "realm war declareform"));
        buttons.add(command("连队军团与民兵动员", "realm retinue"));
        buttons.add(command("城门与攻城器械", "realm siege"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "领土战役、要塞控制区与粮道", body, List.of(), buttons, 2);
    }

    private void openWarDialog(Player p, int warId) throws SQLException {
        WarSummary w = getWar(warId);
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        String actor = p.getUniqueId().toString();
        String myPolity = s.value("SELECT id FROM title WHERE seal=? ORDER BY parent IS NOT NULL, id LIMIT 1", actor);
        if (myPolity != null && s.politics.nation(myPolity) != null) myPolity = s.politics.nation(myPolity);

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("战役 #" + w.id() + " · 【" + w.cb().label + "】　状态：" + w.state()
                + "　｜　战果分：" + (w.warscore() >= 0 ? "+" : "") + w.warscore() + "（正分利攻方，负分利守方）"));
        body.add(text("攻方主盟：" + s.title(w.attacker()).name() + "　⚔　守方主盟：" + s.title(w.defender()).name()));
        if (w.outcome() != null) body.add(text("议和结果：" + w.outcome()));

        int occCount = s.number("SELECT count(*) FROM campaign_occupation WHERE war_id=?", warId);
        int campCount = s.number("SELECT count(*) FROM campaign_camp WHERE war_id=? AND intact=1", warId);
        boolean supplied = myPolity == null || hasActiveSupplyLine(warId, myPolity, cx, cz);
        body.add(text("当前已占领区块：" + occCount + " 处　｜　前线完好战地车营：" + campCount
                + " 座　｜　你所在位置粮道：" + (supplied ? "畅通（战力 100%）" : "断绝（孤军惩罚 -35%）")));

        if ("交战中".equals(w.state())) {
            buttons.add(command("夺占脚下敌境区块 (" + cx + "," + cz + ")", "realm war occupy " + warId));
            buttons.add(command("议和 · 白和罢兵 (0分)", "realm war peace " + warId + " WHITE_PEACE"));
            buttons.add(command("议和 · 赔款并破除禁运 (±25分)", "realm war peace " + warId + " OPEN_TRADE_REPARATIONS"));
            buttons.add(command("议和 · 割让占领边区 (±40分)", "realm war peace " + warId + " ANNEX_BORDER"));
            buttons.add(command("议和 · 城下之盟 (±75分)", "realm war peace " + warId + " SUBJUGATE_OR_LIBERATE"));
        }
        buttons.add(command("返回战役总览", "realm war"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "战役军情 · #" + warId, body, List.of(), buttons, 2);
    }
}
