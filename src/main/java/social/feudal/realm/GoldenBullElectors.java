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
 * The Golden Bull of 1356 (金玺诏书 · 七大选帝侯院 Kurfürstenkollegium) &
 * Inter-Dynastic Marriage / Extinction Succession Claim Generator (王朝联姻与绝嗣继承宣称权).
 */
public final class GoldenBullElectors {
    public enum ElectorSeat {
        ARCHCHANCELLOR_GERMANY("日耳曼大书库长（教会选侯）", true),
        ARCHCHANCELLOR_ITALY("意大利大书库长（教会选侯）", true),
        ARCHCHANCELLOR_BURGUNDY("勃艮第大书库长（教会选侯）", true),
        COUNT_PALATINE("莱茵行宫伯爵（世俗选侯）", false),
        MARGRAVE_BRANDENBURG("东境边疆藩侯（世俗选侯）", false),
        ARCHMARSHAL_DUKE("帝国大元帅（世俗选侯）", false),
        CUPBEARER_REALM("帝国大酒政（世俗选侯）", false);

        public final String label;
        public final boolean ecclesiastical;
        ElectorSeat(String label, boolean ecclesiastical) {
            this.label = label;
            this.ecclesiastical = ecclesiastical;
        }
    }

    public record ElectoralResult(boolean emperorCrowned, String winnerPolity, String winnerSeal,
                                  int votesForWinner, int majorityNeeded, int disbursedBribeSilver) {}

    private final RealmStore s;
    private final RealmService realm;

    public GoldenBullElectors(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        initTables();
    }

    private void initTables() throws SQLException {
        s.update("""
            CREATE TABLE IF NOT EXISTS elector_seat(
              seat_code TEXT PRIMARY KEY,
              ecclesiastical INTEGER NOT NULL,
              polity TEXT NOT NULL,
              voted_candidate TEXT)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS electoral_bribe_escrow(
              id INTEGER PRIMARY KEY,
              candidate_polity TEXT NOT NULL,
              target_seat TEXT NOT NULL,
              escrow_silver INTEGER NOT NULL,
              paid_out INTEGER NOT NULL DEFAULT 0,
              UNIQUE(candidate_polity, target_seat))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS dynastic_claim(
              id INTEGER PRIMARY KEY,
              claimant_polity TEXT NOT NULL,
              target_polity TEXT NOT NULL,
              basis TEXT NOT NULL,
              created_season INTEGER NOT NULL,
              active INTEGER NOT NULL DEFAULT 1,
              UNIQUE(claimant_polity, target_polity))""");
    }

    /** Assigns or initializes a Golden Bull Prince-Elector Seat to an Imperial Estate polity. */
    public void assignElectorSeat(ElectorSeat seat, String polity) throws SQLException {
        require(s.politics.imperial(polity), "选帝侯金玺席位仅授予神圣罗马帝国体制内直属诸侯");
        s.update("""
            INSERT INTO elector_seat(seat_code, ecclesiastical, polity, voted_candidate)
            VALUES(?,?,?,NULL)
            ON CONFLICT(seat_code) DO UPDATE SET polity=excluded.polity""",
                seat.name(), seat.ecclesiastical ? 1 : 0, polity);
    }

    public void bootstrapDefaultSevenSeats() throws SQLException {
        if (s.number("SELECT count(*) FROM elector_seat") > 0) return;
        var imperials = new ArrayList<RealmStore.Title>();
        for (var t : s.titles()) {
            if ((t.parent() == null || "crown".equals(t.parent())) && s.politics.imperial(t.id())) {
                imperials.add(t);
            }
        }
        if (imperials.isEmpty()) return;
        ElectorSeat[] all = ElectorSeat.values();
        for (int i = 0; i < Math.min(all.length, imperials.size()); i++) {
            assignElectorSeat(all[i], imperials.get(i).id());
        }
    }

    /** Escrows a campaign silver/bill pledge from an Imperial candidate to a specific Elector Seat. */
    public void pledgeElectoralEscrow(String candidatePolity, String actor, ElectorSeat targetSeat, int silverAmount) throws SQLException {
        require(silverAmount >= 12, "助选承兑礼金至少须 12 枚银币");
        require(actor.equals(s.title(candidatePolity).seal()), "须由皇位候选诸侯持印君主签发助选汇票");
        require(s.politics.imperial(candidatePolity), "仅神圣帝国诸侯可竞逐罗马人民的国王与皇帝宝座");
        s.update("""
            INSERT INTO electoral_bribe_escrow(candidate_polity, target_seat, escrow_silver, paid_out)
            VALUES(?,?,?,0)
            ON CONFLICT(candidate_polity, target_seat)
            DO UPDATE SET escrow_silver = electoral_bribe_escrow.escrow_silver + excluded.escrow_silver, paid_out=0""",
                candidatePolity, targetSeat.name(), silverAmount);
    }

    /**
     * Casts an official Golden Bull Electoral Vote. Once any candidate achieves an absolute majority
     * of active Elector seats (4 of 7 when full), crowns the new Holy Roman Emperor, activates any
     * pledged Wahlkapitulation, settles escrowed electoral silver, and triggers firstReign()!
     */
    public ElectoralResult castGoldenBullVote(String electorActor, ElectorSeat seat, String candidatePolity) throws SQLException {
        String seatPolity = s.value("SELECT polity FROM elector_seat WHERE seat_code=?", seat.name());
        require(seatPolity != null, "该选帝侯席位尚未册封诸侯");
        require(electorActor.equals(s.title(seatPolity).seal()), "仅该选帝侯领邦的现任持印人可投下金玺选票");
        require(s.politics.imperial(candidatePolity), "皇位候选人须为神圣帝国领邦");

        s.update("UPDATE elector_seat SET voted_candidate=? WHERE seat_code=?", candidatePolity, seat.name());

        int totalSeats = s.number("SELECT count(*) FROM elector_seat");
        int majority = (totalSeats / 2) + 1;
        int votes = s.number("SELECT count(*) FROM elector_seat WHERE voted_candidate=?", candidatePolity);

        if (votes >= majority) {
            String winnerSeal = s.title(candidatePolity).seal();
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='crown'", winnerSeal, winnerSeal);
            // Permanently purge pre-Emperor system bootstrap market quotes upon player Emperor coronation!
            s.politics.firstReign();

            // Activate pledged Wahlkapitulation if registered
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='wahlkapitulation'") != null
                    && s.number("SELECT count(*) FROM wahlkapitulation WHERE candidate_polity=?", candidatePolity) > 0) {
                s.update("DELETE FROM active_wahlkapitulation");
                s.update("""
                    INSERT INTO active_wahlkapitulation(emperor_polity, guarantee_coinage, cap_authority, oath)
                    SELECT candidate_polity, guarantee_coinage, cap_authority, oath
                    FROM wahlkapitulation WHERE candidate_polity=?""", candidatePolity);
            }

            // Disburse escrowed electoral silver to Electors who voted for the winning Emperor!
            int disbursed = s.number("""
                SELECT coalesce(sum(e.escrow_silver), 0)
                FROM electoral_bribe_escrow e
                JOIN elector_seat s ON s.seat_code = e.target_seat
                WHERE e.candidate_polity=? AND s.voted_candidate=? AND e.paid_out=0""",
                    candidatePolity, candidatePolity);
            s.update("""
                UPDATE electoral_bribe_escrow SET paid_out=1
                WHERE candidate_polity=? AND target_seat IN (
                  SELECT seat_code FROM elector_seat WHERE voted_candidate=?)""",
                    candidatePolity, candidatePolity);
            // Reset ballot box for next imperial succession
            s.update("UPDATE elector_seat SET voted_candidate=NULL");

            return new ElectoralResult(true, candidatePolity, winnerSeal, votes, majority, disbursed);
        }
        return new ElectoralResult(false, candidatePolity, s.title(candidatePolity).seal(), votes, majority, 0);
    }

    // =========================================================================
    // PART 2: DYNASTIC MARRIAGE & EXTINCTION CLAIM GENERATOR -> CasusBelli.DYNASTIC_CLAIM
    // =========================================================================
    public boolean hasActiveDynasticClaim(String claimantPolity, String targetPolity) throws SQLException {
        return s.number("SELECT count(*) FROM dynastic_claim WHERE claimant_polity=? AND target_polity=? AND active=1",
                claimantPolity, targetPolity) > 0;
    }

    /**
     * Forges a lawful Dynastic Succession Claim (`CasusBelli.DYNASTIC_CLAIM`) whenever:
     * 1. There is a recorded inter-family marriage (`family_match`) linking claimant & target rulers, OR
     * 2. Target polity's office is in vacancy/regency (`待任` / `npc-`) or has zero male heirs, OR
     * 3. Claimant & target hold a joint inheritance compact (`Gesamthand` / `pact`).
     */
    public int claimDynasticSuccession(String claimantPolity, String targetPolity, String actor, int currentSeason) throws SQLException {
        require(!claimantPolity.equals(targetPolity), "不可对本邦自身主张继承宣称");
        var clm = s.title(claimantPolity);
        var tgt = s.title(targetPolity);
        require(actor.equals(clm.seal()), "须由主张宣称领邦的持印君主提交王朝谱系诉状");

        String basis = null;
        if (tgt.seal() == null || tgt.seal().equals(Succession.VACANT) || tgt.seal().startsWith("npc-")) {
            basis = "目标邦君位悬虚或处于摄政绝嗣危机";
        }
        if (basis == null && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='family_match'") != null
                && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='family'") != null) {
            int fA = s.number("SELECT id FROM family WHERE account=? AND ended IS NULL", clm.seal());
            int fB = s.number("SELECT id FROM family WHERE account=? AND ended IS NULL", tgt.seal());
            if (fA > 0 && fB > 0) {
                int mar = s.number("""
                    SELECT count(*) FROM family_match m
                    JOIN kin ka ON ka.id = m.a JOIN kin kb ON kb.id = m.b
                    WHERE ((ka.family=? AND kb.family=?) OR (ka.family=? AND kb.family=?))
                      AND m.state IN ('议婚','已婚')""", fA, fB, fB, fA);
                if (mar > 0) basis = "两家存有合法跨邦联姻血亲盟约";
            }
        }
        if (basis == null && s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='pact'") != null) {
            if (s.number("SELECT count(*) FROM pact WHERE id=? AND (proposer=? OR partner=?)",
                    targetPolity, clm.seal(), clm.seal()) > 0) {
                basis = "存有联手受封与互继盟书 (Gesamthand)";
            }
        }
        require(basis != null, "缺乏合法王朝宣称依据：须与目标邦统治家族缔有跨邦婚约、互继盟书，或趁目标邦绝嗣悬虚时主张");

        String finalBasis = basis;
        s.update("""
            INSERT INTO dynastic_claim(claimant_polity, target_polity, basis, created_season, active)
            VALUES(?,?,?,?,1)
            ON CONFLICT(claimant_polity, target_polity) DO UPDATE SET basis=excluded.basis, active=1""",
                claimantPolity, targetPolity, finalBasis, currentSeason);
        return s.number("SELECT id FROM dynastic_claim WHERE claimant_polity=? AND target_polity=?", claimantPolity, targetPolity);
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        bootstrapDefaultSevenSeats();
        String actor = p.getUniqueId().toString();
        if (a.length >= 4 && a[1].equalsIgnoreCase("vote")) {
            ElectorSeat seat = ElectorSeat.valueOf(a[2].toUpperCase(Locale.ROOT));
            ElectoralResult res = castGoldenBullVote(actor, seat, a[3]);
            if (res.emperorCrowned()) {
                Bukkit.broadcast(Component.text("◆ 金玺诏书大选结果：【" + s.title(res.winnerPolity()).name()
                        + "】获 " + res.votesForWinner() + "/" + res.majorityNeeded()
                        + " 席选帝侯金玺推戴，正式加冕为神圣罗马皇帝！（助选托管礼金已交割 " + res.disbursedBribeSilver()
                        + " 银，全服初始暂参物价永久废止）", NamedTextColor.GOLD));
            } else {
                p.sendMessage(Component.text("◆ 已投下【" + seat.label + "】金玺选票予 "
                        + s.title(a[3]).name() + "（当前得票 " + res.votesForWinner() + "/" + res.majorityNeeded() + "）", NamedTextColor.YELLOW));
            }
            return;
        }
        if (a.length >= 4 && a[1].equalsIgnoreCase("claim")) {
            int season = s.number("SELECT coalesce((SELECT v FROM setting WHERE k='season'), 1)");
            claimDynasticSuccession(a[2], a[3], actor, season);
            p.sendMessage(Component.text("◆ 帝国纹章院已核准【" + s.title(a[2]).name() + "】对【"
                    + s.title(a[3]).name() + "】的合法王朝继承宣称权！现可在 /realm war 中以【王朝宣称】正式兴兵。", NamedTextColor.GOLD));
            return;
        }
        openElectorDialog(p);
    }

    public void openElectorDialog(Player p) throws SQLException {
        bootstrapDefaultSevenSeats();
        var body = new ArrayList<DialogBody>();
        body.add(text("《1356 金玺诏书 (Goldene Bulle)》宪制：帝国皇位由三教会选帝侯与四世俗选帝侯过半数推举产生；候选人可向选侯托管助选汇票并签署《选举敕约》。"));

        var seatLines = new ArrayList<String>();
        try (var q = s.sql("SELECT seat_code, polity, voted_candidate FROM elector_seat ORDER BY ecclesiastical DESC, seat_code");
             var r = q.executeQuery()) {
            while (r.next()) {
                ElectorSeat es = ElectorSeat.valueOf(r.getString(1));
                String pName = s.title(r.getString(2)).name();
                String v = r.getString(3);
                seatLines.add("• " + es.label + "：" + pName + (v == null ? "（待投票）" : " → 已投【" + s.title(v).name() + "】"));
            }
        }
        if (!seatLines.isEmpty()) body.add(text(String.join("\n", seatLines)));

        var buttons = new ArrayList<ActionButton>();
        try (var q = s.sql("SELECT seat_code, polity FROM elector_seat"); var r = q.executeQuery()) {
            while (r.next()) {
                String sc = r.getString(1);
                String pol = r.getString(2);
                if (p.getUniqueId().toString().equals(s.title(pol).seal())) {
                    buttons.add(command("以【" + s.title(pol).name() + "】选侯自荐投票", "realm electors vote " + sc + " " + pol));
                }
            }
        }
        buttons.add(command("家族婚书与跨邦联姻", "realm family"));
        buttons.add(command("领土战役与王朝宣称战", "realm war"));
        buttons.add(command("帝国宪制生态与绝罚", "realm ecology"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "金玺诏书 · 七选帝侯院与王朝宣称", body, List.of(), buttons, 2);
    }
}
