package social.feudal.realm;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ManufacturesAndFloatingMarketTest {
    @TempDir Path tmp;
    private static final String PLAYER_EMPEROR = "00000000-0000-0000-0000-000000000301";
    private static final String MERCHANT_A = "00000000-0000-0000-0000-000000000302";
    private static final String MERCHANT_B = "00000000-0000-0000-0000-000000000303";

    @Test void allTwelveSecondaryManufacturesAreStackableAndPossessDualDevAndMilitaryFunctions() {
        var all = RegionalResourceOverhaul.SpecialtyGood.values();
        assertEquals(12, all.length);
        for (var g : all) {
            assertNotNull(g.baseMaterial);
            assertFalse(g.baseMaterial.name().contains("HORSE_ARMOR") || g.baseMaterial.name().endsWith("_SWORD"),
                    g.label + " must use a 64-stackable commodity base material");
            assertNotNull(g.recipeNote);
            assertTrue(g.devNote.startsWith("内政："), g.label + " missing development function");
            assertTrue(g.milNote.startsWith("军事："), g.label + " missing military function");
            assertEquals(g, RegionalResourceOverhaul.SpecialtyGood.byLabel(g.label));
        }
    }

    @Test void regencyBootstrapQuotesYieldToPlayerStallsAndArePermanentlyPurgedWhenPlayerBecomesEmperor() throws Exception {
        try (var s = new RealmStore(tmp.resolve("floating_economy.sqlite"))) {
            // 1. Initialize server under NPC Regency ("npc-皇廷署理" holds 'crown', no player Emperor yet)
            s.initialize("world", 0, 0, "npc-皇廷署理");
            new MarketBids(s);
            var res = new RegionalResourceOverhaul(s, null);

            assertFalse(res.isPlayerEmperorSeated());
            assertTrue(s.number("SELECT count(*) FROM market_bootstrap_quote") >= 20);

            // With zero player stalls, pre-Emperor temporary bootstrap quote is available
            var bootQuote = res.discoverMarketQuote("精锻钢锭");
            assertEquals(RegionalResourceOverhaul.QuoteMode.PRE_EMPEROR_BOOTSTRAP, bootQuote.mode());
            assertNotNull(bootQuote.silverPerUnit());

            // 2. As soon as a player stall posts an order for '精锻钢锭', live price immediately switches to PLAYER_FLOATING!
            s.update("INSERT INTO stall VALUES('forge_mart', ?, '铁砧商栈', 16, 64, 16)", MERCHANT_A);
            // Sell 4x Tempered Steel for 36 Silver -> 9.0 Silver/unit
            s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(1,'forge_mart','精锻钢锭',4,36,5,'SILVER',1,0)");
            var liveStallQuote = res.discoverMarketQuote("精锻钢锭");
            assertEquals(RegionalResourceOverhaul.QuoteMode.PLAYER_FLOATING, liveStallQuote.mode());
            assertEquals(9.0, liveStallQuote.silverPerUnit(), 0.01);

            // Another player settles a fixed-price trade at 32 Silver for 4 units (8.0 Silver/unit) -> floating blends settled & book!
            s.update("INSERT INTO bid(id,stall,goods,lot,price,remaining,currency,ask,floating) VALUES(2,'forge_mart','精锻钢锭',4,32,5,'SILVER',1,0)");
            s.update("INSERT INTO trade(id,bid,seller,paid) VALUES('tx1',2,?,32)", MERCHANT_B);
            var blended = res.discoverMarketQuote("精锻钢锭");
            assertEquals(RegionalResourceOverhaul.QuoteMode.PLAYER_FLOATING, blended.mode());
            assertEquals(1, blended.settledSamples());
            assertEquals(8.0, blended.silverPerUnit(), 0.01);

            // 3. A player ascends to the Imperial Throne ('crown') -> ALL bootstrap reference quotes are PERMANENTLY DELETED!
            s.update("UPDATE title SET lawful=?, seal=? WHERE id='crown'", PLAYER_EMPEROR, PLAYER_EMPEROR);
            s.politics.firstReign();

            assertTrue(res.isPlayerEmperorSeated());
            assertEquals(0, s.number("SELECT count(*) FROM market_bootstrap_quote"),
                    "All temporary system bootstrap prices must be wiped once a player becomes Emperor");

            // Unlisted good ('修院草药膏') now has ZERO system price (pure free market awaiting first player stall)
            var unquoted = res.discoverMarketQuote("修院草药膏");
            assertEquals(RegionalResourceOverhaul.QuoteMode.FREE_UNQUOTED, unquoted.mode());
            assertNull(unquoted.silverPerUnit());

            // Player-quoted good ('精锻钢锭') continues floating purely on player stall settlements & order book!
            var postEmperorSteel = res.discoverMarketQuote("精锻钢锭");
            assertEquals(RegionalResourceOverhaul.QuoteMode.PLAYER_FLOATING, postEmperorSteel.mode());
            assertEquals(8.0, postEmperorSteel.silverPerUnit(), 0.01);
        }
    }
}
