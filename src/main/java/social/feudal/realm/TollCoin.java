package social.feudal.realm;

import org.bukkit.event.Listener;
import org.bukkit.event.EventHandler;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.block.Crafter;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import static social.feudal.realm.RealmStore.require;

enum TollCoin {
    GOLD("金弗罗林"), SILVER("银币");
    static final int SILVER_PER_GOLD = 12;
    private static final NamespacedKey SILVER_MARK = new NamespacedKey("feudalsurvey", "silver_coin");
    private static final NamespacedKey GOLD_COIN_MARK = new NamespacedKey("feudalsurvey", "gold_florin");
    final String label;

    TollCoin(String label) { this.label = label; }

    static TollCoin parse(String input) {
        return switch (input) {
            case "金", "金粒", "金弗罗林", "GOLD" -> GOLD;
            case "银", "银币", "SILVER" -> SILVER;
            default -> throw new IllegalArgumentException("币种请选择金或银");
        };
    }

    ItemStack stack(int amount) {
        if (this == GOLD) {
            var g = new ItemStack(Material.GOLD_NUGGET, amount);
            g.editMeta(m -> {
                m.displayName(Component.text("帝国金弗罗林", NamedTextColor.GOLD));
                m.getPersistentDataContainer().set(GOLD_COIN_MARK, PersistentDataType.BYTE, (byte) 1);
            });
            return g;
        }
        var coin = new ItemStack(Material.IRON_NUGGET, amount);
        coin.editMeta(m -> {
            m.displayName(Component.text("银币"));
            m.getPersistentDataContainer().set(SILVER_MARK, PersistentDataType.BYTE, (byte) 1);
        });
        return coin;
    }

    private static boolean containsMintedCoin(ItemStack[] ingredients) {
        for (var item : ingredients) {
            if (item == null || !item.hasItemMeta()) continue;
            var pdc = item.getItemMeta().getPersistentDataContainer();
            if (pdc.has(SILVER_MARK, PersistentDataType.BYTE) || pdc.has(GOLD_COIN_MARK, PersistentDataType.BYTE)) {
                return true;
            }
        }
        return false;
    }

    static final class Crafting implements Listener {
        @EventHandler public void prepare(PrepareItemCraftEvent e) {
            if (containsMintedCoin(e.getInventory().getMatrix())) e.getInventory().setResult(null);
        }
        @EventHandler(ignoreCancelled = true) public void craft(CraftItemEvent e) {
            if (containsMintedCoin(e.getInventory().getMatrix())) e.setCancelled(true);
        }
        @EventHandler(ignoreCancelled = true) public void machine(CrafterCraftEvent e) {
            if (e.getBlock().getState() instanceof Crafter crafter &&
                    containsMintedCoin(crafter.getSnapshotInventory().getContents())) e.setCancelled(true);
        }
    }

    static void exchange(Player p, TollCoin desired) {
        var inv = p.getInventory();
        var hand = inv.getItemInMainHand();
        var srcCoin = desired == SILVER ? GOLD : SILVER;
        var price = desired == SILVER ? GOLD.stack(1) : SILVER.stack(SILVER_PER_GOLD);
        var change = desired == SILVER ? SILVER.stack(SILVER_PER_GOLD) : GOLD.stack(1);
        require(hand.isSimilar(price) && hand.getAmount() >= price.getAmount(),
                "主手须持有 " + price.getAmount() + " 枚经【诸侯铸币局】压印的法定【" + srcCoin.label + "】（原版未铸金粒不可直接充当法定货币，请前往铸币局 /realm mint）");
        if (hand.getAmount() == price.getAmount()) { inv.setItemInMainHand(change); return; }
        require(inv.firstEmpty() >= 0, "请空出一个背包格接收兑换的货币");
        inv.setItemInMainHand(hand.asQuantity(hand.getAmount() - price.getAmount()));
        inv.addItem(change);
    }
}
