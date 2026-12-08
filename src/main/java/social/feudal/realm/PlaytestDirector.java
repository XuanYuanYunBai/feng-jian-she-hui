package social.feudal.realm;

import java.sql.SQLException;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * In-Game Full-Lifecycle Playtest Director (/realm playtest [1|2|3|4|5|all]):
 * Allows server operators on a live Paper 26.3 instance to materialize and play through
 * all 5 flagship 0.19.0 stages (geological quarry & prospecting, 4-corner manor staking,
 * Tier-III Royal Blast Steelworks + Stone Irrigation Aqueduct + Arquebus forging,
 * barrel market stall + Wechselbrief bank + feudal charter, and 3D fortress gatehouse +
 * Siege Bombard / Mobile Belfry / Iron Caltrops live siege) directly around their character.
 */
public final class PlaytestDirector {
    private final RealmService realm;
    private final RealmStore s;

    public PlaytestDirector(RealmService realm) {
        this.realm = realm;
        this.s = realm.store;
    }

    public void handleCommand(Player p, String[] a) throws SQLException {
        RealmStore.require(p.hasPermission("feudal.realm.admin"), "需要管理员权限执行全流程实机演练 (/realm playtest)");
        String mode = a.length >= 2 ? a[1].toLowerCase() : "all";
        Location base = p.getLocation().getBlock().getLocation();
        World w = base.getWorld();
        int bx = base.getBlockX(), by = base.getBlockY(), bz = base.getBlockZ();
        int cx = bx >> 4, cz = bz >> 4;
        String actor = p.getUniqueId().toString();

        if (mode.equals("1") || mode.equals("all")) {
            // Stage 1: Geological Quarry Cutout (Motherlode Magnetite Core + Calcite Gossan) & Pickaxe Prospecting
            realm.geology.setOverrideTiersForChunk(cx, cz, ProximityControl.Zone.HIGHLAND_MOUNTAIN,
                    GeologicalWorldGen.RichnessTier.MOTHERLODE, GeologicalWorldGen.RichnessTier.ABUNDANT);
            buildGeologicalCutaway(w, bx + 4, by, bz - 5);
            p.getInventory().addItem(new ItemStack(Material.IRON_PICKAXE, 1), new ItemStack(Material.COMPASS, 1));
            var prof = realm.geology.prospectChunk(actor, cx, cz);
            p.sendMessage(Component.text("【演练阶段 1/5 · 地质洗矿与王脉勘探】已在东侧生成露头矿坑剖面（粗铁块矿核+深板岩磁铁矿+方解石铁帽），当前区块已勘定为："
                    + prof.mineralTier().label + "（矿产倍率 " + prof.mineralTier().oreMultiplierPercent + "%）！潜行持铁镐右键裸岩可复验。", NamedTextColor.GOLD));
        }

        if (mode.equals("2") || mode.equals("all")) {
            // Stage 2: 4-Corner Hufendorf Boundary Stones & Staking Wand
            buildBoundaryStones(w, bx - 8, by, bz - 8, bx + 8, bz + 8);
            p.getInventory().addItem(new ItemStack(Material.STICK, 1));
            p.sendMessage(Component.text("【演练阶段 2/5 · 友好划界与立庄】已竖立四角石墙火把界碑并配发划界木棍（潜行点击对角即可免坐标预审立庄）。", NamedTextColor.GREEN));
        }

        if (mode.equals("3") || mode.equals("all")) {
            // Stage 3: Physical Tier-III Royal Blast Steelworks + Stone Irrigation Aqueduct + Forged Arquebus
            buildTier3SteelFoundry(w, bx + 10, by, bz + 4);
            buildStoneAqueductSegment(w, bx - 6, by, bz + 10);
            if (realm.armory != null) {
                p.getInventory().addItem(
                        realm.armory.createWeapon(MedievalArmory.WeaponSpec.ARQUEBUS_HANDGONNE, true, false),
                        realm.armory.createWeapon(MedievalArmory.WeaponSpec.SWISS_HALBERD, true, false),
                        realm.armory.createWeapon(MedievalArmory.WeaponSpec.COMMAND_WARHORN, true, false));
            }
            if (realm.resources != null) {
                p.getInventory().addItem(
                        realm.resources.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.SALTPETER_FLUX, 16),
                        realm.resources.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.TEMPERED_STEEL, 8),
                        realm.resources.createSpecialty(RegionalResourceOverhaul.SpecialtyGood.MONASTIC_SALVE, 8));
            }
            p.sendMessage(Component.text("【演练阶段 3/5 · 三级皇家钢坊、石砌引水渡槽与军械】已落成 9×5×9 砖石双高炉钢坊与高架引水渡槽，并配发【精粹黑火药火门钩铳】【瑞士长戟】【指挥军号】及硝石钢弹！", NamedTextColor.AQUA));
        }

        if (mode.equals("4") || mode.equals("all")) {
            // Stage 4: Merchant Exchange Bank + 360-Silver Wechselbrief + Handheld 4-Layer Empire Atlas
            int billId = realm.economy.createBackedBillRecord(actor, 360, 1);
            String serial = s.value("SELECT serial FROM bill_of_exchange WHERE id=?", billId);
            p.getInventory().addItem(realm.economy.buildBillItem(billId, serial, 360, "汉萨自由市银庄"));
            realm.equipMap(p);
            p.sendMessage(Component.text("【演练阶段 4/5 · 银庄承兑汇票与四层疆域舆图】已签发 100% 准备金背书【商会承兑汇票 " + serial + " (360 银)】与【四层嵌套帝国疆域图】（手持左键切图层，潜行右键四档缩放）。", NamedTextColor.YELLOW));
        }

        if (mode.equals("5") || mode.equals("all")) {
            // Stage 5: Tier-2 Portcullis Fortress Gate + Siege Bombard + Mobile Belfry + Iron Caltrops + WebMap Sync
            buildSiegeTestRange(w, bx, by, bz - 16);
            int synced = realm.webMaps != null ? realm.webMaps.syncExternalMaps(true) : 0;
            p.sendMessage(Component.text("【演练阶段 5/5 · 立体攻城靶场与网页大地图同步】已在北侧 16 格筑起【石砖城门+二级铁栅门】【铁蒺藜拒马】【黑火药轰城臼炮(高炉炮尾+铁块炮管)】与【移动攻城塔楼】！主手执助熔硝石×2、副手执精锻钢锭右键高炉炮尾即可实弹轰门！（已同步 "
                    + synced + " 款外部网页地图插件）", NamedTextColor.LIGHT_PURPLE));
        }
    }

    public static void buildGeologicalCutaway(World w, int ox, int oy, int oz) {
        for (int dx = 0; dx < 5; dx++) {
            for (int dz = 0; dz < 5; dz++) {
                w.getBlockAt(ox + dx, oy - 1, oz + dz).setType(Material.DEEPSLATE, false);
                w.getBlockAt(ox + dx, oy, oz + dz).setType(Material.DEEPSLATE_IRON_ORE, false);
            }
        }
        w.getBlockAt(ox + 2, oy, oz + 2).setType(Material.RAW_IRON_BLOCK, false);
        w.getBlockAt(ox + 1, oy, oz + 2).setType(Material.RAW_IRON_BLOCK, false);
        w.getBlockAt(ox + 2, oy + 1, oz + 2).setType(Material.CALCITE, false);
        w.getBlockAt(ox + 3, oy + 1, oz + 2).setType(Material.CALCITE, false);
    }

    public static void buildBoundaryStones(World w, int x0, int y, int z0, int x1, int z1) {
        int[][] corners = {{x0, z0}, {x1, z0}, {x0, z1}, {x1, z1}};
        for (int[] c : corners) {
            w.getBlockAt(c[0], y, c[1]).setType(Material.COBBLESTONE_WALL, false);
            w.getBlockAt(c[0], y + 1, c[1]).setType(Material.TORCH, false);
        }
    }

    public static void buildTier3SteelFoundry(World w, int cx, int cy, int cz) {
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                w.getBlockAt(cx + dx, cy - 1, cz + dz).setType(Material.STONE_BRICKS, false);
                w.getBlockAt(cx + dx, cy + 4, cz + dz).setType(Material.DEEPSLATE_BRICKS, false);
                boolean wall = Math.abs(dx) == 3 || Math.abs(dz) == 3;
                if (wall && !(dx == -3 && Math.abs(dz) <= 1)) {
                    for (int dy = 0; dy <= 3; dy++) {
                        w.getBlockAt(cx + dx, cy + dy, cz + dz).setType(
                                dy == 2 && (dx == 0 || dz == 0) ? Material.IRON_BARS : Material.STONE_BRICKS, false);
                    }
                }
            }
        }
        Block barrel = w.getBlockAt(cx, cy, cz);
        barrel.setType(Material.BARREL, false);
        if (barrel.getState() instanceof Barrel bState) {
            bState.getInventory().addItem(new ItemStack(Material.RAW_IRON, 32), new ItemStack(Material.COAL, 32));
        }
        w.getBlockAt(cx + 2, cy, cz - 1).setType(Material.BLAST_FURNACE, false);
        w.getBlockAt(cx + 2, cy, cz).setType(Material.BLAST_FURNACE, false);
        w.getBlockAt(cx + 2, cy, cz + 1).setType(Material.BLAST_FURNACE, false);
        w.getBlockAt(cx - 2, cy, cz - 2).setType(Material.LECTERN, false);
        w.getBlockAt(cx - 2, cy, cz + 2).setType(Material.BOOKSHELF, false);
        w.getBlockAt(cx + 2, cy + 1, cz - 1).setType(Material.STONE_BRICK_WALL, false);
        w.getBlockAt(cx + 2, cy + 1, cz + 1).setType(Material.STONE_BRICK_WALL, false);
        w.getBlockAt(cx - 1, cy, cz + 2).setType(Material.ANVIL, false);
        w.getBlockAt(cx + 1, cy, cz + 2).setType(Material.ANVIL, false);
        w.getBlockAt(cx, cy, cz - 2).setType(Material.WATER_CAULDRON, false);
        w.getBlockAt(cx - 1, cy, cz - 2).setType(Material.SMITHING_TABLE, false);
        w.getBlockAt(cx + 1, cy, cz - 2).setType(Material.GRINDSTONE, false);
        w.getBlockAt(cx, cy + 3, cz).setType(Material.LANTERN, false);
    }

    public static void buildStoneAqueductSegment(World w, int ox, int oy, int oz) {
        for (int dx = 0; dx < 7; dx++) {
            if (dx % 3 == 0) {
                for (int py = 0; py <= 2; py++) {
                    w.getBlockAt(ox + dx, oy + py, oz - 1).setType(Material.STONE_BRICKS, false);
                    w.getBlockAt(ox + dx, oy + py, oz + 1).setType(Material.STONE_BRICKS, false);
                }
            }
            w.getBlockAt(ox + dx, oy + 2, oz).setType(Material.STONE_BRICKS, false);
            w.getBlockAt(ox + dx, oy + 3, oz - 1).setType(Material.STONE_BRICK_WALL, false);
            w.getBlockAt(ox + dx, oy + 3, oz + 1).setType(Material.STONE_BRICK_WALL, false);
            w.getBlockAt(ox + dx, oy + 3, oz).setType(Material.WATER, false);
        }
    }

    public static void buildSiegeTestRange(World w, int gx, int gy, int gz) {
        // Gatehouse wall + Tier-2 Iron Bars Portcullis + Grindstone Winch
        for (int dx = -6; dx <= 6; dx++) {
            for (int dy = 0; dy <= 5; dy++) {
                if (Math.abs(dx) <= 1 && dy <= 3) {
                    w.getBlockAt(gx + dx, gy + dy, gz).setType(Material.IRON_BARS, false);
                } else {
                    w.getBlockAt(gx + dx, gy + dy, gz).setType(Material.STONE_BRICKS, false);
                }
            }
            if (Math.abs(dx) % 2 == 0) {
                w.getBlockAt(gx + dx, gy + 6, gz).setType(Material.STONE_BRICKS, false);
            }
        }
        w.getBlockAt(gx + 2, gy + 1, gz + 1).setType(Material.GRINDSTONE, false);

        // Iron Caltrops / Chevaux-de-frise in front of gate (gz + 3)
        for (int dx = -2; dx <= 2; dx += 2) {
            w.getBlockAt(gx + dx, gy, gz + 3).setType(Material.IRON_BARS, false);
            w.getBlockAt(gx + dx + 1, gy, gz + 3).setType(Material.COBWEB, false);
        }

        // Black-Powder Siege Bombard at (gx + 3, gy, gz + 9) facing North (-Z)
        w.getBlockAt(gx + 3, gy, gz + 9).setType(Material.DEEPSLATE_BRICKS, false);
        w.getBlockAt(gx + 3, gy, gz + 8).setType(Material.DEEPSLATE_BRICKS, false);
        w.getBlockAt(gx + 3, gy + 1, gz + 9).setType(Material.BLAST_FURNACE, false);
        w.getBlockAt(gx + 3, gy + 1, gz + 8).setType(Material.IRON_BLOCK, false);
        w.getBlockAt(gx + 3, gy + 1, gz + 7).setType(Material.ANVIL, false);

        // Mobile Siege Belfry Tower at (gx - 4, gy, gz + 6)
        for (int dy = 0; dy <= 5; dy++) {
            w.getBlockAt(gx - 5, gy + dy, gz + 5).setType(Material.OAK_LOG, false);
            w.getBlockAt(gx - 3, gy + dy, gz + 5).setType(Material.OAK_LOG, false);
            w.getBlockAt(gx - 5, gy + dy, gz + 7).setType(Material.OAK_LOG, false);
            w.getBlockAt(gx - 3, gy + dy, gz + 7).setType(Material.OAK_LOG, false);
            w.getBlockAt(gx - 4, gy + dy, gz + 5).setType(Material.OAK_PLANKS, false);
            w.getBlockAt(gx - 4, gy + dy, gz + 7).setType(Material.LADDER, false);
        }
    }
}
