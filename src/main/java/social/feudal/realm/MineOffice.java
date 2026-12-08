package social.feudal.realm;

import java.sql.SQLException;
import java.util.*;
import java.util.logging.Level;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import social.feudal.transport.*;
import static social.feudal.realm.RealmStore.require;
import static social.feudal.ui.Menus.*;

/**
 * Chartered domain mining pit:
 * - Requires physical Iron Pickaxe wear (no Mending) AND Pit-Prop Timber shoring every 3 shifts
 *   (1x Woodland Structural Heartwood or 4x emergency logs), coupling Highland mining to Woodland timber trade!
 * - Scales pit ore yield by both Regional Biome RGO and 5-Tier Chunk Geological Richness (Barren -> Motherlode).
 */
final class MineOffice {
    private final RealmService r;
    private final RealmStore s;
    private final NamespacedKey receipt, pickUsed, propUsed;
    private final FootNavigation walking;

    MineOffice(RealmService r) throws SQLException {
        this.r = r;
        s = r.store;
        receipt = new NamespacedKey(r.plugin, "mining_receipt");
        pickUsed = new NamespacedKey(r.plugin, "pit_pick_used");
        propUsed = new NamespacedKey(r.plugin, "pit_prop_used");
        walking = new FootNavigation(r.plugin);
        s.update("""
            CREATE TABLE IF NOT EXISTS pit(id TEXT PRIMARY KEY,title TEXT REFERENCES title(id),x INTEGER,y INTEGER,z INTEGER,
            cx INTEGER,cz INTEGER,UNIQUE(cx,cz))""");
        s.update("""
            CREATE TABLE IF NOT EXISTS pit_shift(id INTEGER PRIMARY KEY,pit TEXT REFERENCES pit(id),x INTEGER,y INTEGER,z INTEGER,
            kind INTEGER,stage INTEGER DEFAULT 0,status TEXT)""");
        s.update("CREATE TABLE IF NOT EXISTS pit_contract(pit TEXT PRIMARY KEY REFERENCES pit(id),issuer TEXT,operator TEXT)");
        s.update("""
            CREATE TRIGGER IF NOT EXISTS convey_pit AFTER UPDATE OF title ON land WHEN NEW.title<>OLD.title BEGIN
              DELETE FROM pit_contract WHERE pit IN (SELECT id FROM pit WHERE cx=NEW.x AND cz=NEW.z);
              UPDATE pit SET title=NEW.title WHERE cx=NEW.x AND cz=NEW.z;
            END""");
        s.update("CREATE UNIQUE INDEX IF NOT EXISTS pit_active ON pit_shift(pit) WHERE stage<3");
        Bukkit.getScheduler().runTaskTimer(r.plugin, this::tick, 80, 10);
    }

    private record Pit(String id, String title, Block bin) {}

    private Pit pit(String id) throws SQLException {
        try (var q = s.sql("SELECT * FROM pit WHERE id=?", id); var row = q.executeQuery()) {
            require(row.next(), "未知矿场");
            return new Pit(id, row.getString("title"), r.world.getBlockAt(row.getInt("x"), row.getInt("y"), row.getInt("z")));
        }
    }

    private Location approach(Block b) {
        for (var face : List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)) {
            var n = b.getRelative(face);
            if ((n.getX() >> 4) == (b.getX() >> 4) && (n.getZ() >> 4) == (b.getZ() >> 4) && n.isPassable() && !n.isLiquid() && n.getRelative(BlockFace.UP).isPassable()
                    && n.getRelative(BlockFace.DOWN).getType().isSolid()) return n.getLocation().add(.5, 0, .5);
        }
        return null;
    }

    private void site(Pit pit) throws SQLException {
        var b = pit.bin();
        require(pit.title().equals(s.owner(b.getX() >> 4, b.getZ() >> 4)), "矿口辖权已变，须由新领重新接管");
        require(b.getState() instanceof Barrel && approach(b) != null, "请修复坑口矿桶和装卸通路");
        boolean timber = false, bench = false;
        for (var face : List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)) {
            var n = b.getRelative(face);
            if ((n.getX() >> 4) != (b.getX() >> 4) || (n.getZ() >> 4) != (b.getZ() >> 4)) continue;
            timber |= Tag.LOGS.isTagged(n.getType()) && Tag.LOGS.isTagged(n.getRelative(BlockFace.UP).getType());
            bench |= n.getType() == Material.CRAFTING_TABLE;
        }
        require(timber && bench, "坑口桶旁须有两格高木支柱、工作台和可通行的装卸位");
    }

    private void consumePitPropIfDue(int shiftId, Barrel bin) {
        if (shiftId % 3 != 1) return;
        if (bin.getPersistentDataContainer().getOrDefault(propUsed, PersistentDataType.INTEGER, -1) == shiftId) return;
        Inventory inv = bin.getInventory();
        if (r.resources != null) {
            for (int i = 0; i < inv.getSize(); i++) {
                ItemStack st = inv.getItem(i);
                if (r.resources.isSpecialty(st, RegionalResourceOverhaul.SpecialtyGood.STRUCTURAL_HEARTWOOD)) {
                    inv.setItem(i, st.getAmount() == 1 ? null : st.asQuantity(st.getAmount() - 1));
                    bin.getPersistentDataContainer().set(propUsed, PersistentDataType.INTEGER, shiftId);
                    bin.update(false, false);
                    return;
                }
            }
        }
        int logsAvail = 0;
        for (ItemStack st : inv.getContents()) {
            if (st != null && Tag.LOGS.isTagged(st.getType())) logsAvail += st.getAmount();
        }
        require(logsAvail >= 4, "矿道防塌支护缺【栋梁硬木 ×1】（或应急原木 ×4），请自林莽猎场购入坑木置入坑口矿桶");
        int left = 4;
        for (int i = 0; i < inv.getSize() && left > 0; i++) {
            ItemStack st = inv.getItem(i);
            if (st == null || !Tag.LOGS.isTagged(st.getType())) continue;
            int take = Math.min(left, st.getAmount());
            inv.setItem(i, st.getAmount() == take ? null : st.asQuantity(st.getAmount() - take));
            left -= take;
        }
        bin.getPersistentDataContainer().set(propUsed, PersistentDataType.INTEGER, shiftId);
        bin.update(false, false);
    }

    void run(Player p, String[] a) throws SQLException {
        r.inWorld(p);
        var actor = p.getUniqueId().toString();
        var target = p.getTargetBlockExact(6);
        if (a[0].equals("sample")) {
            require(target != null && MineralRegister.kind(target.getType()) != 0, "请瞄准露出的铁、铜或金矿面");
            var zone = ProximityControl.Zone.at(r.world, target.getX(), target.getY(), target.getZ());
            var tier = r.geology != null
                    ? r.geology.prospectChunk(actor, target.getX() >> 4, target.getZ() >> 4).mineralTier()
                    : GeologicalWorldGen.RichnessTier.STANDARD;
            int k = MineralRegister.kind(target.getType());
            int base = RegionalResourceOverhaul.computeGeologicalYield(zone, MineralRegister.categoryOfKind(k), true, target.getY(), 20);
            int est = GeologicalWorldGen.scaleMinedYield(base, tier, 20);
            p.sendMessage(r.minerals.available(target)
                    ? "已验天然工作面（" + zone.label + " · 【" + tier.label + "】）· 预计单班产出："
                    + (est >= 3 ? "特富三倍脉(×" + est + ")" : est == 2 ? "富集双倍脉(×2)" : est == 1 ? "可采标准脉(×1)" : "贫瘠伴生层（建议跨邦进口）")
                    : "工作面已采或未经天然来源核验。");
            return;
        }
        RealmService.usage(a.length == (a[0].equals("minegrant") ? 3 : 2), a[0] + " 矿场代号" + (a[0].equals("minegrant") ? " 在线承包人|收回" : ""));
        if (a[0].equals("mineopen")) {
            Politics.id(a[1]);
            require(target != null && target.getType() == Material.BARREL, "请瞄准矿口仓桶");
            int cx = target.getX() >> 4, cz = target.getZ() >> 4;
            String title = s.owner(cx, cz);
            require(title != null, "大型矿场须在已建领区块内");
            require(s.title(title).seal().equals(actor), "须由本领唯一实际持印人批准");
            var mine = new Pit(a[1], title, target);
            site(mine);
            require(s.number("SELECT count(*) FROM mineral_map WHERE cx=? AND cz=?", cx, cz) > 0, "请在已核验地质的新矿区设场");
            require(s.number("SELECT count(*) FROM pit WHERE id=? OR (cx=? AND cz=?)", a[1], cx, cz) == 0, "矿名或本区块已有登记");
            s.update("INSERT INTO pit VALUES(?,?,?,?,?,?,?)", a[1], title, target.getX(), target.getY(), target.getZ(), cx, cz);
        }
        var pit = pit(a[1]);
        if (a[0].equals("minegrant")) {
            require(s.title(pit.title()).seal().equals(actor), "须由本领持印人签署特许");
            if (a[2].equals("收回")) s.update("DELETE FROM pit_contract WHERE pit=?", pit.id());
            else {
                var contractor = Bukkit.getPlayerExact(a[2]);
                require(contractor != null, "请填写在线承包人名称");
                s.update("INSERT OR REPLACE INTO pit_contract VALUES(?,?,?)", pit.id(), actor, contractor.getUniqueId().toString());
            }
        }
        if (a[0].equals("minework")) {
            site(pit);
            String holder = s.title(pit.title()).seal();
            require(holder.equals(actor) || s.number("SELECT count(*) FROM pit_contract WHERE pit=? AND issuer=? AND operator=?", pit.id(), holder, actor) > 0,
                    "须由本领持印人或在任持印人特许的承包人派班");
            require(target != null && target.getChunk().equals(pit.bin().getChunk()) && r.minerals.available(target), "请瞄准本矿区内尚未开采的天然矿面");
            require(approach(target) != null, "请在工作面旁开通步行矿道");
            require(s.number("SELECT count(*) FROM pit_shift WHERE pit=? AND stage<3", pit.id()) == 0, "请待本班交矿");
            String donor = null;
            for (String manor : r.diplomacy.column("SELECT id FROM dwelling_jurisdiction WHERE title=? ORDER BY id", pit.title())) {
                var holding = r.manors.register.manor(manor);
                if ((holding.owner().equals(actor) || r.manors.register.manages(holding, holder)) && r.labor.remaining(manor, r.manors.register.season()) >= 4) {
                    donor = manor;
                    break;
                }
            }
            require(donor != null, "请先在本领保有四个可支配庄户工时");
            final String workforce = donor;
            s.atomic(() -> {
                s.update("INSERT INTO pit_shift(pit,x,y,z,kind,status) VALUES(?,?,?,?,?,'准备出工')",
                        pit.id(), target.getX(), target.getY(), target.getZ(), MineralRegister.kind(target.getType()));
                r.labor.reserve(workforce, 4, "采矿/" + s.number("SELECT last_insert_rowid()"));
                return null;
            });
        }
        String state = s.value("SELECT status FROM pit_shift WHERE pit=? ORDER BY id DESC LIMIT 1", pit.id());
        var zone = ProximityControl.Zone.at(r.world, pit.bin().getX(), pit.bin().getY(), pit.bin().getZ());
        var minTier = r.geology != null
                ? r.geology.profileAt(pit.bin().getX() >> 4, pit.bin().getZ() >> 4).mineralTier()
                : GeologicalWorldGen.RichnessTier.STANDARD;
        var buttons = new ArrayList<io.papermc.paper.registry.data.dialog.ActionButton>();
        buttons.add(command("查验眼前矿面", "realm sample"));
        buttons.add(command("派班采眼前矿面", "realm minework " + pit.id()));
        if (s.title(pit.title()).seal().equals(actor)) {
            buttons.add(command("签发经营特许", "realm minegrantform " + pit.id()));
            buttons.add(command("收回特许", "realm minegrant " + pit.id() + " 收回"));
        }
        buttons.add(command("地质探矿与王脉", "realm prospect"));
        buttons.add(command("跨邦坑木与矿石贸易", "realm trade"));
        show(p, "领地矿场 · " + pit.id(), List.of(
                        text("所属领地　" + s.title(pit.title()).name() + "　｜　地质产区：" + zone.label + " · 【" + minTier.label + " (" + minTier.oreMultiplierPercent + "%)】"),
                        text("耗材与供应链：矿口桶内须备【实物铁镐】（每班磨损 10 点，经验修补已封印）及坑道支护木（每 3 班消耗林区【栋梁硬木 ×1】或应急原木 ×4）。"),
                        text("最近班次　" + (state == null ? "待派工" : state))),
                List.of(), buttons, 2);
    }

    private void tick() {
        if (Bukkit.getOnlinePlayers().isEmpty()) return;
        try {
            for (String key : r.diplomacy.column("SELECT id FROM pit_shift WHERE stage<3 ORDER BY id")) {
                int id = Integer.parseInt(key);
                try { step(id); } catch (IllegalArgumentException ex) { status(id, ex.getMessage()); }
            }
        } catch (SQLException ex) { r.plugin.getLogger().log(Level.WARNING, "矿场账务待复核", ex); }
    }

    private void status(int id, String msg) throws SQLException { s.update("UPDATE pit_shift SET status=? WHERE id=? AND status<>?", msg, id, msg); }

    private void step(int id) throws SQLException {
        Block face;
        int stage, kind;
        Pit pit;
        try (var q = s.sql("SELECT * FROM pit_shift WHERE id=?", id); var row = q.executeQuery()) {
            if (!row.next()) return;
            pit = pit(row.getString("pit"));
            stage = row.getInt("stage");
            kind = row.getInt("kind");
            face = r.world.getBlockAt(row.getInt("x"), row.getInt("y"), row.getInt("z"));
        }
        Block b = pit.bin();
        if (!r.world.isChunkLoaded(b.getX() >> 4, b.getZ() >> 4)) return;
        site(pit);
        var bin = (Barrel) b.getState();
        String crew = "pit/" + pit.id();
        if (!r.crews.registered(b.getChunk(), crew)) r.crews.staff(b.getChunk(), crew, "矿工", approach(b));
        var team = r.crews.team(b.getChunk(), crew);
        require(team != null, "等候原矿工");
        var npc = team.porter();
        var cargo = new PorterCargo(npc, null);
        if (stage == 0) {
            if (!r.minerals.available(face)) {
                if (cargo.getItem(1) != null) {
                    var home = approach(b);
                    if (npc.getLocation().distanceSquared(home) > .85) { walking.toward(npc, home, 1); return; }
                    require(bin.getInventory().addItem(cargo.getItem(1)).isEmpty(), "矿仓已满，等待归还工具");
                    cargo.setItem(1, null);
                }
                s.update("UPDATE pit_shift SET stage=3,status='工作面已采，撤班' WHERE id=?", id);
                return;
            }
            if (cargo.getItem(1) == null) {
                var home = approach(b);
                if (npc.getLocation().distanceSquared(home) > .85) { walking.toward(npc, home, 1); return; }
                consumePitPropIfDue(id, bin);
                int slot = bin.getInventory().first(Material.IRON_PICKAXE);
                require(slot >= 0, "坑口缺铁镐");
                var pick = bin.getInventory().getItem(slot);
                cargo.setItem(1, pick);
                bin.getInventory().setItem(slot, null);
            }
            var at = approach(face);
            require(at != null, "工作面通路中断");
            if (npc.getLocation().distanceSquared(at) > .85) { walking.toward(npc, at, 1); status(id, "携镐前往工作面"); return; }
            s.atomic(() -> { r.minerals.claim(face); s.update("UPDATE pit_shift SET stage=1,status='采出待装' WHERE id=?", id); return null; });
            npc.swingMainHand();
            face.getWorld().playSound(face.getLocation(), Sound.BLOCK_STONE_BREAK, 1f, .8f);
            stage = 1;
        }
        if (stage == 1) {
            if (npc.getPersistentDataContainer().getOrDefault(pickUsed, PersistentDataType.INTEGER, -1) != id) {
                var pick = cargo.getItem(1);
                require(pick != null && pick.getType() == Material.IRON_PICKAXE, "请复核本班现场铁镐");
                cargo.setItem(1, ProductionTools.afterMineShift(pick));
                npc.getPersistentDataContainer().set(pickUsed, PersistentDataType.INTEGER, id);
            }
            boolean rawCore = face.getType().name().startsWith("RAW_");
            if (MineralRegister.kind(face.getType()) == kind) face.setType(Material.AIR);
            var zone = ProximityControl.Zone.at(r.world, face.getX(), face.getY(), face.getZ());
            var minTier = r.geology != null
                    ? r.geology.profileAt(face.getX() >> 4, face.getZ() >> 4).mineralTier()
                    : GeologicalWorldGen.RichnessTier.STANDARD;
            int roll = Math.floorMod(Objects.hash(face.getX(), face.getY(), face.getZ(), id), 100);
            int baseYield = RegionalResourceOverhaul.computeGeologicalYield(zone, MineralRegister.categoryOfKind(kind), true, face.getY(), roll);
            int yield = rawCore ? Math.max(4, baseYield * 2 + 2)
                    : GeologicalWorldGen.scaleMinedYield(baseYield, minTier, roll);
            ItemStack mined = yield <= 0
                    ? new ItemStack(Material.COBBLESTONE, 2)
                    : new ItemStack(MineralRegister.raw(kind), yield);
            cargo.setItem(0, mined);
            s.update("UPDATE pit_shift SET stage=2,status=? WHERE id=?",
                    yield <= 0 ? "贫脉仅得伴生碎石，背回坑口" : "背矿回坑口（" + minTier.label + " ×" + yield + "）", id);
            return;
        }
        if (bin.getPersistentDataContainer().getOrDefault(receipt, PersistentDataType.INTEGER, -1) != id) {
            var at = approach(b);
            if (npc.getLocation().distanceSquared(at) > .85) { walking.toward(npc, at, 1); return; }
            var held = cargo.getItem(0);
            require(held != null && (held.getType() == MineralRegister.raw(kind) || held.getType() == Material.COBBLESTONE), "等候原班实货");
            require(bin.getSnapshotInventory().addItem(held.clone()).isEmpty(), "矿仓已满，等待卸货");
            var pick = cargo.getItem(1);
            if (pick != null) require(bin.getSnapshotInventory().addItem(pick.clone()).isEmpty(), "请留一格归还铁镐");
            bin.getPersistentDataContainer().set(receipt, PersistentDataType.INTEGER, id);
            require(bin.update(false, false), "请修复坑口仓");
        }
        cargo.setItem(0, null);
        cargo.setItem(1, null);
        s.update("UPDATE pit_shift SET stage=3,status='已交矿入仓' WHERE id=?", id);
    }
}
