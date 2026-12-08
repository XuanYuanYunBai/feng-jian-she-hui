package social.feudal.realm;

import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.sql.SQLException;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Player-friendly Manor Surveying, Two-Layer Tenure (Grundherrschaft vs. Landesherrschaft),
 * Organic Multi-Stage Territorialization (Territorialisierung), Feudum Oblatum, Gesamthand & Leihezwang:
 * 1. Diegetic Staking: Crouch + Right-Click blocks with a Stick or Wooden Shovel to set corners with live particle borders.
 * 2. Terrain-Adaptive & Open-Field Village Recognition: Adapts to hills/cliffs/walls or 4-Corner Boundary Stones (四角界碑).
 * 3. Two-Layer Land Tenure: Lords can open territories to Colonization (招垦安插 Rodungsfreiheit) with Customary Ground Rent (0-25%).
 * 4. Multi-Stage Territorialization: Immediate Pioneer Core (1-4 chunks), Court Pillars (高等司法柱 Blutgericht) & infrastructure radiance,
 *    plus Feudum Oblatum (献地受封), Gesamthand (联手受封互保) & Leihezwang (旗章领强制再分封惯例).
 */
public final class ManorialTerritorialization implements Listener {
    public record StakeDraft(int x1, Integer z1, Integer x2, Integer z2) {
        public boolean complete() { return z1 != null && x2 != null && z2 != null; }
        public Charters.Bounds toBounds() {
            return new Charters.Bounds(Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2));
        }
    }

    public record ColonizationPolicy(String title, boolean open, int groundRentPercent) {}

    private final RealmStore s;
    private final RealmService realm;
    private final Map<UUID, int[]> firstStake = new HashMap<>();
    private final Map<UUID, Charters.Bounds> measuredBounds = new HashMap<>();

    public ManorialTerritorialization(RealmStore store, RealmService realm) throws SQLException {
        this.s = store;
        this.realm = realm;
        s.update("""
            CREATE TABLE IF NOT EXISTS colonization_policy(
              title TEXT PRIMARY KEY REFERENCES title(id),
              open INTEGER NOT NULL DEFAULT 0,
              ground_rent_pct INTEGER NOT NULL DEFAULT 10)""");
        s.update("""
            CREATE TABLE IF NOT EXISTS tenant_permit(
              title TEXT NOT NULL REFERENCES title(id),
              grantee TEXT NOT NULL,
              expires_season INTEGER NOT NULL,
              PRIMARY KEY(title, grantee))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS court_pillar(
              cx INTEGER NOT NULL, cz INTEGER NOT NULL,
              title TEXT NOT NULL REFERENCES title(id),
              x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
              PRIMARY KEY(cx, cz))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS gesamthand_pact(
              fief_a TEXT NOT NULL REFERENCES title(id),
              fief_b TEXT NOT NULL REFERENCES title(id),
              liege TEXT NOT NULL REFERENCES title(id),
              season INTEGER NOT NULL,
              PRIMARY KEY(fief_a, fief_b))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS withheld_banner_fief(
              id INTEGER PRIMARY KEY,
              fief_name TEXT NOT NULL,
              rank TEXT NOT NULL,
              reverted_season INTEGER NOT NULL,
              regranted INTEGER NOT NULL DEFAULT 0)""");
        if (realm != null) {
            Bukkit.getPluginManager().registerEvents(this, realm.plugin);
        }
    }

    // ==================== 1. Diegetic Staking & Terrain-Adaptive Enclosure ====================

    public Charters.Bounds getDraftBounds(UUID playerId) {
        return measuredBounds.get(playerId);
    }

    public void clearDraftBounds(UUID playerId) {
        firstStake.remove(playerId);
        measuredBounds.remove(playerId);
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDiegeticStake(PlayerInteractEvent e) {
        if (realm == null || e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        if (p.getWorld() != realm.world || !p.isSneaking()) return;
        Material held = p.getInventory().getItemInMainHand().getType();
        if (held != Material.STICK && held != Material.WOODEN_SHOVEL) return;
        Block clicked = e.getClickedBlock();
        if (clicked == null) return;
        // Do not intercept lectern/crafting table/anvil/cauldron interactions
        if (Set.of(Material.LECTERN, Material.CRAFTING_TABLE, Material.ANVIL, Material.CHIPPED_ANVIL,
                Material.DAMAGED_ANVIL, Material.BARREL, Material.CHEST, Material.WATER_CAULDRON).contains(clicked.getType())) {
            return;
        }
        e.setCancelled(true);
        UUID uid = p.getUniqueId();
        int[] a = firstStake.get(uid);
        if (a == null) {
            firstStake.put(uid, new int[]{clicked.getX(), clicked.getZ()});
            measuredBounds.remove(uid);
            Location marker = clicked.getLocation().add(0.5, 1.2, 0.5);
            realm.world.spawnParticle(Particle.END_ROD, marker, 18, 0.15, 0.35, 0.15, 0.02);
            realm.world.playSound(marker, Sound.BLOCK_WOOD_PLACE, 1.0f, 1.2f);
            p.sendActionBar(Component.text("◆ 已立第一界桩 (" + clicked.getX() + ", " + clicked.getZ()
                    + ") —— 请走到对角潜行右键立第二界桩", NamedTextColor.GOLD));
        } else {
            var b = new Charters.Bounds(Math.min(a[0], clicked.getX()), Math.min(a[1], clicked.getZ()),
                    Math.max(a[0], clicked.getX()), Math.max(a[1], clicked.getZ()));
            firstStake.remove(uid);
            int w = b.east() - b.west() + 1, h = b.south() - b.north() + 1;
            if (w < 8 || h < 8 || w > 96 || h > 96) {
                p.sendActionBar(Component.text("庄界长宽须在 8–96 格之间（当前 " + w + "×" + h + "），请重立第一界桩", NamedTextColor.RED));
                return;
            }
            measuredBounds.put(uid, b);
            // Also populate yard_draft PDC if player owns a manor inside these bounds for 1-click expansion!
            try {
                for (String mid : realm.diplomacy.column("SELECT id FROM manor WHERE owner=?", uid.toString())) {
                    var m = realm.manors.register.manor(mid);
                    var old = m.estate();
                    if (b.contains(old.west(), old.north()) && b.contains(old.east(), old.south()) && !b.equals(old)) {
                        p.getPersistentDataContainer().set(new NamespacedKey(realm.plugin, "yard_draft_" + mid),
                                PersistentDataType.INTEGER_ARRAY, new int[]{b.west(), b.north(), b.east(), b.south()});
                    }
                }
            } catch (SQLException ignored) { }
            renderBoundsParticles(b, Particle.FLAME);
            realm.world.playSound(clicked.getLocation(), Sound.BLOCK_BELL_USE, 0.9f, 1.3f);
            boolean fourStones = hasFourCornerStones(realm.world, b);
            p.sendMessage(Component.text("◆ 庄界踏勘完成：西 " + b.west() + " 北 " + b.north() + " 东 " + b.east() + " 南 " + b.south()
                    + "（" + w + "×" + h + " 格）" + (fourStones ? " · 已识别【四角界碑敞田村制】！" : " · 回庄厅讲台打开经营簿即可一键立庄或扩院！"),
                    NamedTextColor.GOLD));
        }
    }

    public void renderBoundsParticles(Charters.Bounds b, Particle particle) {
        if (realm == null) return;
        for (int x = b.west(); x <= b.east(); x += 2) {
            spawnAtSurface(x, b.north(), particle);
            spawnAtSurface(x, b.south(), particle);
        }
        for (int z = b.north(); z <= b.south(); z += 2) {
            spawnAtSurface(b.west(), z, particle);
            spawnAtSurface(b.east(), z, particle);
        }
    }

    private void spawnAtSurface(int x, int z, Particle p) {
        if (!realm.world.isChunkLoaded(x >> 4, z >> 4)) return;
        int y = realm.world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        realm.world.spawnParticle(p, x + 0.5, y + 1.3, z + 0.5, 2, 0.05, 0.15, 0.05, 0.01);
    }

    /** True if (x, z) has a medieval Boundary Stone (界碑: chiseled brick / lodestone / stone wall + light or banner). */
    public static boolean isBoundaryStone(World world, int x, int z) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) return false;
        int topY = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        boolean marker = false;
        boolean lightOrBanner = false;
        for (int y = topY - 2; y <= topY + 2; y++) {
            Material m = world.getBlockAt(x, y, z).getType();
            if (m == Material.LODESTONE || m == Material.CHISELED_STONE_BRICKS || m == Material.CHISELED_DEEPSLATE
                    || Tag.WALLS.isTagged(m)) {
                marker = true;
            }
            if (m == Material.TORCH || m == Material.WALL_TORCH || m == Material.LANTERN
                    || m == Material.SOUL_LANTERN || Tag.BANNERS.isTagged(m)) {
                lightOrBanner = true;
            }
        }
        return marker && lightOrBanner;
    }

    /** Open-Field Village (敞田村落 Hufendorf): all 4 corners marked by Boundary Stones! */
    public static boolean hasFourCornerStones(World world, Charters.Bounds b) {
        return isBoundaryStone(world, b.west(), b.north())
                && isBoundaryStone(world, b.east(), b.north())
                && isBoundaryStone(world, b.west(), b.south())
                && isBoundaryStone(world, b.east(), b.south());
    }

    /**
     * Terrain-adaptive perimeter barrier check:
     * Follows actual hillside ground elevation at (x, z) instead of fixed hallY ± 2,
     * and accepts fences, gates, walls, hedges, building walls (logs/planks/stone/bricks/cobble/mud),
     * doors, water moats, or natural steep cliffs (>= 3 blocks drop).
     */
    public static boolean isTerrainAdaptiveBarrier(World world, int x, int z, int fallbackY) {
        if (!world.isChunkLoaded(x >> 4, z >> 4)) return false;
        int surfaceY = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        for (int y = Math.min(surfaceY, fallbackY) - 3; y <= Math.max(surfaceY, fallbackY) + 3; y++) {
            Material mat = world.getBlockAt(x, y, z).getType();
            if (Tag.FENCES.isTagged(mat) || Tag.FENCE_GATES.isTagged(mat) || Tag.WALLS.isTagged(mat)
                    || Tag.LEAVES.isTagged(mat) || Tag.DOORS.isTagged(mat) || Tag.TRAPDOORS.isTagged(mat)
                    || Tag.BANNERS.isTagged(mat) || mat == Material.WATER || mat == Material.IRON_BARS) {
                return true;
            }
            if (isArchitecturalWallMaterial(mat)) {
                Material above = world.getBlockAt(x, y + 1, z).getType();
                if (isArchitecturalWallMaterial(above) || Tag.FENCES.isTagged(above) || Tag.WALLS.isTagged(above)
                        || Tag.STAIRS.isTagged(above) || Tag.SLABS.isTagged(above) || Tag.DOORS.isTagged(above)) {
                    return true;
                }
            }
        }
        // Natural cliff / escarpment defense (>= 3 block drop to an adjacent outer block)
        int minNeighbor = surfaceY;
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            if (world.isChunkLoaded((x + d[0]) >> 4, (z + d[1]) >> 4)) {
                minNeighbor = Math.min(minNeighbor, world.getHighestBlockYAt(x + d[0], z + d[1], HeightMap.MOTION_BLOCKING_NO_LEAVES));
            }
        }
        return surfaceY - minNeighbor >= 3;
    }

    private static boolean isArchitecturalWallMaterial(Material m) {
        if (Tag.LOGS.isTagged(m) || Tag.PLANKS.isTagged(m) || Tag.STONE_BRICKS.isTagged(m) || Tag.TERRACOTTA.isTagged(m)) return true;
        String n = m.name();
        return n.contains("COBBLESTONE") || n.contains("BRICK") || n.contains("DEEPSLATE")
                || n.contains("SANDSTONE") || n.contains("STONE") && m != Material.STONE && m != Material.GRINDSTONE
                || m == Material.SMOOTH_STONE || m == Material.CALCITE || m == Material.TUFF;
    }

    /** Auto-scans outward from a hall (hx, hz) to detect 4 corner boundary stones or a closed courtyard! */
    public Charters.Bounds autoDetectBounds(World world, int hx, int hy, int hz) {
        // 1. Look for Boundary Stones within 4..44 blocks of the hall
        var westXs = new TreeSet<Integer>();
        var eastXs = new TreeSet<Integer>();
        var northZs = new TreeSet<Integer>();
        var southZs = new TreeSet<Integer>();
        for (int dx = -44; dx <= 44; dx++) {
            for (int dz = -44; dz <= 44; dz++) {
                int x = hx + dx, z = hz + dz;
                if (isBoundaryStone(world, x, z)) {
                    if (x < hx) westXs.add(x);
                    if (x > hx) eastXs.add(x);
                    if (z < hz) northZs.add(z);
                    if (z > hz) southZs.add(z);
                }
            }
        }
        for (int w : westXs.descendingSet()) {
            for (int e : eastXs) {
                if (e - w < 7 || e - w >= 96) continue;
                for (int n : northZs.descendingSet()) {
                    for (int sZ : southZs) {
                        if (sZ - n < 7 || sZ - n >= 96) continue;
                        var candidate = new Charters.Bounds(w, n, e, sZ);
                        if (candidate.contains(hx, hz) && hasFourCornerStones(world, candidate)) {
                            return candidate;
                        }
                    }
                }
            }
        }
        // 2. Ray-cast in 4 cardinal directions for closest fence/wall enclosure
        int w = rayBarrier(world, hx, hy, hz, -1, 0);
        int e = rayBarrier(world, hx, hy, hz, 1, 0);
        int n = rayBarrier(world, hx, hy, hz, 0, -1);
        int sZ = rayBarrier(world, hx, hy, hz, 0, 1);
        if (w != Integer.MIN_VALUE && e != Integer.MIN_VALUE && n != Integer.MIN_VALUE && sZ != Integer.MIN_VALUE) {
            if (e - w >= 7 && e - w < 96 && sZ - n >= 7 && sZ - n < 96) {
                return new Charters.Bounds(w, n, e, sZ);
            }
        }
        return FirstHolding.yard(hx, hz);
    }

    private int rayBarrier(World world, int hx, int hy, int hz, int dx, int dz) {
        for (int step = 3; step <= 47; step++) {
            int x = hx + dx * step, z = hz + dz * step;
            if (isTerrainAdaptiveBarrier(world, x, z, hy)) return dx != 0 ? x : z;
        }
        return Integer.MIN_VALUE;
    }

    // ==================== 2. Two-Layer Land Tenure: Colonization & Tenant Ground Rent ====================

    public ColonizationPolicy colonizationPolicy(String titleId) throws SQLException {
        try (var q = s.sql("SELECT open,ground_rent_pct FROM colonization_policy WHERE title=?", titleId);
             var r = q.executeQuery()) {
            if (r.next()) return new ColonizationPolicy(titleId, r.getInt(1) == 1, r.getInt(2));
        }
        return new ColonizationPolicy(titleId, false, 10);
    }

    public void setColonizationPolicy(String actor, String titleId, boolean open, int rentPercent) throws SQLException {
        require(rentPercent >= 0 && rentPercent <= 25, "招垦什一地租须在 0%–25% 之间");
        new Charters(s).acts(titleId, actor);
        s.update("INSERT OR REPLACE INTO colonization_policy VALUES(?,?,?)", titleId, open ? 1 : 0, rentPercent);
        s.politics.log(null, s.politics.nation(titleId),
                (open ? "颁布开放招垦令（庄园地租 " + rentPercent + "%）" : "关闭自由招垦，改行特许安插"));
    }

    public void grantTenantPermit(String lordActor, String titleId, String settlerActor) throws SQLException {
        new Charters(s).acts(titleId, lordActor);
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        s.update("INSERT OR REPLACE INTO tenant_permit VALUES(?,?,?)", titleId, settlerActor, season + 8);
    }

    /** Allows new players on a fresh server to claim a pioneer settlement permit in NPC-held frontier marches! */
    public void claimNpcFrontierPermit(String settlerActor, String titleId) throws SQLException {
        var t = s.title(titleId);
        require(!Succession.isPlayer(t.seal()) && !"crown".equals(titleId) && !Charters.isEcclesiasticalRank(t.rank()),
                "仅署理边疆藩领可自动核发边垦契帖；玩家领主辖区请向领主请领或待其开放招垦");
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        s.update("INSERT OR REPLACE INTO tenant_permit VALUES(?,?,?)", titleId, settlerActor, season + 8);
    }

    /** True if actor is allowed to establish or expand a private manor (Grundherrschaft) in chunk (cx, cz). */
    public boolean canSettleChunk(String actor, int cx, int cz) throws SQLException {
        String owner = s.owner(cx, cz);
        if (owner == null) return true;
        if (actor.equals(s.title(owner).seal())) return true;
        if (colonizationPolicy(owner).open()) return true;
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        return s.number("SELECT count(*) FROM tenant_permit WHERE title=? AND grantee=? AND expires_season>=?",
                owner, actor, season) > 0;
    }

    public int customaryGroundRentPercent(String manorId) throws SQLException {
        var m = new SettlementRegister(s).manor(manorId);
        String ownerTitle = s.owner(m.x() >> 4, m.z() >> 4);
        if (ownerTitle == null) return 0;
        var t = s.title(ownerTitle);
        if (m.owner().equals(t.seal()) || m.owner().startsWith("公产·")) return 0;
        return colonizationPolicy(ownerTitle).groundRentPercent();
    }

    /** Additional seasonal grain bonus delivered to a depot's lord from tenant manors settled under Grundherrschaft! */
    public int tenantManorGroundRentYield(String titleId) throws SQLException {
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") == null) return 0;
        int rentPct = colonizationPolicy(titleId).groundRentPercent();
        if (rentPct <= 0) return 0;
        var lord = s.title(titleId);
        int tenantPop = 0;
        try (var q = s.sql("SELECT owner,x,z,residents FROM manor"); var r = q.executeQuery()) {
            while (r.next()) {
                String mOwner = r.getString(1);
                if (mOwner.equals(lord.seal()) || mOwner.startsWith("公产·")) continue;
                if (titleId.equals(s.owner(r.getInt(2) >> 4, r.getInt(3) >> 4))) {
                    tenantPop += r.getInt(4);
                }
            }
        }
        return (tenantPop / 100) * rentPct / 5; // e.g., 200 tenant residents @ 10% rent -> +4 wheat tribute
    }

    // ==================== 3. Organic Multi-Stage Territorialization & Feudum Oblatum ====================

    /**
     * Stage 1 Territorialization: Immediate Pioneer Core (草创自主领, 1-4 contiguous chunks)
     * for an Allodial manor (>= 100 residents) in unclaimed land without waiting 24 real hours idle!
     */
    public int foundPioneerAllod(String actor, String manorId, boolean joinEmpire) throws SQLException {
        return s.atomic(() -> {
            var reg = new SettlementRegister(s);
            var m = reg.manor(manorId);
            require(m.owner().equals(actor), "须由庄园主本人创立草创领");
            require(m.residents() >= 100, "草创领至少需要 100 名常住庄民");
            int seatCx = m.x() >> 4, seatCz = m.z() >> 4;
            require(s.owner(seatCx, seatCz) == null, "本庄所在区块已处于既有领邦管辖之下（属庄园私领 Grundherrschaft）");
            require(s.value("SELECT id FROM title WHERE id=?", manorId) == null, "该庄园代号已登记为领地头衔");
            require(joinEmpire || s.politics.choiceOpen(), "首位玩家皇帝即位前，新创领地自动归入帝国架构");

            var claimed = new ArrayList<int[]>();
            claimed.add(new int[]{seatCx, seatCz});
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int[] d : dirs) {
                if (claimed.size() >= 4) break;
                int nx = seatCx + d[0], nz = seatCz + d[1];
                if (s.owner(nx, nz) == null && hasLocalInfrastructure(manorId, nx, nz)) {
                    claimed.add(new int[]{nx, nz});
                }
            }

            String initialRank = joinEmpire ? "男爵" : "伯爵";
            s.titleRow(manorId, m.name(), initialRank, null, "草创自主领", actor, seatCx, seatCz);
            s.politics.newNation(manorId, joinEmpire, false);
            s.update("INSERT OR REPLACE INTO capital VALUES(?,?)", manorId, manorId);
            for (int[] c : claimed) {
                s.update("INSERT INTO land VALUES(?,?,?)", c[0], c[1], manorId);
            }
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='office'") != null) {
                int period = Math.max(1, s.number("SELECT v FROM setting WHERE k='period'"));
                s.update("INSERT OR IGNORE INTO office(id,start,hereditary) VALUES(?,?,1)", manorId, period);
            }
            s.politics.log(joinEmpire ? Politics.EMPIRE : null, manorId,
                    "依草创高权确立【" + m.name() + "】（" + initialRank + "），领辖核心 " + claimed.size() + " 区块");
            return claimed.size();
        });
    }

    private boolean hasLocalInfrastructure(String manorId, int cx, int cz) throws SQLException {
        var m = new SettlementRegister(s).manor(manorId);
        var b = m.estate();
        // Overlaps manor yard itself
        if ((b.west() >> 4) <= cx && cx <= (b.east() >> 4) && (b.north() >> 4) <= cz && cz <= (b.south() >> 4)) return true;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_road'") != null
                && s.number("SELECT count(*) FROM chunk_road WHERE cx=? AND cz=?", cx, cz) > 0) return true;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='mill'") != null
                && s.number("SELECT count(*) FROM mill WHERE manor=? AND (x>>4)=? AND (z>>4)=?", manorId, cx, cz) > 0) return true;
        return false;
    }

    /** Registers a High Jurisdiction Court Pillar / Roland Statue (高等司法罗兰柱 Blutgericht / Marktkreuz). */
    public void registerCourtPillar(String actor, String titleId, int x, int y, int z) throws SQLException {
        new Charters(s).acts(titleId, actor);
        int cx = x >> 4, cz = z >> 4;
        require(titleId.equals(s.owner(cx, cz)), "高等司法罗兰柱须立于本领已辖区块之内");
        s.update("INSERT OR REPLACE INTO court_pillar VALUES(?,?,?,?,?,?)", cx, cz, titleId, x, y, z);
        s.politics.log(null, s.politics.nation(titleId), "于区块 (" + cx + "," + cz + ") 树立高等司法法柱（Blutgericht）");
    }

    public boolean hasCourtPillarNear(String titleId, int cx, int cz) throws SQLException {
        return s.number("""
            SELECT count(*) FROM court_pillar
            WHERE title=? AND abs(cx-?)<=1 AND abs(cz-?)<=1""", titleId, cx, cz) > 0;
    }

    /**
     * Computes Territorial Radiance (高权辐射积分) of titleId onto adjacent unclaimed chunk (cx, cz):
     * - Contiguous owned border sides: +1 per shared border edge
     * - Nearby Court Pillar (distance <= 2 chunks): +3
     * - Paved road or waterway on target chunk: +2
     * - Patrol, crossing, mine, or manor structure on/next to target chunk: +2
     */
    public int chunkRadiance(String titleId, int cx, int cz) throws SQLException {
        if (s.owner(cx, cz) != null) return 0;
        int score = 0;
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            if (titleId.equals(s.owner(cx + d[0], cz + d[1]))) score += 1;
        }
        if (score == 0) return 0; // Must be contiguous!
        if (s.number("SELECT count(*) FROM court_pillar WHERE title=? AND abs(cx-?)<=2 AND abs(cz-?)<=2", titleId, cx, cz) > 0) {
            score += 3;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='chunk_road'") != null
                && s.number("SELECT count(*) FROM chunk_road WHERE cx=? AND cz=?", cx, cz) > 0) {
            score += 2;
        }
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='road_patrol'") != null
                && s.number("SELECT count(*) FROM road_patrol WHERE polity=? AND until_season>=? AND abs(cx-?)<=2 AND abs(cz-?)<=2",
                titleId, season, cx, cz) > 0) {
            score += 2;
        }
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='manor'") != null
                && s.number("SELECT count(*) FROM manor WHERE (west>>4)<=? AND (east>>4)>=? AND (north>>4)<=? AND (south>>4)>=?",
                cx, cx, cz, cz) > 0) {
            score += 2;
        }
        return score;
    }

    /** Stage 2 Territorialization: Organic infrastructure-driven expansion (threshold >= 3 radiance + population backing). */
    public void expandByRadiance(String actor, String titleId, int targetCx, int targetCz) throws SQLException {
        s.atomic(() -> {
            var t = new Charters(s).acts(titleId, actor);
            require(!t.charter().equals("流官") && !t.charter().equals("收益封契"), "流官或收益封契不可自行拓边");
            require(s.owner(targetCx, targetCz) == null, "目标区块已有领邦管辖");
            require(s.number("SELECT count(*) FROM claim WHERE state='公示中' AND west<=? AND east>=? AND north<=? AND south>=?",
                    targetCx, targetCx, targetCz, targetCz) == 0, "目标区块正处于边界争议公示中");
            int rad = chunkRadiance(titleId, targetCx, targetCz);
            require(rad >= 3, "该区块高权辐射不足（当前 " + rad + "/3 点）—— 请先铺筑通达道路、树立高等司法柱、派驻巡防或延伸庄院");

            int currentChunks = s.number("SELECT count(*) FROM land WHERE title=?", titleId);
            int pop = s.number("""
                SELECT coalesce(sum(m.residents),0) FROM manor m
                JOIN land l ON l.x=(m.x>>4) AND l.z=(m.z>>4)
                WHERE l.title=?""", titleId);
            int requiredPop = 100 * Math.ceilDiv(currentChunks + 1, 6);
            require(pop >= requiredPop, "领地常住人口不足以支撑新拓疆域（需 " + requiredPop + " 人，当前 " + pop + " 人）");

            s.update("INSERT INTO land VALUES(?,?,?)", targetCx, targetCz, titleId);
            s.politics.log(null, s.politics.nation(titleId),
                    "依高权设施辐射（" + rad + " 点）有机领地化并入区块 (" + targetCx + "," + targetCz + ")");
            return null;
        });
    }

    /**
     * Stage 3 Territorialization: Feudum Oblatum (献地受封 Aufgetragenes Lehen) —
     * An Allodial lord offers their independent/allodial territory to a higher-shield Overlord (Emperor or Prince)
     * and receives it back as a protected hereditary fief with guaranteed Light Tax (轻赋 50%).
     */
    public void offerFeudumOblatum(String vassalActor, String allodTitleId, String overlordTitleId) throws SQLException {
        s.atomic(() -> {
            var allod = new Charters(s).acts(allodTitleId, vassalActor);
            var overlord = s.title(overlordTitleId);
            require(allod.parent() == null && !"crown".equals(allodTitleId), "仅无直属封君的自主领（Allod）可行献地受封");
            require(!vassalActor.equals(overlord.seal()), "不能向本人献地受封");
            int lordShield = Charters.heerschild(overlord.rank());
            int vassalShield = Charters.heerschild(allod.rank());
            require(lordShield < vassalShield, "受献宗主军盾（" + Charters.heerschildLabel(overlord.rank())
                    + "）须高于献地领主军盾（" + Charters.heerschildLabel(allod.rank()) + "）");

            s.update("UPDATE title SET parent=?,charter='献地封契' WHERE id=?", overlordTitleId, allodTitleId);
            if ("crown".equals(overlordTitleId)) {
                if (!s.politics.member(Politics.EMPIRE, allodTitleId)) {
                    s.update("INSERT OR IGNORE INTO member VALUES(?,?,0,0)", Politics.EMPIRE, allodTitleId);
                }
            } else {
                String overlordNation = s.politics.nation(overlordTitleId);
                if (overlordNation != null) {
                    s.update("UPDATE affiliation SET nation=? WHERE nation=?", overlordNation, allodTitleId);
                    s.update("DELETE FROM member WHERE nation=?", allodTitleId);
                }
            }
            if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='feudal_contract'") != null) {
                int season = s.number("SELECT v FROM setting WHERE k='season'");
                s.update("""
                    INSERT OR REPLACE INTO feudal_contract(fief,tax_tier,levy_tier,rights,grievance,modified_season,modified_ruler)
                    VALUES(?,1,2,0,0,?,?)""", allodTitleId, season, overlord.seal());
            }
            s.update("INSERT INTO instrument(title,period,event) VALUES(?,COALESCE((SELECT v FROM setting WHERE k='period'),1),?)",
                    allodTitleId, "行献地受封礼（Feudum Oblatum）归附 " + overlord.name() + "，享轻赋保障");
            return null;
        });
    }

    // ==================== 4. Gesamthand Co-Investiture & Leihezwang Enforcement ====================

    /** Registers a mutual Gesamthand (家族联手受封互保) inheritance pact between two sibling fiefs under the same liege. */
    public void registerGesamthand(String liegeActor, String fiefA, String fiefB) throws SQLException {
        require(!fiefA.equals(fiefB), "联手受封须指定两处不同采邑");
        var a = s.title(fiefA);
        var b = s.title(fiefB);
        require(a.parent() != null && a.parent().equals(b.parent()), "联手受封的两处采邑须归属同一封君");
        new Charters(s).acts(a.parent(), liegeActor);
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        String first = fiefA.compareTo(fiefB) < 0 ? fiefA : fiefB;
        String second = fiefA.compareTo(fiefB) < 0 ? fiefB : fiefA;
        s.update("INSERT OR REPLACE INTO gesamthand_pact VALUES(?,?,?,?)", first, second, a.parent(), season);
        s.update("INSERT INTO instrument(title,period,event) VALUES(?,COALESCE((SELECT v FROM setting WHERE k='period'),1),?)",
                fiefA, "封君核准与【" + b.name() + "】缔结家族联手受封互保契（Gesamthand）");
    }

    public String gesamthandPartnerHolder(String fiefId) throws SQLException {
        String partnerFief = s.value("""
            SELECT CASE WHEN fief_a=? THEN fief_b ELSE fief_a END
            FROM gesamthand_pact WHERE fief_a=? OR fief_b=? LIMIT 1""", fiefId, fiefId, fiefId);
        if (partnerFief == null) return null;
        String seal = s.title(partnerFief).seal();
        return Succession.VACANT.equals(seal) ? null : seal;
    }

    /** Records an escheated Shield-3 Banner Fief (旗章诸侯领) reverted to the Crown, starting the 4-season Leihezwang clock! */
    public void recordBannerFiefEscheat(String fiefName, String rank) throws SQLException {
        if (!Charters.isBannerFiefRank(rank)) return;
        int season = s.number("SELECT v FROM setting WHERE k='season'");
        s.update("INSERT INTO withheld_banner_fief(fief_name,rank,reverted_season) VALUES(?,?,?)", fiefName, rank, season);
    }

    public void markBannerFiefRegranted() throws SQLException {
        s.update("""
            UPDATE withheld_banner_fief SET regranted=1
            WHERE id=(SELECT id FROM withheld_banner_fief WHERE regranted=0 ORDER BY reverted_season LIMIT 1)""");
    }

    /** Enforces HRE Leihezwang (强制再分封惯例): withholding reverted Banner Fiefs > 4 seasons incurs Noble anger & Tyranny! */
    public int enforceLeihezwang(int currentSeason) throws SQLException {
        int crownLevel = 2;
        if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='crown_authority'") != null) {
            String raw = s.value("SELECT level FROM crown_authority WHERE polity='crown'");
            if (raw != null) crownLevel = Integer.parseInt(raw);
        }
        if (crownLevel >= 4) return 0; // Absolute Crown Authority overrides Leihezwang custom
        int overdue = s.number("""
            SELECT count(*) FROM withheld_banner_fief
            WHERE regranted=0 AND (? - reverted_season) > 4""", currentSeason);
        if (overdue > 0) {
            if (realm != null && realm.contracts != null) realm.contracts.addTyranny("crown", 5 * overdue);
            else if (s.value("SELECT name FROM sqlite_master WHERE type='table' AND name='ruler_tyranny'") != null) {
                int cur = s.number("SELECT tyranny FROM ruler_tyranny WHERE polity='crown'");
                s.update("INSERT OR REPLACE INTO ruler_tyranny VALUES('crown',?)", Math.min(200, cur + 5 * overdue));
            }
            if (realm != null && realm.estates != null) {
                realm.estates.adjustSatisfaction("crown", EstatesLedger.Estate.NOBILITY, -8 * overdue);
            }
        }
        return overdue;
    }

    // ==================== 5. Player Dialog & Command Interface ====================

    public void handleCommand(Player p, String[] a) throws SQLException {
        String actor = p.getUniqueId().toString();
        String sub = a.length >= 2 ? a[1].toLowerCase(Locale.ROOT) : "menu";
        switch (sub) {
            case "autoyard" -> {
                Block target = p.getTargetBlockExact(6);
                Location ref = target != null && (target.getType() == Material.LECTERN || target.getType() == Material.CRAFTING_TABLE)
                        ? target.getLocation() : p.getLocation();
                Charters.Bounds b = autoDetectBounds(realm.world, ref.getBlockX(), ref.getBlockY(), ref.getBlockZ());
                measuredBounds.put(p.getUniqueId(), b);
                renderBoundsParticles(b, Particle.END_ROD);
                boolean stones = hasFourCornerStones(realm.world, b);
                p.sendMessage(Component.text("◆ 自动识界完成：西 " + b.west() + " 北 " + b.north() + " 东 " + b.east() + " 南 " + b.south()
                        + (stones ? "（已识别四角界碑敞田村）" : ""), NamedTextColor.GOLD));
                openTerritorialDialog(p);
            }
            case "pioneer" -> {
                RealmService.usage(a.length >= 3, "territorialize pioneer <庄园ID> [入帝|独立]");
                boolean join = a.length < 4 || !"独立".equals(a[3]);
                var m = realm.manors.register.manor(a[2]);
                realm.manors.inspect(m);
                int chunks = foundPioneerAllod(actor, a[2], join);
                realm.changed();
                p.sendMessage(Component.text("◆ 草创高权成立：【" + m.name() + "】已领地化核心 " + chunks + " 区块！", NamedTextColor.GOLD));
                openTerritorialDialog(p);
            }
            case "pillar" -> {
                RealmService.usage(a.length == 3, "territorialize pillar <领地头衔ID>");
                Block b = p.getTargetBlockExact(6);
                require(b != null && isBoundaryStone(realm.world, b.getX(), b.getZ()),
                        "请瞄准一座立有火把/灯笼/旗帜的雕纹石砖、磁石或石砖墙【高等司法法柱】");
                registerCourtPillar(actor, a[2], b.getX(), b.getY(), b.getZ());
                realm.changed();
                p.sendMessage(Component.text("◆ 已确立【" + s.title(a[2]).name() + "】高等司法罗兰柱（周围控制度 +10%，拓边辐射 +3）！", NamedTextColor.GOLD));
                openTerritorialDialog(p);
            }
            case "radiate" -> {
                RealmService.usage(a.length == 3, "territorialize radiate <领地头衔ID>");
                int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
                expandByRadiance(actor, a[2], cx, cz);
                realm.changed();
                p.sendMessage(Component.text("◆ 高权辐射并入：脚下区块 (" + cx + "," + cz + ") 已正式并入【" + s.title(a[2]).name() + "】！", NamedTextColor.GOLD));
                openTerritorialDialog(p);
            }
            case "colonize" -> {
                RealmService.usage(a.length >= 4, "territorialize colonize <领地ID> <open|close> [地租0-25]");
                boolean open = a[3].equalsIgnoreCase("open") || a[3].equals("开放");
                int rent = a.length >= 5 ? Integer.parseInt(a[4]) : 10;
                setColonizationPolicy(actor, a[2], open, rent);
                realm.changed();
                openTerritorialDialog(p);
            }
            case "frontierpermit" -> {
                RealmService.usage(a.length == 3, "territorialize frontierpermit <边疆领ID>");
                claimNpcFrontierPermit(actor, a[2]);
                p.sendMessage(Component.text("◆ 已领受【" + s.title(a[2]).name() + "】边疆招垦契帖，可前往其辖境选址立庄！", NamedTextColor.GOLD));
                openTerritorialDialog(p);
            }
            case "oblatum" -> {
                RealmService.usage(a.length == 4, "territorialize oblatum <本领自主地ID> <受献宗主头衔ID>");
                offerFeudumOblatum(actor, a[2], a[3]);
                realm.changed();
                p.sendMessage(Component.text("◆ 献地受封礼成：【" + s.title(a[2]).name() + "】已归附【"
                        + s.title(a[3]).name() + "】并获轻赋封契保障！", NamedTextColor.GOLD));
                openTerritorialDialog(p);
            }
            case "gesamthand" -> {
                RealmService.usage(a.length == 4, "territorialize gesamthand <封邑A> <封邑B>");
                registerGesamthand(actor, a[2], a[3]);
                p.sendMessage(Component.text("◆ 已核准【" + s.title(a[2]).name() + "】与【" + s.title(a[3]).name() + "】联手受封互保契！", NamedTextColor.GOLD));
                openTerritorialDialog(p);
            }
            default -> openTerritorialDialog(p);
        }
    }

    public void openTerritorialDialog(Player p) throws SQLException {
        String actor = p.getUniqueId().toString();
        int cx = p.getLocation().getBlockX() >> 4, cz = p.getLocation().getBlockZ() >> 4;
        String chunkOwner = s.owner(cx, cz);
        var body = new ArrayList<DialogBody>();
        var buttons = new ArrayList<ActionButton>();

        Charters.Bounds draft = measuredBounds.get(p.getUniqueId());
        body.add(text("【现场踏勘与四角界碑】\n潜行手持【木棍或木锹】右键两处对角方块即可免坐标立界桩（实时显示粒子界线）。除传统栅栏/石墙/峭壁围院外，在院落四角竖立【雕纹石砖/磁石/石墙 + 火把或旗帜】即可按中世纪【敞田界碑村（Hufendorf）】免全围栏立庄！"));
        if (draft != null) {
            body.add(text("当前已测庄界：西 " + draft.west() + " 北 " + draft.north() + " 东 " + draft.east() + " 南 " + draft.south()
                    + "（" + (draft.east() - draft.west() + 1) + "×" + (draft.south() - draft.north() + 1) + " 格）"));
        }
        buttons.add(command("自动探测眼前庄界", "realm territorialize autoyard"));

        if (chunkOwner == null) {
            body.add(text("脚下区块 (" + cx + ", " + cz + ")：无主荒野（可自由立庄建立自主地 Allod，或由邻近领邦凭高权设施辐射并入）"));
        } else {
            var pol = colonizationPolicy(chunkOwner);
            var ot = s.title(chunkOwner);
            body.add(text("脚下区块 (" + cx + ", " + cz + ")：归属【" + ot.name() + "】（" + Charters.heerschildLabel(ot.rank())
                    + "）　｜　招垦政策：" + (pol.open() ? "开放招垦（什一地租 " + pol.groundRentPercent() + "%）" : "特许安插")));
            if (!Succession.isPlayer(ot.seal()) && !"crown".equals(chunkOwner) && !Charters.isEcclesiasticalRank(ot.rank())) {
                buttons.add(command("申领 " + ot.name() + " 边垦契帖", "realm territorialize frontierpermit " + chunkOwner));
            }
        }

        for (String mid : realm.diplomacy.column("SELECT id FROM manor WHERE owner=? ORDER BY id", actor)) {
            var m = realm.manors.register.manor(mid);
            if (s.owner(m.x() >> 4, m.z() >> 4) == null && m.residents() >= 100) {
                buttons.add(command("草创领地化 · " + m.name(), "realm territorialize pioneer " + mid));
            }
        }

        for (String tid : realm.diplomacy.column("SELECT id FROM title WHERE seal=? AND lawful=? ORDER BY id", actor, actor)) {
            var t = s.title(tid);
            if ("流官".equals(t.charter()) || "收益封契".equals(t.charter())) continue;
            var pol = colonizationPolicy(tid);
            buttons.add(command((pol.open() ? "关闭招垦 · " : "开放招垦(10%) · ") + t.name(),
                    "realm territorialize colonize " + tid + (pol.open() ? " close 10" : " open 10")));
            if (tid.equals(chunkOwner)) {
                buttons.add(command("立高等司法柱 · " + t.name(), "realm territorialize pillar " + tid));
            } else if (chunkOwner == null) {
                int rad = chunkRadiance(tid, cx, cz);
                if (rad > 0) {
                    buttons.add(command("高权辐射并入脚下(" + rad + "/3) · " + t.name(), "realm territorialize radiate " + tid));
                }
            }
            if (t.parent() == null && !"crown".equals(tid) && Charters.heerschild(t.rank()) > 1) {
                buttons.add(command("向帝国献地受封 · " + t.name(), "realm territorialize oblatum " + tid + " crown"));
            }
        }

        buttons.add(command("安家与建庄手册", "realm start"));
        buttons.add(command("返回经营簿", "realm journal"));
        show(p, "庄园踏勘与渐进领地化", body, List.of(), buttons, 2);
    }
}
