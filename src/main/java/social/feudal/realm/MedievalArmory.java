package social.feudal.realm;

import io.papermc.paper.event.entity.EntityLoadCrossbowEvent;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.data.Levelled;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * Non-crafting-table physical blacksmithing (Blast Furnace Heat -> Anvil 4-Stroke Hammering -> Water Cauldron Quench)
 * deeply coupled to regional trade commodities:
 * - Highland Coking Coal (1x) heats steel cleanly (plain charcoal/coal requires 3x fuel per billet)
 * - Arid Steppe Saltpeter/Borax Flux tempers quenched steel and charges Black-Powder Handgonnes
 * - River Plains Flax Linen Cordage strings Windlass Arbalests at full tension (ersatz string starts 45% worn)
 * - Late-Medieval HRE Arquebus / Handgonne (`黑火药火门钩铳`): forged with steel & saltpeter, fires thunderous
 *   armor-piercing lead shot consuming `助熔硝石 ×1 + 铁粒 ×1`.
 */
public final class MedievalArmory implements Listener {
    public enum WeaponSpec {
        COUCHED_LANCE("骑枪", Material.IRON_SWORD, 3, 2.0,
                "策马疾驰触发骑枪冲锋（伤害随马速倍增并可撞落敌骑）；步战迟钝 -45%"),
        SWISS_HALBERD("瑞士长戟", Material.IRON_AXE, 3, 1.5,
                "长柄距 +1.5 格；命中有鞍敌骑可钩坠马下，重劈举盾目标破盾 5 秒，城头可推翻云梯"),
        WARHAMMER("破甲战锤", Material.MACE, 4, 0.0,
                "钝击震荡无视重甲，按目标护甲值追加 45% 破甲实伤并致短暂迟缓"),
        WINDLASS_ARBALEST("绞盘重弩", Material.CROSSBOW, 3, 0.0,
                "须河谷【亚麻弦索】上弦；驻足潜行摇柄装填，弩矢初速 +45%、穿透 2 层，破甲伤害 +55%"),
        ARQUEBUS_HANDGONNE("黑火药火门钩铳", Material.SPYGLASS, 4, 0.0,
                "左键或潜行右键激发（每发耗【助熔硝石×1 + 铁粒×1】），24格轰射破甲弹并惊骇无甲敌马"),
        COMMAND_WARHORN("指挥军号", Material.GOAT_HORN, 2, 0.0,
                "左键切换随从军阵（冲锋/横阵枪墙/齐射/攻门），右键吹响号角统御百人连队并振奋士气");

        public final String label;
        public final Material baseMaterial;
        public final int ironIngotsRequired;
        public final double extraReach;
        public final String tacticalNote;

        WeaponSpec(String label, Material baseMaterial, int ironIngotsRequired, double extraReach, String tacticalNote) {
            this.label = label;
            this.baseMaterial = baseMaterial;
            this.ironIngotsRequired = ironIngotsRequired;
            this.extraReach = extraReach;
            this.tacticalNote = tacticalNote;
        }

        public WeaponSpec next() {
            WeaponSpec[] all = values();
            return all[(ordinal() + 1) % all.length];
        }

        public static WeaponSpec parse(String raw) {
            if (raw == null) return null;
            for (var w : values()) {
                if (w.name().equalsIgnoreCase(raw) || w.label.equals(raw)) return w;
            }
            return null;
        }
    }

    private final RealmService realm;
    private final NamespacedKey weaponKey, billetTypeKey, billetStageKey, billetStrokesKey, billetHeatKey, reachModKey, boltKey;
    private final Map<UUID, WeaponSpec> selectedPattern = new HashMap<>();
    private final Map<UUID, Long> lastHammerTick = new HashMap<>();

    public MedievalArmory(RealmService realm) {
        this.realm = realm;
        this.weaponKey = realm == null ? new NamespacedKey("feudalsurvey", "medieval_weapon") : new NamespacedKey(realm.plugin, "medieval_weapon");
        this.billetTypeKey = realm == null ? new NamespacedKey("feudalsurvey", "billet_pattern") : new NamespacedKey(realm.plugin, "billet_pattern");
        this.billetStageKey = realm == null ? new NamespacedKey("feudalsurvey", "billet_stage") : new NamespacedKey(realm.plugin, "billet_stage");
        this.billetStrokesKey = realm == null ? new NamespacedKey("feudalsurvey", "billet_strokes") : new NamespacedKey(realm.plugin, "billet_strokes");
        this.billetHeatKey = realm == null ? new NamespacedKey("feudalsurvey", "billet_heat_tick") : new NamespacedKey(realm.plugin, "billet_heat_tick");
        this.reachModKey = realm == null ? new NamespacedKey("feudalsurvey", "polearm_reach") : new NamespacedKey(realm.plugin, "polearm_reach");
        this.boltKey = realm == null ? new NamespacedKey("feudalsurvey", "arbalest_bolt") : new NamespacedKey(realm.plugin, "arbalest_bolt");
        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    public static double computeLanceDamage(double baseDamage, boolean mounted, double horizontalSpeed) {
        if (!mounted) return Math.max(1.0, baseDamage * 0.55);
        if (horizontalSpeed >= 0.15) {
            return baseDamage + Math.min(26.0, horizontalSpeed * 42.0);
        }
        return baseDamage * 1.15;
    }

    public static double computeWarhammerDamage(double baseDamage, double targetArmorPoints) {
        return baseDamage + Math.max(0.0, targetArmorPoints) * 0.45;
    }

    public static double computeHandgonneDamage(double targetArmorPoints) {
        return 13.5 + Math.max(0.0, targetArmorPoints) * 0.55;
    }

    public ItemStack createWeapon(WeaponSpec spec) {
        return createWeapon(spec, false, false);
    }

    public ItemStack createWeapon(WeaponSpec spec, boolean fluxTempered, boolean ersatzBowstring) {
        ItemStack item = new ItemStack(spec.baseMaterial, 1);
        item.editMeta(meta -> {
            meta.displayName(Component.text((fluxTempered ? "精粹" : "") + spec.label, NamedTextColor.GOLD));
            var lore = new ArrayList<Component>();
            lore.add(Component.text("庄园高炉热锻 · 水釜淬火精制" + (fluxTempered ? "（旱塬硝石脱杂）" : ""), NamedTextColor.GRAY));
            lore.add(Component.text(spec.tacticalNote, NamedTextColor.YELLOW));
            meta.lore(lore);
            meta.getPersistentDataContainer().set(weaponKey, PersistentDataType.STRING, spec.name());
            if (spec.extraReach > 0) {
                meta.addAttributeModifier(Attribute.ENTITY_INTERACTION_RANGE,
                        new AttributeModifier(reachModKey, spec.extraReach,
                                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
            }
            if (fluxTempered && spec != WeaponSpec.COMMAND_WARHORN && spec != WeaponSpec.ARQUEBUS_HANDGONNE) {
                meta.addEnchant(Enchantment.UNBREAKING, 2, true);
            }
            if (ersatzBowstring && meta instanceof Damageable dmg && spec.baseMaterial.getMaxDurability() > 0) {
                dmg.setDamage(spec.baseMaterial.getMaxDurability() * 45 / 100);
            }
        });
        return item;
    }

    public WeaponSpec identify(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.hasItemMeta()) return null;
        String raw = stack.getItemMeta().getPersistentDataContainer().get(weaponKey, PersistentDataType.STRING);
        return WeaponSpec.parse(raw);
    }

    private ItemStack createHotBillet(WeaponSpec spec, long gameTick) {
        ItemStack billet = new ItemStack(Material.BLAZE_ROD, 1);
        billet.editMeta(meta -> {
            meta.displayName(Component.text("赤热钢坯 · " + spec.label, NamedTextColor.RED));
            meta.lore(List.of(
                    Component.text("趁热置入副手，主手执铁斧/铁锤在铁砧锻打 4 锤", NamedTextColor.GOLD),
                    Component.text("逾 30 秒冷却后须回高炉重烧", NamedTextColor.GRAY)
            ));
            var pdc = meta.getPersistentDataContainer();
            pdc.set(billetTypeKey, PersistentDataType.STRING, spec.name());
            pdc.set(billetStageKey, PersistentDataType.INTEGER, 1);
            pdc.set(billetStrokesKey, PersistentDataType.INTEGER, 0);
            pdc.set(billetHeatKey, PersistentDataType.LONG, gameTick);
        });
        return billet;
    }

    private boolean inRegisteredSmithy(Block block) {
        if (realm == null || realm.banalite == null) return true;
        try {
            return realm.banalite.enclosingManorWithSmithy(block.getX(), block.getZ()) != null;
        } catch (SQLException e) {
            return false;
        }
    }

    private boolean consumeOneSpecialtyFromPlayer(Player p, RegionalResourceOverhaul.SpecialtyGood good) {
        if (realm == null || realm.resources == null) return false;
        var inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (realm.resources.isSpecialty(st, good)) {
                inv.setItem(i, st.getAmount() == 1 ? null : st.asQuantity(st.getAmount() - 1));
                return true;
            }
        }
        return false;
    }

    private boolean consumePlainIronShot(Player p) {
        ItemStack silverProto = TollCoin.SILVER.stack(1);
        var inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (st != null && st.getType() == Material.IRON_NUGGET && !st.isSimilar(silverProto)) {
                inv.setItem(i, st.getAmount() == 1 ? null : st.asQuantity(st.getAmount() - 1));
                return true;
            }
        }
        return false;
    }

    private void firePlayerHandgonne(Player p) {
        if (p.hasCooldown(Material.SPYGLASS)) {
            p.sendActionBar(Component.text("火门钩铳尚在通条清理与装药中，请稍候激发"));
            return;
        }
        if (realm.resources == null) return;
        boolean hasPowder = false, hasShot = false;
        ItemStack silverProto = TollCoin.SILVER.stack(1);
        for (ItemStack st : p.getInventory().getContents()) {
            if (st == null || st.isEmpty()) continue;
            if (realm.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX)) hasPowder = true;
            if (st.getType() == Material.IRON_NUGGET && !st.isSimilar(silverProto)) hasShot = true;
        }
        if (!hasPowder || !hasShot) {
            p.sendActionBar(Component.text("黑火药火门钩铳激发需随身备妥：【助熔硝石 ×1】（火药）+ 【普通铁粒 ×1】（铳弹）", NamedTextColor.RED));
            return;
        }
        consumeOneSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX);
        consumePlainIronShot(p);
        p.setCooldown(Material.SPYGLASS, 70);

        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        Location muzzle = eye.clone().add(dir.clone().multiply(0.9));
        p.getWorld().playSound(muzzle, Sound.ENTITY_GENERIC_EXPLODE, 1.15f, 1.45f);
        p.getWorld().spawnParticle(Particle.FLAME, muzzle, 14, 0.12, 0.12, 0.12, 0.04);
        p.getWorld().spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, muzzle, 18, 0.25, 0.2, 0.25, 0.02);

        RayTraceResult hit = p.getWorld().rayTrace(eye, dir, 24.0, FluidCollisionMode.NEVER, true, 0.35,
                ent -> ent instanceof LivingEntity && ent != p);
        if (hit != null && hit.getHitEntity() instanceof LivingEntity victim) {
            var armorAttr = victim.getAttribute(Attribute.ARMOR);
            double armor = armorAttr == null ? 0.0 : armorAttr.getValue();
            double dmg = computeHandgonneDamage(armor);
            victim.damage(dmg, p);
            victim.getWorld().spawnParticle(Particle.CRIT, victim.getLocation().add(0, 1.0, 0), 20, 0.25, 0.25, 0.25, 0.2);
            if (victim.getVehicle() instanceof Horse horse && horse.getInventory().getArmor() == null) {
                horse.removePassenger(victim);
            }
            if (victim instanceof Player vp && vp.isBlocking()) {
                vp.setCooldown(Material.SHIELD, 90);
            }
            p.sendActionBar(Component.text("◆ 火门钩铳轰击命中！破甲铳伤 " + String.format(Locale.ROOT, "%.1f", dmg), NamedTextColor.GOLD));
        } else {
            p.sendActionBar(Component.text("◆ 火门钩铳轰鸣激发 · 硝烟弥漫（装填冷却 3.5 秒）"));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onForgeInteract(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (p.getWorld() != realm.world) return;
        ItemStack main = p.getInventory().getItemInMainHand();
        ItemStack off = p.getInventory().getItemInOffHand();

        WeaponSpec heldWeapon = identify(main);
        if (heldWeapon == WeaponSpec.COMMAND_WARHORN && realm.retinues != null) {
            if (e.getAction() == Action.LEFT_CLICK_AIR || e.getAction() == Action.LEFT_CLICK_BLOCK) {
                e.setCancelled(true);
                realm.retinues.cycleOrder(p);
                return;
            }
            if (e.getAction() == Action.RIGHT_CLICK_AIR || e.getAction() == Action.RIGHT_CLICK_BLOCK) {
                e.setCancelled(true);
                realm.retinues.blowCommandHorn(p);
                return;
            }
        }
        if (heldWeapon == WeaponSpec.ARQUEBUS_HANDGONNE) {
            if (e.getAction() == Action.LEFT_CLICK_AIR || e.getAction() == Action.LEFT_CLICK_BLOCK
                    || (p.isSneaking() && (e.getAction() == Action.RIGHT_CLICK_AIR || e.getAction() == Action.RIGHT_CLICK_BLOCK))) {
                e.setCancelled(true);
                firePlayerHandgonne(p);
                return;
            }
        }

        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Block b = e.getClickedBlock();

        // Step 1: Blast Furnace heating
        if (b.getType() == Material.BLAST_FURNACE) {
            if (main.hasItemMeta() && main.getItemMeta().getPersistentDataContainer().has(billetTypeKey, PersistentDataType.STRING)) {
                e.setCancelled(true);
                if (!inRegisteredSmithy(b)) {
                    p.sendActionBar(Component.text("兵械热锻须使用庄园登记铁匠铺的高炉"));
                    return;
                }
                long now = realm.world.getGameTime();
                main.editMeta(m -> m.getPersistentDataContainer().set(billetHeatKey, PersistentDataType.LONG, now));
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_BLASTFURNACE_FIRE_CRACKLE, 1.0f, 1.1f);
                b.getWorld().spawnParticle(Particle.FLAME, b.getLocation().add(0.5, 0.8, 0.5), 12, 0.2, 0.15, 0.2, 0.02);
                p.sendActionBar(Component.text("钢坯已重新烧红，请速移至铁砧锻打！"));
                return;
            }
            if (main.getType() == Material.IRON_INGOT) {
                if (p.isSneaking() && (off.isEmpty() || (off.getType() != Material.CHARCOAL && off.getType() != Material.COAL))) {
                    e.setCancelled(true);
                    WeaponSpec next = selectedPattern.getOrDefault(p.getUniqueId(), WeaponSpec.COUCHED_LANCE).next();
                    selectedPattern.put(p.getUniqueId(), next);
                    p.sendActionBar(Component.text("切换锻造图谱：【" + next.label + "】 需高地铁锭 ×" + next.ironIngotsRequired
                            + " + 副手【冶金焦煤 ×1】（或普通炭煤 ×3）"));
                    p.playSound(p.getLocation(), Sound.UI_STONECUTTER_SELECT_RECIPE, 0.7f, 1.2f);
                    return;
                }
                if (off.getType() == Material.CHARCOAL || off.getType() == Material.COAL) {
                    e.setCancelled(true);
                    if (!inRegisteredSmithy(b)) {
                        p.sendActionBar(Component.text("军械热锻须在已登记的庄园铁匠铺高炉办理（潜行空副手持铁锭右键高炉可切换图谱）"));
                        return;
                    }
                    WeaponSpec spec = selectedPattern.getOrDefault(p.getUniqueId(), WeaponSpec.COUCHED_LANCE);
                    if (main.getAmount() < spec.ironIngotsRequired) {
                        p.sendActionBar(Component.text("锻造【" + spec.label + "】需主手铁锭 ×" + spec.ironIngotsRequired));
                        return;
                    }
                    boolean cokingCoal = realm.resources != null
                            && realm.resources.isSpecialty(off, RegionalResourceOverhaul.SpecialtyGood.COKING_COAL);
                    int fuelNeeded = cokingCoal ? 1 : 3;
                    if (off.getAmount() < fuelNeeded) {
                        p.sendActionBar(Component.text("普通炭煤炉温不足，须副手执山地特产【冶金焦煤 ×1】或加倍投入普通炭煤 ×3"));
                        return;
                    }
                    ItemStack billet = createHotBillet(spec, realm.world.getGameTime());
                    if (main.getAmount() == spec.ironIngotsRequired) {
                        p.getInventory().setItemInMainHand(billet);
                    } else {
                        if (p.getInventory().firstEmpty() < 0) {
                            p.sendActionBar(Component.text("请留出一个背包空位接取赤热钢坯"));
                            return;
                        }
                        p.getInventory().setItemInMainHand(main.asQuantity(main.getAmount() - spec.ironIngotsRequired));
                        p.getInventory().addItem(billet);
                    }
                    p.getInventory().setItemInOffHand(off.getAmount() == fuelNeeded ? null : off.asQuantity(off.getAmount() - fuelNeeded));
                    b.getWorld().playSound(b.getLocation(), Sound.ITEM_FIRECHARGE_USE, 0.8f, 0.9f);
                    b.getWorld().spawnParticle(Particle.LAVA, b.getLocation().add(0.5, 0.9, 0.5), 10, 0.2, 0.15, 0.2);
                    p.sendActionBar(Component.text("出炉【赤热钢坯 · " + spec.label + "】！按 F 换至副手，主手执铁斧/铁镐在铁砧锤击 4 次！"));
                    return;
                }
            }
        }

        // Step 2: Anvil 4-stroke physical hammering
        if (Tag.ANVIL.isTagged(b.getType()) && off.hasItemMeta()
                && off.getItemMeta().getPersistentDataContainer().has(billetTypeKey, PersistentDataType.STRING)) {
            e.setCancelled(true);
            if (!inRegisteredSmithy(b)) {
                p.sendActionBar(Component.text("须在庄园登记铁匠铺的重砧上锻打"));
                return;
            }
            String mName = main.getType().name();
            if (!(mName.endsWith("_AXE") || mName.endsWith("_PICKAXE") || mName.endsWith("_SHOVEL") || main.getType() == Material.MACE)) {
                p.sendActionBar(Component.text("请主手执铁锤（铁斧/铁镐/锤）敲击副手中的赤热钢坯"));
                return;
            }
            var pdc = off.getItemMeta().getPersistentDataContainer();
            int stage = pdc.getOrDefault(billetStageKey, PersistentDataType.INTEGER, 1);
            if (stage >= 2) {
                p.sendActionBar(Component.text("刃坯已成形，请速持之右键旁侧「盛水炼药锅（水釜）」淬火成器！"));
                return;
            }
            long now = realm.world.getGameTime();
            long heatedAt = pdc.getOrDefault(billetHeatKey, PersistentDataType.LONG, 0L);
            long heatWindow = (realm.resources != null && realm.resources.hasUpgradedLeatherBellows(b.getLocation())) ? 1200L : 600L;
            if (now - heatedAt > heatWindow) {
                p.sendActionBar(Component.text("钢坯已冷却发暗，请持之右键高炉重新烧红！"));
                b.getWorld().playSound(b.getLocation(), Sound.BLOCK_ANVIL_LAND, 0.5f, 0.6f);
                return;
            }
            long prevHit = lastHammerTick.getOrDefault(p.getUniqueId(), 0L);
            if (now - prevHit < 8) return;
            lastHammerTick.put(p.getUniqueId(), now);

            int strokes = pdc.getOrDefault(billetStrokesKey, PersistentDataType.INTEGER, 0) + 1;
            WeaponSpec spec = WeaponSpec.parse(pdc.get(billetTypeKey, PersistentDataType.STRING));
            p.swingMainHand();
            Location top = b.getLocation().add(0.5, 1.05, 0.5);
            b.getWorld().spawnParticle(Particle.LAVA, top, 8, 0.15, 0.08, 0.15);
            b.getWorld().spawnParticle(Particle.CRIT, top, 14, 0.2, 0.1, 0.2, 0.15);
            b.getWorld().playSound(top, Sound.BLOCK_ANVIL_PLACE, 0.85f, 0.85f + 0.15f * strokes);

            if (strokes >= 4) {
                off.editMeta(meta -> {
                    meta.displayName(Component.text("待淬火刃坯 · " + spec.label, NamedTextColor.GOLD));
                    meta.getPersistentDataContainer().set(billetStageKey, PersistentDataType.INTEGER, 2);
                    meta.getPersistentDataContainer().set(billetStrokesKey, PersistentDataType.INTEGER, 4);
                });
                p.sendActionBar(Component.text("四锤成形！请按 F 换回主手，右键「水釜」淬火（火门钩铳须硝石试膛，重弩需亚麻弦索）！"));
            } else {
                final int sCount = strokes;
                off.editMeta(meta -> meta.getPersistentDataContainer().set(billetStrokesKey, PersistentDataType.INTEGER, sCount));
                p.sendActionBar(Component.text("铁砧锻打 " + strokes + " / 4 锤 · 火星四溅，继续挥锤！"));
            }
            return;
        }

        // Step 3: Water Cauldron Quenching + Regional Composite Material Assembly
        if (b.getType() == Material.WATER_CAULDRON) {
            ItemStack target = main.hasItemMeta() && main.getItemMeta().getPersistentDataContainer().getOrDefault(billetStageKey, PersistentDataType.INTEGER, 0) == 2
                    ? main
                    : (off.hasItemMeta() && off.getItemMeta().getPersistentDataContainer().getOrDefault(billetStageKey, PersistentDataType.INTEGER, 0) == 2 ? off : null);
            if (target != null) {
                e.setCancelled(true);
                WeaponSpec spec = WeaponSpec.parse(target.getItemMeta().getPersistentDataContainer().get(billetTypeKey, PersistentDataType.STRING));
                if (spec == null) return;

                boolean ersatzString = false;
                if (spec == WeaponSpec.WINDLASS_ARBALEST) {
                    if (!consumeOneSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.FLAX_CORDAGE)) {
                        if (!p.getInventory().contains(Material.STRING, 4)) {
                            p.sendActionBar(Component.text("组装绞盘重弩须备河谷特产【亚麻弦索 ×1】（或应急蛛丝 ×4）方可挂弦淬成！"));
                            return;
                        }
                        p.getInventory().removeItem(new ItemStack(Material.STRING, 4));
                        ersatzString = true;
                    }
                }
                boolean fluxTempered = false;
                if (spec == WeaponSpec.ARQUEBUS_HANDGONNE) {
                    if (!consumeOneSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX)) {
                        p.sendActionBar(Component.text("钻膛试射【黑火药火门钩铳】须背包备妥旱塬【助熔硝石 ×1】方可成器！"));
                        return;
                    }
                    fluxTempered = true;
                } else if (spec != WeaponSpec.COMMAND_WARHORN) {
                    fluxTempered = consumeOneSpecialtyFromPlayer(p, RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX);
                }

                if (b.getBlockData() instanceof Levelled lvl) {
                    if (lvl.getLevel() <= 1) b.setType(Material.CAULDRON);
                    else { lvl.setLevel(lvl.getLevel() - 1); b.setBlockData(lvl); }
                }
                ItemStack finished = createWeapon(spec, fluxTempered, ersatzString);
                if (target == main) p.getInventory().setItemInMainHand(finished);
                else p.getInventory().setItemInOffHand(finished);

                Location steam = b.getLocation().add(0.5, 1.0, 0.5);
                b.getWorld().spawnParticle(Particle.CLOUD, steam, 22, 0.25, 0.35, 0.25, 0.04);
                b.getWorld().playSound(steam, Sound.BLOCK_FIRE_EXTINGUISH, 1.0f, 0.9f);
                b.getWorld().playSound(steam, Sound.ITEM_TRIDENT_RETURN, 0.8f, 1.15f);
                p.sendActionBar(Component.text("水釜淬火礼成 · 锻得【" + (fluxTempered ? "精粹" : "") + spec.label + "】"
                        + (ersatzString ? "（以普通丝线代亚麻弦，初始损耗 45%）" : "") + "！"));
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onCrossbowLoad(EntityLoadCrossbowEvent e) {
        if (realm == null || !(e.getEntity() instanceof Player p) || p.getWorld() != realm.world) return;
        if (identify(e.getCrossbow()) != WeaponSpec.WINDLASS_ARBALEST) return;
        if (!p.isSneaking() || p.isSprinting()) {
            e.setCancelled(true);
            p.sendActionBar(Component.text("绞盘重弩张力极巨，须驻足潜行（按住 Shift）摇柄上弦！"));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onArbalestShoot(EntityShootBowEvent e) {
        if (realm == null || e.getEntity().getWorld() != realm.world) return;
        if (identify(e.getBow()) != WeaponSpec.WINDLASS_ARBALEST) return;
        if (e.getProjectile() instanceof AbstractArrow arrow) {
            arrow.setVelocity(arrow.getVelocity().multiply(1.45));
            arrow.setPierceLevel(Math.max(2, arrow.getPierceLevel()));
            arrow.getPersistentDataContainer().set(boltKey, PersistentDataType.BYTE, (byte) 1);
            e.getEntity().getWorld().playSound(e.getEntity().getLocation(), Sound.ITEM_CROSSBOW_SHOOT, 1.2f, 0.7f);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWeaponHit(EntityDamageByEntityEvent e) {
        if (realm == null || e.getEntity().getWorld() != realm.world) return;
        if (!(e.getEntity() instanceof LivingEntity victim)) return;

        if (e.getDamager() instanceof AbstractArrow arrow && arrow.getPersistentDataContainer().has(boltKey, PersistentDataType.BYTE)) {
            e.setDamage(e.getDamage() * 1.55);
            if (victim instanceof Player vp && vp.isBlocking()) {
                vp.setCooldown(Material.SHIELD, 60);
                vp.sendActionBar(Component.text("重弩破甲矢震裂盾防！"));
            }
            return;
        }

        if (!(e.getDamager() instanceof LivingEntity attacker) || attacker.getEquipment() == null) return;
        ItemStack weapon = attacker.getEquipment().getItemInMainHand();
        WeaponSpec spec = identify(weapon);
        if (spec == null) return;

        switch (spec) {
            case COUCHED_LANCE -> {
                boolean mounted = attacker.getVehicle() instanceof AbstractHorse;
                double speed = mounted ? attacker.getVehicle().getVelocity().clone().setY(0).length() : 0.0;
                if (mounted && attacker instanceof Player p && p.isSprinting()) {
                    speed = Math.max(speed, 0.28);
                }
                double dmg = computeLanceDamage(e.getDamage(), mounted, speed);
                e.setDamage(dmg);
                if (mounted && speed >= 0.15) {
                    victim.getWorld().playSound(victim.getLocation(), Sound.ENTITY_ZOMBIE_BREAK_WOODEN_DOOR, 0.9f, 1.2f);
                    victim.getWorld().spawnParticle(Particle.CRIT, victim.getLocation().add(0, 1.1, 0), 18, 0.25, 0.25, 0.25, 0.2);
                    if (dmg >= 12.0 && victim.getVehicle() != null) {
                        victim.getVehicle().removePassenger(victim);
                        if (victim instanceof Player vp) vp.sendActionBar(Component.text("遭敌军骑枪冲锋重创落马！"));
                    }
                    if (attacker instanceof Player ap) {
                        ap.sendActionBar(Component.text("骑枪冲锋命中！冲击伤害 " + String.format(Locale.ROOT, "%.1f", dmg)));
                    }
                } else if (!mounted && attacker instanceof Player ap) {
                    ap.sendActionBar(Component.text("步战执骑枪施展受限（伤害 -45%），上马疾驰方可冲锋"));
                }
            }
            case SWISS_HALBERD -> {
                if (victim.getVehicle() instanceof AbstractHorse horse) {
                    horse.removePassenger(victim);
                    victim.getWorld().playSound(victim.getLocation(), Sound.ITEM_SHIELD_BREAK, 1.0f, 0.85f);
                    if (attacker instanceof Player ap) ap.sendActionBar(Component.text("瑞士长戟钩镰发力 · 将敌骑钩坠马下！"));
                    if (victim instanceof Player vp) vp.sendActionBar(Component.text("被瑞士长戟钩下战马！"));
                }
                if (victim instanceof Player vp && vp.isBlocking()) {
                    vp.setCooldown(Material.SHIELD, 100);
                    victim.getWorld().playSound(victim.getLocation(), Sound.ITEM_SHIELD_BREAK, 1.1f, 0.9f);
                    if (attacker instanceof Player ap) ap.sendActionBar(Component.text("长戟重劈破开敌方盾防（5秒）！"));
                }
            }
            case WARHAMMER -> {
                var armorAttr = victim.getAttribute(Attribute.ARMOR);
                double armor = armorAttr == null ? 0.0 : armorAttr.getValue();
                double dmg = computeWarhammerDamage(e.getDamage(), armor);
                e.setDamage(dmg);
                if (armor >= 8.0) {
                    victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 35, 1, false, true, true));
                    victim.getWorld().playSound(victim.getLocation(), Sound.BLOCK_ANVIL_LAND, 0.65f, 1.35f);
                    if (attacker instanceof Player ap) {
                        ap.sendActionBar(Component.text("战锤钝击破甲！穿透重甲追加 " + String.format(Locale.ROOT, "%.1f", armor * 0.45) + " 实伤"));
                    }
                }
            }
            default -> { }
        }
    }
}
