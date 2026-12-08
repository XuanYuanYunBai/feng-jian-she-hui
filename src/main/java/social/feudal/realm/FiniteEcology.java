package social.feudal.realm;

import java.sql.SQLException;
import java.util.Objects;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Finite medieval resource ecology, 5-Tier Soil/Timber Richness Ceilings, and Aqueduct Fertility Bonus:
 * - Three-Field System (Dreifelderwirtschaft) soil fertility bounded by local GeologicalWorldGen Soil Richness
 *   (Barren 50% -> Sparse 75% -> Standard 100% -> Abundant 115% -> Motherlode 130%, +15% with Stone Aqueducts!).
 * - Warhorse breeding restricted primarily to Arid Steppe & River Plains open pastures, scaled by chunk richness.
 * - Woodland Structural Heartwood exclusivity & seasonal timber felling ceiling scaled by soil/forest richness.
 * - Elimination of vanilla infinite resource farms (Iron Golem farms, Raid emerald/totem farms, AFK treasure fishing).
 */
public final class FiniteEcology implements Listener {
    private static final Set<Material> FISHING_TREASURES = Set.of(
            Material.ENCHANTED_BOOK, Material.NAME_TAG, Material.SADDLE, Material.NAUTILUS_SHELL, Material.BOW
    );

    private final RealmStore s;
    private final RealmService realm;

    public FiniteEcology(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_fertility(
              cx INTEGER NOT NULL, cz INTEGER NOT NULL,
              fertility INTEGER NOT NULL DEFAULT 100,
              harvests_this_season INTEGER NOT NULL DEFAULT 0,
              last_season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        s.update("""
            CREATE TABLE IF NOT EXISTS chunk_forestry(
              cx INTEGER NOT NULL, cz INTEGER NOT NULL,
              felled INTEGER NOT NULL DEFAULT 0,
              season INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(cx, cz)) WITHOUT ROWID""");
        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    public GeologicalWorldGen.RichnessTier soilTierAt(int cx, int cz) throws SQLException {
        if (realm != null && realm.geology != null) {
            return realm.geology.profileAt(cx, cz).soilTier();
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_geology'") != null) {
            String raw = s.value("SELECT soil_tier FROM chunk_geology WHERE cx=? AND cz=?", cx, cz);
            if (raw != null) return GeologicalWorldGen.RichnessTier.valueOf(raw);
        }
        return GeologicalWorldGen.RichnessTier.STANDARD;
    }

    /** Maximum achievable soil fertility (%) in chunk (cx, cz), combining 5-tier Soil Richness + Stone Aqueduct (+15%). */
    public int maxFertilityCap(int cx, int cz) throws SQLException {
        int cap = soilTierAt(cx, cz).maxSoilFertilityCap;
        boolean aqueduct = (realm != null && realm.economy != null)
                ? realm.economy.isChunkAqueductIrrigated(cx, cz)
                : (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_aqueduct'") != null
                && s.number("SELECT count(*) FROM chunk_aqueduct WHERE abs(cx-?)+abs(cz-?)<=1", cx, cz) > 0);
        if (aqueduct) cap += 15;
        return Math.clamp(cap, 35, 150);
    }

    public int fertility(int cx, int cz) throws SQLException {
        int cap = maxFertilityCap(cx, cz);
        String raw = s.value("SELECT fertility FROM chunk_fertility WHERE cx=? AND cz=?", cx, cz);
        if (raw == null) return Math.min(100, cap);
        return Math.min(cap, Integer.parseInt(raw));
    }

    public int recordCropHarvest(int cx, int cz, int currentSeason) throws SQLException {
        int cap = maxFertilityCap(cx, cz);
        int fert = Math.min(100, cap), harvests = 0, lastSeason = currentSeason;
        try (var q = s.sql("SELECT fertility,harvests_this_season,last_season FROM chunk_fertility WHERE cx=? AND cz=?", cx, cz);
             var r = q.executeQuery()) {
            if (r.next()) {
                fert = Math.min(cap, r.getInt(1));
                harvests = r.getInt(2);
                lastSeason = r.getInt(3);
            }
        }
        if (currentSeason > lastSeason) {
            int fallowSeasons = currentSeason - lastSeason - (harvests > 0 ? 1 : 0);
            if (fallowSeasons > 0) {
                fert = Math.min(cap, fert + 25 * fallowSeasons);
            }
            harvests = 0;
        }
        harvests++;
        if (harvests > 24 && (harvests - 24) % 8 == 0) {
            fert = Math.max(25, fert - 4);
        }
        s.update("INSERT OR REPLACE INTO chunk_fertility VALUES(?,?,?,?,?)", cx, cz, fert, harvests, currentSeason);
        return fert;
    }

    public int applyCompost(int cx, int cz, int currentSeason) throws SQLException {
        int cap = maxFertilityCap(cx, cz);
        int before = fertility(cx, cz);
        int after = Math.min(cap, before + 15);
        int harvests = s.number("SELECT harvests_this_season FROM chunk_fertility WHERE cx=? AND cz=?", cx, cz);
        s.update("INSERT OR REPLACE INTO chunk_fertility VALUES(?,?,?,?,?)", cx, cz, after, harvests, currentSeason);
        return after;
    }

    public void onSeasonAdvance(int newSeason) throws SQLException {
        try (var q = s.sql("SELECT cx,cz,fertility,harvests_this_season FROM chunk_fertility");
             var r = q.executeQuery()) {
            var updates = new java.util.ArrayList<int[]>();
            while (r.next()) {
                int cx = r.getInt(1), cz = r.getInt(2), f = r.getInt(3), h = r.getInt(4);
                int cap = maxFertilityCap(cx, cz);
                int nextF = Math.min(cap, f + (h == 0 ? 25 : 0));
                updates.add(new int[]{cx, cz, nextF});
            }
            for (int[] u : updates) {
                s.update("UPDATE chunk_fertility SET fertility=?,harvests_this_season=0,last_season=? WHERE cx=? AND cz=?",
                        u[2], newSeason, u[0], u[1]);
            }
        }
    }

    public static int pastureCapForZone(ProximityControl.Zone zone) {
        return switch (zone) {
            case RIVER_PLAINS, ARID_STEPPE -> 18;
            case HIGHLAND_MOUNTAIN, WOODLAND -> 12;
            case COAST_MARSH -> 8;
        };
    }

    public int effectivePastureCap(ProximityControl.Zone zone, int cx, int cz) throws SQLException {
        int base = pastureCapForZone(zone) * soilTierAt(cx, cz).ecologyCapPercent / 100;
        String owner = s.owner(cx, cz);
        if (owner != null && realm != null && realm.ecologies != null) {
            base = base * realm.ecologies.pastureCapPercent(owner) / 100;
        }
        return Math.max(3, base);
    }

    @EventHandler(ignoreCancelled = true)
    public void onManureField(PlayerInteractEvent e) {
        if (realm == null || realm.climate == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block b = e.getClickedBlock();
        if (b == null || b.getWorld() != realm.world || b.getType() != Material.FARMLAND) return;
        ItemStack held = e.getPlayer().getInventory().getItemInMainHand();
        if (!realm.climate.isCompost(held)) return;
        e.setCancelled(true);
        try {
            int cx = b.getX() >> 4, cz = b.getZ() >> 4;
            int cap = maxFertilityCap(cx, cz);
            if (fertility(cx, cz) >= cap) {
                e.getPlayer().sendActionBar(Component.text("本区耕地地力已达水土禀赋上限（" + cap + "%，修筑石砌引水渠可提升 +15% 上限）"));
                return;
            }
            int updated = applyCompost(cx, cz, realm.climate.currentSeason());
            held.subtract();
            e.getPlayer().swingMainHand();
            b.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, b.getLocation().add(0.5, 1.0, 0.5), 10, 0.35, 0.1, 0.35);
            b.getWorld().playSound(b.getLocation(), Sound.ITEM_BONE_MEAL_USE, 0.7f, 0.9f);
            e.getPlayer().sendActionBar(Component.text("沤肥还田 · 本区三圃地力升至 " + updated + "% / 上限 " + cap + "%"));
        } catch (SQLException ignored) { }
    }

    @EventHandler(ignoreCancelled = true)
    public void onLivestockBreed(EntityBreedEvent e) {
        if (realm == null || e.getEntity().getWorld() != realm.world) return;
        Location loc = e.getEntity().getLocation();
        int nearbyTight = loc.getWorld().getNearbyEntitiesByType(Animals.class, loc, 2.0).size();
        if (nearbyTight > 4) {
            e.setCancelled(true);
            if (e.getBreeder() instanceof Player p) {
                p.sendActionBar(Component.text("圈舍过于拥挤（2格内逾4头），中世纪牧畜须放养于宽敞草场"));
            }
            return;
        }
        ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        if (e.getEntity() instanceof AbstractHorse) {
            int roll = Math.floorMod(Objects.hash(loc.getBlockX(), loc.getBlockZ(), realm.world.getGameTime()), 100);
            if (!RegionalResourceOverhaul.canBreedWarhorseInZone(zone, roll)) {
                e.setCancelled(true);
                if (e.getBreeder() instanceof Player p) {
                    p.sendActionBar(Component.text(zone.label + "地形崎岖潮湿不宜育马，战马与驮畜繁育须在【旱塬牧场】或【河谷平原】"));
                }
                return;
            }
        }
        int cap = pastureCapForZone(zone);
        try {
            cap = effectivePastureCap(zone, loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
        } catch (SQLException ignored) { }
        int herd = loc.getWorld().getNearbyEntitiesByType(Animals.class, loc, 20.0).size();
        if (herd >= cap) {
            e.setCancelled(true);
            if (e.getBreeder() instanceof Player p) {
                p.sendActionBar(Component.text(zone.label + "草场承载已达水土上限（" + herd + "/" + cap + " 头），请寻觅丰饶草场放牧"));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFellTimber(BlockBreakEvent e) {
        if (realm == null || e.getBlock().getWorld() != realm.world || e.getPlayer().getGameMode() == GameMode.CREATIVE) return;
        Block b = e.getBlock();
        if (!Tag.LOGS.isTagged(b.getType())) return;
        boolean naturalTrunk = false;
        for (int dy = 1; dy <= 4 && !naturalTrunk; dy++) {
            Material up = b.getRelative(0, dy, 0).getType();
            if (Tag.LEAVES.isTagged(up)) naturalTrunk = true;
        }
        if (!naturalTrunk) {
            for (int dx = -2; dx <= 2 && !naturalTrunk; dx++) {
                for (int dz = -2; dz <= 2 && !naturalTrunk; dz++) {
                    if (Tag.LEAVES.isTagged(b.getRelative(dx, 1, dz).getType())) naturalTrunk = true;
                }
            }
        }

        try {
            int cx = b.getX() >> 4, cz = b.getZ() >> 4;
            int season = realm.manors.register.season();
            int prevSeason = s.number("SELECT season FROM chunk_forestry WHERE cx=? AND cz=?", cx, cz);
            int felled = (prevSeason == season ? s.number("SELECT felled FROM chunk_forestry WHERE cx=? AND cz=?", cx, cz) : 0) + 1;
            s.update("INSERT OR REPLACE INTO chunk_forestry VALUES(?,?,?,?)", cx, cz, felled, season);

            if (!naturalTrunk) return;
            ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, b.getX(), b.getY(), b.getZ());
            GeologicalWorldGen.RichnessTier soilTier = soilTierAt(cx, cz);
            int roll = Math.floorMod(Objects.hash(b.getX(), b.getY(), b.getZ(), felled), 100);
            if (zone == ProximityControl.Zone.WOODLAND) {
                int heartwoodChance = 35 * soilTier.ecologyCapPercent / 100;
                if (realm.resources != null && roll < heartwoodChance) {
                    int bonus = (soilTier == GeologicalWorldGen.RichnessTier.MOTHERLODE && roll < 18) ? 2 : 1;
                    b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5),
                            realm.resources.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.STRUCTURAL_HEARTWOOD, bonus));
                    e.getPlayer().sendActionBar(Component.text("林莽【" + soilTier.label + "】巨木芯材 · 采得【栋梁硬木】×" + bonus + "！"));
                }
            } else if (!RegionalResourceOverhaul.yieldsStructuralLogOnFell(zone, roll)) {
                e.setDropItems(false);
                b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.3, 0.5), new ItemStack(Material.STICK, 3));
                e.getPlayer().sendActionBar(Component.text(zone.label + "林木纤细多节，仅伐得薪柴木枝（良材与栋梁硬木须自【林莽猎场】贸易购入）"));
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTreeRegrow(StructureGrowEvent e) {
        if (realm == null || e.getWorld() != realm.world) return;
        try {
            int cx = e.getLocation().getBlockX() >> 4, cz = e.getLocation().getBlockZ() >> 4;
            ProximityControl.Zone zone = ProximityControl.Zone.at(realm.world, e.getLocation().getBlockX(), e.getLocation().getBlockY(), e.getLocation().getBlockZ());
            int cap = (zone == ProximityControl.Zone.WOODLAND ? 240 : 48) * soilTierAt(cx, cz).ecologyCapPercent / 100;
            int season = realm.manors.register.season();
            if (s.number("SELECT felled FROM chunk_forestry WHERE cx=? AND cz=? AND season=?", cx, cz, season) >= cap) {
                e.setCancelled(true);
                if (e.getPlayer() != null) {
                    e.getPlayer().sendActionBar(Component.text("本区林木本季采伐已达水土禀赋上限（" + cap + "），非林莽产区须进口林区木材"));
                }
            }
        } catch (SQLException ignored) { }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInfiniteFarmDrops(EntityDeathEvent e) {
        if (realm == null || e.getEntity().getWorld() != realm.world) return;
        Entity ent = e.getEntity();
        if (ent instanceof IronGolem) {
            e.getDrops().removeIf(item -> item.getType() == Material.IRON_INGOT || item.getType() == Material.POPPY);
        } else if (ent instanceof Raider) {
            e.getDrops().removeIf(item -> Set.of(Material.EMERALD, Material.TOTEM_OF_UNDYING).contains(item.getType()));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onFishTreasure(PlayerFishEvent e) {
        if (realm == null || e.getPlayer().getWorld() != realm.world) return;
        if (e.getCaught() instanceof Item caught) {
            if (FISHING_TREASURES.contains(caught.getItemStack().getType())) {
                caught.setItemStack(new ItemStack(Material.COD, 1));
            }
        }
    }
}
