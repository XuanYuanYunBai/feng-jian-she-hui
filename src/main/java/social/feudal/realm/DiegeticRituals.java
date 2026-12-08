package social.feudal.realm;

import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Diegetic, zero-menu face-to-face medieval rituals between players in the 3D world:
 * 1. Kneeling Homage & Sword/Banner/Scepter Investiture (屈膝呈誓与按剑/授旗/权杖受礼) at the liege's seat
 * 2. Throwing Down the Iron Gauntlet / Delivering Absagebrief (掷铁护手/递绝交书行使合法撤誓 Diffidatio)
 * 3. Direct Hand-to-Hand Coin & Sealed Purse Handover (当面交银与封银交割)
 * 4. Manor Hearth Mead/Provisions Toast (炉火碰杯欢宴结谊，提振随从与自身士气)
 */
public final class DiegeticRituals implements Listener {
    private record KneelOffer(UUID vassalId, String fiefId, long expiresAtMillis) {}

    private final RealmService realm;
    private final RealmStore s;
    private final Map<UUID, KneelOffer> pendingKneels = new HashMap<>();

    public DiegeticRituals(RealmService realm) {
        this.realm = realm;
        this.s = realm.store;
        Bukkit.getPluginManager().registerEvents(this, realm.plugin);
    }

    private boolean isInvestitureInsignia(Material m) {
        return m.name().endsWith("_SWORD") || Tag.BANNERS.isTagged(m) || m == Material.BLAZE_ROD;
    }

    private boolean isGauntletOrWrit(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Material m = stack.getType();
        return m == Material.CHAINMAIL_CHESTPLATE || m == Material.IRON_BOOTS
                || m == Material.WRITTEN_BOOK || m == Material.WRITABLE_BOOK;
    }

    private boolean isFeastDrinkOrMeat(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (realm.climate != null && realm.climate.isPreservedRation(stack)) return true;
        return stack.getType() == Material.HONEY_BOTTLE || stack.getType() == Material.COOKED_BEEF
                || stack.getType() == Material.COOKED_MUTTON;
    }

    private boolean nearLitHearth(Location loc) {
        Block center = loc.getBlock();
        for (int dx = -4; dx <= 4; dx++) for (int dy = -1; dy <= 2; dy++) for (int dz = -4; dz <= 4; dz++) {
            Block b = center.getRelative(dx, dy, dz);
            if ((b.getType() == Material.CAMPFIRE || b.getType() == Material.SOUL_CAMPFIRE)
                    && b.getBlockData() instanceof Campfire cf && cf.isLit()) {
                return true;
            }
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerToPlayerInteract(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player actor = e.getPlayer();
        if (actor.getWorld() != realm.world) return;
        try { if (!s.ready()) return; } catch (SQLException ex) { return; }

        if (e.getRightClicked() instanceof Mannequin envoy && actor.isSneaking()
                && isGauntletOrWrit(actor.getInventory().getItemInMainHand())) {
            try {
                int cx = envoy.getLocation().getBlockX() >> 4, cz = envoy.getLocation().getBlockZ() >> 4;
                for (var t : s.titles()) {
                    if (t.parent() == null || !actor.getUniqueId().toString().equals(t.seal())) continue;
                    var liege = s.title(t.parent());
                    if (liege.x() == cx && liege.z() == cz && !Succession.isPlayer(liege.seal())) {
                        performGauntletDiffidatio(actor, null, t.id(), liege);
                        e.setCancelled(true);
                        return;
                    }
                }
            } catch (Exception ex) {
                actor.sendActionBar(Component.text(ex.getMessage()));
            }
            return;
        }

        if (!(e.getRightClicked() instanceof Player target)) return;
        ItemStack hand = actor.getInventory().getItemInMainHand();
        String actorId = actor.getUniqueId().toString();
        String targetId = target.getUniqueId().toString();

        try {
            // 1. Liege accepting a kneeling vassal's homage by touching their shoulder with Sword, Banner, or Royal Scepter!
            KneelOffer offer = pendingKneels.get(actor.getUniqueId());
            if (offer != null && offer.vassalId().equals(target.getUniqueId())
                    && System.currentTimeMillis() <= offer.expiresAtMillis() && isInvestitureInsignia(hand.getType())) {
                e.setCancelled(true);
                pendingKneels.remove(actor.getUniqueId());
                var bond = realm.fealty.ledger.bond(offer.fiefId());
                var cur = realm.fealty.ledger.current(bond);
                if (cur.id() == 0) {
                    realm.fealty.ledger.sign(offer.fiefId(), targetId, bond.vassal(), bond.ruler(), 0);
                    cur = realm.fealty.ledger.current(bond);
                }
                if ("待受誓".equals(cur.state())) {
                    realm.fealty.ledger.sign(offer.fiefId(), actorId, bond.vassal(), bond.ruler(), cur.id());
                }
                actor.swingMainHand();
                Location mid = actor.getLocation().add(target.getLocation()).multiply(0.5).add(0, 1.2, 0);
                realm.world.spawnParticle(Particle.TOTEM_OF_UNDYING, mid, 28, 0.35, 0.4, 0.35, 0.08);
                realm.world.playSound(mid, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.85f, 1.15f);
                String riteKind = hand.getType() == Material.BLAZE_ROD ? "执金权杖授以教领俗权（Zepterlehen）"
                        : (Tag.BANNERS.isTagged(hand.getType()) ? "授以诸侯纹章旗（Fahnenlehen）" : "按剑受礼");
                Component msg = Component.text("◆ 效忠礼成：" + realm.display(targetId) + " 屈膝奉手，"
                        + realm.display(actorId) + " " + riteKind + "，确立【" + bond.fief().name() + "】君臣誓约！", NamedTextColor.GOLD);
                for (Player witness : realm.world.getNearbyPlayers(mid, 24)) witness.sendMessage(msg);
                return;
            }

            // 2. Vassal crouching barehanded at Liege's seat -> Kneeling Commendation (屈膝奉手礼)!
            if (actor.isSneaking() && hand.isEmpty()) {
                int cx = actor.getLocation().getBlockX() >> 4, cz = actor.getLocation().getBlockZ() >> 4;
                for (var t : s.titles()) {
                    if (t.parent() == null || !actorId.equals(t.seal())) continue;
                    var liege = s.title(t.parent());
                    if (targetId.equals(liege.seal()) && liege.x() == cx && liege.z() == cz) {
                        var bond = realm.fealty.ledger.bond(t.id());
                        if (bond.ready() && !"已受誓".equals(realm.fealty.ledger.current(bond).state())) {
                            e.setCancelled(true);
                            pendingKneels.put(target.getUniqueId(), new KneelOffer(actor.getUniqueId(), t.id(), System.currentTimeMillis() + 20_000L));
                            Location mid = actor.getLocation().add(0, 1.0, 0);
                            realm.world.spawnParticle(Particle.END_ROD, mid, 14, 0.25, 0.25, 0.25, 0.02);
                            realm.world.playSound(mid, Sound.BLOCK_BELL_RESONATE, 0.8f, 1.2f);
                            actor.sendActionBar(Component.text("你向封君 " + realm.display(targetId) + " 屈膝奉手呈献【" + t.name() + "】效忠誓言"));
                            target.sendMessage(Component.text("◆ " + realm.display(actorId) + " 在你面前屈膝呈誓（" + t.name()
                                    + "）！请于 20 秒内手持佩剑、纹章旗或金权杖（烈焰棒）右键其肩部完成受誓礼！", NamedTextColor.GOLD));
                            return;
                        }
                    }
                }
            }

            // 3. Throwing Down the Iron Gauntlet / Absagebrief -> Physical Diffidatio!
            if (actor.isSneaking() && isGauntletOrWrit(hand) && realm.contracts != null) {
                for (var t : s.titles()) {
                    if (t.parent() == null || !actorId.equals(t.seal())) continue;
                    var liege = s.title(t.parent());
                    if (targetId.equals(liege.seal())) {
                        e.setCancelled(true);
                        performGauntletDiffidatio(actor, target, t.id(), liege);
                        return;
                    }
                }
            }

            // 4. Direct Hand-to-Hand Coin / Purse Payment
            if (actor.isSneaking() && (hand.isSimilar(TollCoin.SILVER.stack(1)) || hand.isSimilar(TollCoin.GOLD.stack(1))
                    || (hand.hasItemMeta() && (hand.getItemMeta().getPersistentDataContainer().has(new NamespacedKey(realm.plugin, "estate_cash"))
                    || hand.getItemMeta().getPersistentDataContainer().has(new NamespacedKey(realm.plugin, "family_purse")))))) {
                e.setCancelled(true);
                if (target.getInventory().firstEmpty() < 0) {
                    actor.sendActionBar(Component.text("对方行囊已满，无法当面接收钱袋"));
                    return;
                }
                boolean isSilver = hand.isSimilar(TollCoin.SILVER.stack(1));
                boolean isGold = hand.isSimilar(TollCoin.GOLD.stack(1));
                int transferCount = (isSilver || isGold) ? Math.min(hand.getAmount(), 12) : 1;
                ItemStack gift = hand.asQuantity(transferCount);
                target.getInventory().addItem(gift);
                actor.getInventory().setItemInMainHand(hand.getAmount() == transferCount ? null : hand.asQuantity(hand.getAmount() - transferCount));
                actor.swingMainHand();
                realm.world.playSound(target.getLocation(), Sound.ITEM_ARMOR_EQUIP_GOLD, 0.9f, 1.3f);
                String label = isSilver ? (transferCount + " 枚银币") : isGold ? (transferCount + " 枚金粒") : "封缄银包";
                actor.sendActionBar(Component.text("当面点交 " + label + " 予 " + realm.display(targetId)));
                target.sendActionBar(Component.text("当面收讫 " + realm.display(actorId) + " 递交之 " + label));
                return;
            }

            // 5. Manor Hearth Feast & Mead Toast
            if (!actor.isSneaking() && isFeastDrinkOrMeat(hand) && isFeastDrinkOrMeat(target.getInventory().getItemInMainHand())
                    && nearLitHearth(actor.getLocation())) {
                e.setCancelled(true);
                if (actor.hasCooldown(hand.getType())) return;
                actor.setCooldown(hand.getType(), 100);
                for (Player reveler : List.of(actor, target)) {
                    reveler.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 240, 0, false, true, true));
                    reveler.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 1200, 0, false, true, true));
                    reveler.setFoodLevel(Math.min(20, reveler.getFoodLevel() + 4));
                }
                if (realm.retinues != null) {
                    realm.retinues.boostNearbyMorale(actor.getLocation(), 16.0);
                }
                Location mid = actor.getLocation().add(target.getLocation()).multiply(0.5).add(0, 1.3, 0);
                realm.world.spawnParticle(Particle.HEART, mid, 6, 0.3, 0.25, 0.3);
                realm.world.playSound(mid, Sound.ENTITY_GENERIC_DRINK, 1.0f, 1.05f);
                actor.sendActionBar(Component.text("炉火欢宴 · 与 " + realm.display(targetId) + " 举杯共饮，士气大振！"));
                target.sendActionBar(Component.text("炉火欢宴 · 与 " + realm.display(actorId) + " 举杯共饮，士气大振！"));
            }
        } catch (IllegalArgumentException | SQLException ex) {
            actor.sendActionBar(Component.text(ex.getMessage(), NamedTextColor.RED));
        }
    }

    private void performGauntletDiffidatio(Player vassal, Player liegePlayer, String fiefId, RealmStore.Title liegeTitle) throws SQLException {
        realm.contracts.diffidatio(fiefId, vassal.getUniqueId().toString());
        vassal.swingMainHand();
        Location loc = vassal.getLocation().add(0, 1.0, 0);
        realm.world.playSound(loc, Sound.BLOCK_ANVIL_PLACE, 1.0f, 0.75f);
        realm.world.playSound(loc, Sound.ITEM_GOAT_HORN_SOUND_0, 1.2f, 0.9f);
        realm.world.spawnParticle(Particle.FLAME, loc, 24, 0.35, 0.2, 0.35, 0.04);
        realm.changed();
        Bukkit.broadcast(Component.text("◆ 掷手套绝交礼（Diffidatio）：" + realm.display(vassal.getUniqueId().toString())
                + " 当庭掷下信物递交绝交书，因封君违约失职依法解除【" + s.title(fiefId).name() + "】对【" + liegeTitle.name() + "】之臣服！",
                NamedTextColor.RED));
        if (liegePlayer != null) {
            liegePlayer.sendActionBar(Component.text("封臣当面掷下护手宣告合法撤誓（Diffidatio）！", NamedTextColor.RED));
        }
    }
}
