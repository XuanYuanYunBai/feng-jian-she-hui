package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Four-season agricultural rhythm, winter freeze, arid-steppe oasis & Stone Aqueduct irrigation,
 * 5-Tier Soil Richness harvest scaling (up to 145% fertility), river-plains flax cordage co-harvest,
 * coastal brine salt-boiling, salt-cured rations, and sealed underground granary spoilage protection.
 */
public final class AgrarianClimate implements Listener {
    public enum SeasonPhase {
        SPRING("春耕", "万物生发，播种与河谷农作生长加快"),
        SUMMER("夏耘", "日照充沛，海岸盐泽熬盐产额翻倍"),
        AUTUMN("秋收", "百谷归仓，河谷平原丰收加倍并出产亚麻弦索"),
        WINTER("冬藏", "严冬冻土，露天作物停滞，未入窖存粮易损");

        public final String label;
        public final String summary;
        SeasonPhase(String label, String summary) {
            this.label = label;
            this.summary = summary;
        }
        public static SeasonPhase of(int seasonIndex) {
            return values()[Math.floorMod(seasonIndex, 4)];
        }
    }

    public record SpoilageReport(int inspectedStacks, int spoiledUnits, int compostProduced) {}

    private static final Set<Material> PERISHABLE_FOODS = Set.of(
            Material.WHEAT, Material.BREAD, Material.CARROT, Material.POTATO, Material.BAKED_POTATO,
            Material.BEETROOT, Material.APPLE, Material.BEEF, Material.COOKED_BEEF,
            Material.PORKCHOP, Material.COOKED_PORKCHOP, Material.MUTTON, Material.COOKED_MUTTON,
            Material.CHICKEN, Material.COOKED_CHICKEN, Material.COD, Material.COOKED_COD,
            Material.SALMON, Material.COOKED_SALMON
    );

    private static final Set<Material> CURABLE_MEATS = Set.of(
            Material.COOKED_BEEF, Material.COOKED_PORKCHOP, Material.COOKED_MUTTON,
            Material.COOKED_COD, Material.COOKED_SALMON
    );

    private final RealmStore s;
    private final RealmService realm;
    private final NamespacedKey harvestKey, saltKey, preservedKey, compostKey;

    public AgrarianClimate(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        this.harvestKey = realm == null ? new NamespacedKey("feudalsurvey", "harvest_season") : new NamespacedKey(realm.plugin, "harvest_season");
        this.saltKey = realm == null ? new NamespacedKey("feudalsurvey", "official_salt") : new NamespacedKey(realm.plugin, "official_salt");
        this.preservedKey = realm == null ? new NamespacedKey("feudalsurvey", "preserved_ration") : new NamespacedKey(realm.plugin, "preserved_ration");
        this.compostKey = realm == null ? new NamespacedKey("feudalsurvey", "bran_compost") : new NamespacedKey(realm.plugin, "bran_compost");

        s.update("""
            CREATE TABLE IF NOT EXISTS granary_cellar(
              id INTEGER PRIMARY KEY,
              manor TEXT NOT NULL REFERENCES manor(id),
              x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
              mortar_sealed INTEGER NOT NULL DEFAULT 0,
              UNIQUE(x, y, z))""");
        try (var q = s.sql("PRAGMA table_info(granary_cellar)"); var r = q.executeQuery()) {
            boolean hasMortar = false;
            while (r.next()) if ("mortar_sealed".equalsIgnoreCase(r.getString("name"))) hasMortar = true;
            if (!hasMortar) s.update("ALTER TABLE granary_cellar ADD COLUMN mortar_sealed INTEGER NOT NULL DEFAULT 0");
        }

        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    public int currentSeason() throws SQLException {
        return s.number("SELECT v FROM setting WHERE k='season'");
    }

    public SeasonPhase currentPhase() throws SQLException {
        return SeasonPhase.of(currentSeason());
    }

    /** Pure spoilage calculation formula used both in live inventories and JUnit tests. */
    public static int computeSpoiledAmount(int amount, int harvestSeason, int currentSeason, boolean sealedGranary) {
        if (amount <= 0 || currentSeason <= harvestSeason) return 0;
        int age = currentSeason - harvestSeason;
        if (sealedGranary) {
            if (age <= 4) return 0;
            int overdue = age - 4;
            int remaining = amount;
            for (int i = 0; i < overdue && remaining > 0; i++) {
                remaining = remaining * 85 / 100;
            }
            return amount - remaining;
        } else {
            if (age <= 1) return 0;
            int overdue = age - 1;
            int remaining = amount;
            for (int i = 0; i < overdue && remaining > 0; i++) {
                remaining /= 2;
            }
            return amount - remaining;
        }
    }

    public static int cropHarvestCount(int baseCount, ProximityControl.Zone zone, SeasonPhase phase, int fertilityPercent) {
        return cropHarvestCount(baseCount, zone, phase, fertilityPercent, 0);
    }

    public static int cropHarvestCount(int baseCount, ProximityControl.Zone zone, SeasonPhase phase,
                                       int fertilityPercent, int devastationPercent) {
        int mult = zone.cropYieldPercent;
        if (phase == SeasonPhase.AUTUMN) mult = mult * 115 / 100;
        else if (phase == SeasonPhase.WINTER) mult = mult * 50 / 100;
        int devFactor = Math.clamp(100 - devastationPercent * 3 / 4, 20, 100);
        int scaled = baseCount * mult * Math.clamp(fertilityPercent, 25, 150) * devFactor / 1_000_000;
        return Math.max(phase == SeasonPhase.WINTER ? 0 : 1, scaled);
    }

    /** Harsh stony/arid crop survival check; Stone Aqueducts restore Arid Steppe harvest viability to 80%! */
    public static boolean survivesHarshSoilHarvest(ProximityControl.Zone zone, int roll0To99) {
        return survivesHarshSoilHarvest(zone, roll0To99, false);
    }

    public static boolean survivesHarshSoilHarvest(ProximityControl.Zone zone, int roll0To99, boolean aqueductIrrigated) {
        int r = Math.floorMod(roll0To99, 100);
        return switch (zone) {
            case RIVER_PLAINS, WOODLAND, COAST_MARSH -> true;
            case HIGHLAND_MOUNTAIN -> r < (aqueductIrrigated ? 60 : 35);
            case ARID_STEPPE -> r < (aqueductIrrigated ? 80 : 22);
        };
    }

    private boolean isAridBlockIrrigated(Block b) throws SQLException {
        if (realm != null && realm.economy != null && realm.economy.isChunkAqueductIrrigated(b.getX() >> 4, b.getZ() >> 4)) {
            return true;
        }
        return RegionalResourceOverhaul.isAridCropIrrigated(ProximityControl.Zone.ARID_STEPPE,
                RegionalResourceOverhaul.countNearbyWaterBlocks(b, 4));
    }

    public ItemStack createSalt(int amount) {
        var item = new ItemStack(Material.QUARTZ, amount);
        item.editMeta(meta -> {
            meta.displayName(Component.text("官盐"));
            meta.lore(List.of(Component.text("海岸盐泽煎熬所得，可腌制不腐军粮或配橡皮鞣制重鞣熟革")));
            meta.getPersistentDataContainer().set(saltKey, PersistentDataType.BYTE, (byte) 1);
        });
        return item;
    }

    public boolean isSalt(ItemStack item) {
        return item != null && item.getType() == Material.QUARTZ && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(saltKey, PersistentDataType.BYTE);
    }

    public ItemStack createPreservedRation(Material base, int amount, boolean meat) {
        var item = new ItemStack(base, amount);
        item.editMeta(meta -> {
            meta.displayName(Component.text(meat ? "盐腌肉脯" : "行军硬饼"));
            meta.lore(List.of(Component.text("经官盐腌制烘乾，四季久储不腐，战地营垒补给双倍时长")));
            meta.getPersistentDataContainer().set(preservedKey, PersistentDataType.BYTE, (byte) 1);
        });
        return item;
    }

    public boolean isPreservedRation(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(preservedKey, PersistentDataType.BYTE);
    }

    public ItemStack createCompost(int amount) {
        var item = new ItemStack(Material.ROTTEN_FLESH, amount);
        item.editMeta(meta -> {
            meta.displayName(Component.text("麦糠腐肥"));
            meta.lore(List.of(Component.text("陈粮霉变所得，右键耕地可沤肥恢复三圃地力 +15%")));
            meta.getPersistentDataContainer().set(compostKey, PersistentDataType.BYTE, (byte) 1);
        });
        return item;
    }

    public boolean isCompost(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(compostKey, PersistentDataType.BYTE);
    }

    public ItemStack stampHarvestSeason(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !PERISHABLE_FOODS.contains(stack.getType()) || isPreservedRation(stack)) {
            return stack;
        }
        try {
            int season = currentSeason();
            if (stack.getType() == Material.BREAD && !stack.hasItemMeta()) {
                return stack;
            }
            stack.editMeta(meta -> meta.getPersistentDataContainer().set(harvestKey, PersistentDataType.INTEGER, season));
        } catch (SQLException ignored) { }
        return stack;
    }

    public boolean isSealedGranary(int x, int y, int z) throws SQLException {
        return s.number("SELECT count(*) FROM granary_cellar WHERE x=? AND y=? AND z=?", x, y, z) > 0;
    }

    public void registerGranary(Player p, String manorId) throws SQLException {
        var m = realm.manors.register.manor(manorId);
        require(realm.manors.register.manages(m, p.getUniqueId().toString()), "须由本庄庄主或公产持印人登记密封粮窖");
        Block target = p.getTargetBlockExact(6);
        require(target != null && (target.getType() == Material.BARREL || target.getType() == Material.CHEST), "请瞄准庄内地下或石砌粮窖中的木桶或箱子");
        require(m.estate().contains(target.getX(), target.getZ()), "粮窖须建在本庄围界之内");
        require(target.getLightFromSky() <= 4, "密封粮窖须完全封顶避光（天空光照不超过 4，宜建于地下或厚石室内）");
        int masonry = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            Block adj = target.getRelative(dx, dy, dz);
            require(adj.getType() != Material.WATER && adj.getType() != Material.LAVA, "粮窖周边不得渗水或紧邻熔岩，须保持干燥");
            String n = adj.getType().name();
            if (n.contains("STONE") || n.contains("BRICK") || n.contains("DEEPSLATE") || n.contains("COBBLESTONE") || Tag.PLANKS.isTagged(adj.getType())) {
                masonry++;
            }
        }
        require(masonry >= 8, "粮窖四壁与地基须以砖石、深板岩或密实木板砌筑防潮（至少 8 处石木构件）");

        int mortarSealed = 0;
        ItemStack held = p.getInventory().getItemInMainHand();
        if (realm.resources != null && realm.resources.isSpecialty(held, RegionalResourceOverhaul.SpecialtyGood.LIME_MORTAR)) {
            held.subtract();
            mortarSealed = 1;
        }
        s.update("INSERT OR REPLACE INTO granary_cellar(manor,x,y,z,mortar_sealed) VALUES(?,?,?,?,?)",
                manorId, target.getX(), target.getY(), target.getZ(), mortarSealed);
        p.sendMessage("已核验登记密封粮窖 (" + target.getX() + "," + target.getY() + "," + target.getZ() + ")"
                + (mortarSealed == 1 ? "【海贝灰浆抹缝加固：围城耐围度大幅提升！】" : "（手持海岸特产「海贝灰浆」登记可额外提升围城耐围分）"));
    }

    public SpoilageReport auditInventory(Inventory inv, int currentSeason, boolean sealed) {
        int inspected = 0, spoiledTotal = 0, compostTotal = 0;
        for (int slot = 0; slot < inv.getSize(); slot++) {
            ItemStack item = inv.getItem(slot);
            if (item == null || item.isEmpty() || !PERISHABLE_FOODS.contains(item.getType())) continue;
            if (isPreservedRation(item)) continue;
            if (item.hasItemMeta() && item.getItemMeta().getPersistentDataContainer().has(new NamespacedKey("feudalsurvey", "relief"), PersistentDataType.INTEGER)) {
                continue;
            }
            inspected++;
            Integer born = item.hasItemMeta() ? item.getItemMeta().getPersistentDataContainer().get(harvestKey, PersistentDataType.INTEGER) : null;
            if (born == null) {
                if (item.getType() != Material.BREAD) {
                    item.editMeta(m -> m.getPersistentDataContainer().set(harvestKey, PersistentDataType.INTEGER, currentSeason));
                }
                continue;
            }
            int lost = computeSpoiledAmount(item.getAmount(), born, currentSeason, sealed);
            if (lost <= 0) continue;
            spoiledTotal += lost;
            int keep = item.getAmount() - lost;
            if (keep <= 0) {
                int c = Math.max(1, lost / 2);
                inv.setItem(slot, createCompost(Math.min(64, c)));
                compostTotal += c;
            } else {
                item.setAmount(keep);
                item.editMeta(m -> m.getPersistentDataContainer().set(harvestKey, PersistentDataType.INTEGER, currentSeason));
                inv.setItem(slot, item);
                int c = lost / 2;
                if (c > 0 && inv.firstEmpty() >= 0) {
                    inv.addItem(createCompost(Math.min(64, c)));
                    compostTotal += c;
                }
            }
        }
        return new SpoilageReport(inspected, spoiledTotal, compostTotal);
    }

    public boolean tryCureProvisions(Player p, Block board, ItemStack mainHand) {
        ItemStack offHand = p.getInventory().getItemInOffHand();
        if (!isSalt(offHand)) return false;
        boolean isMeat = CURABLE_MEATS.contains(mainHand.getType());
        boolean isBread = mainHand.getType() == Material.BREAD && !isPreservedRation(mainHand);
        if (!isMeat && !isBread) return false;
        if (mainHand.getAmount() < 3) {
            p.sendActionBar(Component.text("腌制军粮需主手执 3 份熟肉或面包，副手执 1 份官盐"));
            return true;
        }
        ItemStack cured = createPreservedRation(mainHand.getType(), 3, isMeat);
        if (mainHand.getAmount() == 3) p.getInventory().setItemInMainHand(cured);
        else {
            if (!p.getInventory().addItem(cured).isEmpty()) {
                p.sendActionBar(Component.text("请腾出一个背包格存放盐腌军粮"));
                return true;
            }
            p.getInventory().setItemInMainHand(mainHand.asQuantity(mainHand.getAmount() - 3));
        }
        p.getInventory().setItemInOffHand(offHand.getAmount() == 1 ? null : offHand.asQuantity(offHand.getAmount() - 1));
        p.swingMainHand();
        board.getWorld().playSound(board.getLocation(), Sound.ITEM_BRUSH_BRUSHING_SAND_COMPLETE, 0.8f, 1.1f);
        board.getWorld().spawnParticle(Particle.WHITE_SMOKE, board.getLocation().add(0.5, 0.7, 0.5), 10, 0.15, 0.08, 0.15, 0.01);
        p.sendActionBar(Component.text("官盐搓制完成 · 得 3 份" + (isMeat ? "盐腌肉脯" : "行军硬饼") + "（四季不腐，战地补给双倍时长）"));
        return true;
    }

    @EventHandler(ignoreCancelled = true)
    public void boilBrine(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block cauldron = e.getClickedBlock();
        if (cauldron == null || realm == null || cauldron.getWorld() != realm.world || cauldron.getType() != Material.WATER_CAULDRON) return;
        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        if (!held.isEmpty() && held.getType() != Material.WOODEN_SHOVEL && !isSalt(held)) return;
        Block below = cauldron.getRelative(BlockFace.DOWN);
        if ((below.getType() != Material.CAMPFIRE && below.getType() != Material.SOUL_CAMPFIRE)
                || !(below.getBlockData() instanceof Campfire fire) || !fire.isLit()) return;

        e.setCancelled(true);
        ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, cauldron.getX(), cauldron.getY(), cauldron.getZ());
        if (!zone.saltWorks) {
            p.sendActionBar(Component.text("此处为淡水（" + zone.label + "），唯海岸盐泽与红树沼泽可引卤煎熬官盐"));
            return;
        }
        if (p.hasCooldown(Material.QUARTZ)) return;
        p.setCooldown(Material.QUARTZ, 25);

        int yield = 1;
        try {
            if (currentPhase() == SeasonPhase.SUMMER) yield = 2;
        } catch (SQLException ignored) { }

        if (cauldron.getBlockData() instanceof Levelled lvl) {
            if (lvl.getLevel() <= 1) cauldron.setType(Material.CAULDRON);
            else {
                lvl.setLevel(lvl.getLevel() - 1);
                cauldron.setBlockData(lvl);
            }
        }
        ItemStack salt = createSalt(yield);
        var leftover = p.getInventory().addItem(salt);
        leftover.values().forEach(rem -> cauldron.getWorld().dropItemNaturally(cauldron.getLocation().add(0.5, 1.1, 0.5), rem));
        p.swingMainHand();
        Location effectLoc = cauldron.getLocation().add(0.5, 1.0, 0.5);
        cauldron.getWorld().spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, effectLoc, 10, 0.18, 0.15, 0.18, 0.02);
        cauldron.getWorld().playSound(effectLoc, Sound.BLOCK_LAVA_EXTINGUISH, 0.55f, 1.4f);
        p.sendActionBar(Component.text("引卤煎盐 · 出釜官盐 ×" + yield + (yield == 2 ? "（夏耘烈日加倍）" : "")));
    }

    @EventHandler(ignoreCancelled = true)
    public void onCropGrow(BlockGrowEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world) return;
        try {
            Block b = e.getBlock();
            ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, b.getX(), b.getY(), b.getZ());
            if (zone == ProximityControl.Zone.ARID_STEPPE && !isAridBlockIrrigated(b)) {
                e.setCancelled(true);
                if (Math.floorMod(Objects.hash(b.getX(), b.getZ(), realm.world.getGameTime()), 5) == 0) {
                    b.setType(Material.DEAD_BUSH);
                }
                return;
            }
            SeasonPhase phase = currentPhase();
            if (phase == SeasonPhase.WINTER && b.getLightFromSky() >= 12 && b.getLightFromBlocks() < 11) {
                e.setCancelled(true);
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBoneMeal(BlockFertilizeEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world) return;
        try {
            Block b = e.getBlock();
            ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, b.getX(), b.getY(), b.getZ());
            if (zone == ProximityControl.Zone.ARID_STEPPE && !isAridBlockIrrigated(b)) {
                e.setCancelled(true);
                if (e.getPlayer() != null) {
                    e.getPlayer().sendActionBar(Component.text("旱塬酷旱：单格水坑无法灌溉农田，须紧邻 ≥12 格绿洲/修筑【石砌引水渠渡槽】，或进口粮食"));
                }
                return;
            }
            if (currentPhase() == SeasonPhase.WINTER && b.getLightFromSky() >= 12 && b.getLightFromBlocks() < 11) {
                e.setCancelled(true);
                if (e.getPlayer() != null) {
                    e.getPlayer().sendActionBar(Component.text("严冬冻土，露天田亩无法催熟，须待春耕或砌筑暖棚"));
                }
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCropHarvest(BlockBreakEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world || e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        Block b = e.getBlock();
        Material type = b.getType();
        if (!Set.of(Material.WHEAT, Material.CARROTS, Material.POTATOES, Material.BEETROOTS).contains(type)) return;
        if (!(b.getBlockData() instanceof Ageable age) || age.getAge() < age.getMaximumAge()) return;

        try {
            int cx = b.getX() >> 4, cz = b.getZ() >> 4;
            ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, b.getX(), b.getY(), b.getZ());
            e.setDropItems(false);

            boolean aqueduct = realm.economy != null && realm.economy.isChunkAqueductIrrigated(cx, cz);
            if (zone == ProximityControl.Zone.ARID_STEPPE && !aqueduct
                    && !RegionalResourceOverhaul.isAridCropIrrigated(zone, RegionalResourceOverhaul.countNearbyWaterBlocks(b, 4))) {
                e.getPlayer().sendActionBar(Component.text("旱塬缺水枯萎（四格内水源不足 12 格且无石砌引水渠），颗粒无收！"));
                return;
            }

            SeasonPhase phase = currentPhase();
            int fertility = realm.ecology != null ? realm.ecology.recordCropHarvest(cx, cz, currentSeason()) : 100;
            int devastation = realm.campaigns != null ? realm.campaigns.chunkDevastation(cx, cz) : 0;

            Material produce = switch (type) {
                case WHEAT -> Material.WHEAT;
                case CARROTS -> Material.CARROT;
                case POTATOES -> Material.POTATO;
                case BEETROOTS -> Material.BEETROOT;
                default -> Material.WHEAT;
            };
            int roll = Math.floorMod(Objects.hash(b.getX(), b.getY(), b.getZ(), currentSeason()), 100);
            int count = survivesHarshSoilHarvest(zone, roll, aqueduct)
                    ? cropHarvestCount(type == Material.WHEAT ? 1 : 2, zone, phase, fertility, devastation)
                    : 0;
            if (count > 0) {
                ItemStack drop = stampHarvestSeason(new ItemStack(produce, count));
                b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5), drop);
            } else {
                e.getPlayer().sendActionBar(Component.text(zone.label + "土质贫瘠薄收，本株空瘪仅收回种子（可兴建石砌引水渠或进口河谷小麦）"));
            }

            if (type == Material.WHEAT) {
                b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5),
                        new ItemStack(Material.WHEAT_SEEDS, 1 + (phase == SeasonPhase.AUTUMN && zone == ProximityControl.Zone.RIVER_PLAINS ? 1 : 0)));
                if (zone == ProximityControl.Zone.RIVER_PLAINS && realm.resources != null) {
                    int flaxRoll = Math.floorMod(Objects.hash(b.getX(), b.getY(), b.getZ(), 31), 100);
                    int chance = phase == SeasonPhase.AUTUMN ? 60 : 38;
                    if (flaxRoll < chance) {
                        b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5),
                                realm.resources.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.FLAX_CORDAGE, 1));
                    }
                }
            }
            if (fertility <= 55) {
                e.getPlayer().sendActionBar(Component.text("本区田亩地力偏低（" + fertility + "%），宜休耕、施麦糠腐肥或修筑石砌引水渠"));
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(ignoreCancelled = true)
    public void onOpenStorage(InventoryOpenEvent e) {
        if (realm == null || !(e.getPlayer() instanceof Player p) || p.getWorld() != realm.world) return;
        Inventory inv = e.getInventory();
        if (!(inv.getHolder(false) instanceof Container c) || c.getWorld() != realm.world) return;
        try {
            boolean sealed = isSealedGranary(c.getX(), c.getY(), c.getZ());
            SpoilageReport rep = auditInventory(inv, currentSeason(), sealed);
            if (rep.spoiledUnits() > 0) {
                p.sendActionBar(Component.text((sealed ? "粮窖" : "露天仓桶") + "跨季折损陈粮 "
                        + rep.spoiledUnits() + " 份（化为麦糠腐肥，建造地下密封粮窖可整年保鲜并抗围城）"));
            }
        } catch (SQLException ignored) { }
    }

    public void openClimateDialog(Player p, String[] args) throws SQLException {
        if (args.length >= 2 && args[0].equals("granary")) {
            registerGranary(p, args[1]);
        }
        int season = currentSeason();
        SeasonPhase phase = SeasonPhase.of(season);
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, p.getLocation().getBlockX(), p.getLocation().getBlockY(), p.getLocation().getBlockZ());
        int fertility = realm.ecology != null ? realm.ecology.fertility(cx, cz) : 100;
        int maxFert = realm.ecology != null ? realm.ecology.maxFertilityCap(cx, cz) : 100;
        boolean aqueduct = realm.economy != null && realm.economy.isChunkAqueductIrrigated(cx, cz);

        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();
        body.add(text("第 " + season + " 季 · " + phase.label + "　｜　" + phase.summary));
        body.add(text("脚下风土　" + zone.label + "（农收 " + zone.cropYieldPercent + "% · 矿富 " + zone.oreYieldPercent
                + "%）　｜　三圃地力 " + fertility + "% / 禀赋上限 " + maxFert + "%" + (aqueduct ? "【渡槽通渠】" : "")));
        body.add(text("贫富水土与石砌引水渠：各区块地力上限依地质水土分为五级（贫瘠 50% → 王脉膏腴 130%）；用海贝灰浆封砌【石砌引水渠/渡槽】可将河湖绿洲水源跨区块引入旱塬沙漠，并令地力上限再升 +15%！"));
        body.add(text("密封粮窖与城防：庄内石木避光「密封粮窖」不仅四季零腐坏，在战役攻城中更直接提供高额【坚壁清野耐围分】（执海贝灰浆登记效果加倍）！"));
        for (String home : realm.diplomacy.column("SELECT id FROM manor WHERE owner=? ORDER BY id", p.getUniqueId().toString())) {
            int cellars = s.number("SELECT count(*) FROM granary_cellar WHERE manor=?", home);
            buttons.add(command("登记眼前粮窖 · " + realm.manors.register.manor(home).name() + " (" + cellars + "座)",
                    "realm granary " + home));
        }
        buttons.add(command("兴修石砌引水渠/渡槽", "realm economy"));
        buttons.add(command("地质贫富探矿", "realm prospect"));
        buttons.add(command("地域特产与跨邦贸易", "realm trade"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "四时农政、引水渠灌溉与粮窖", body, List.of(), buttons, 2);
    }
}
