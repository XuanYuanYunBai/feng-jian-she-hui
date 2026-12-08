package social.feudal.realm;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapView;
import org.bukkit.plugin.java.JavaPlugin;
import social.feudal.freight.FreightService;

public final class RealmService implements CommandExecutor, AutoCloseable {
    final JavaPlugin plugin;
    final World world;
    final RealmStore store;
    final RealmDialogs dialogs;
    final DiplomacyDesk diplomacy;
    final Contributions contributions;
    final ManorOffice manors;
    final MillOffice mills;
    final FirstHolding firstHolding;
    final StewardDesk steward;
    final FoundingVillages villages;
    final RefugeOffice refuge;
    final ManorRooms rooms;
    final FamilyOffice families;
    final GeologicalWorldGen geology;
    final MineralRegister minerals;
    final MineOffice mines;
    final WorkAllocation labor;
    final ReliefOffice relief;
    final SmithyOffice smiths;
    final RoadWorks works;
    final CrossingOffice crossings;
    public final social.feudal.transport.HaulNetwork roads;

    // 0.19.0 Flagship HRE × CK3/EU5 × Mount & Blade subsystems
    final ManorialTerritorialization territorial;
    final ImperialBureaucracy bureaucracy;
    final ImperialEcologies ecologies;
    final RegionalResourceOverhaul resources;
    final FlexibleStructures workshops;
    final EconomicInfrastructure economy;
    final DomainChancellery chancellery;
    final CampaignWarfare campaigns;
    final ProximityControl proximity;
    final FeudalContracts contracts;
    final EstatesLedger estates;
    final AgrarianClimate climate;
    final FiniteEcology ecology;
    final ManorialBanalite banalite;
    final BulkLogistics logistics;
    final MedievalArmory armory;
    final RetinueWarfare retinues;
    final SiegeFortifications siege;
    final DiegeticRituals rituals;
    final BlueAtlas blueAtlas;
    final WebMapAdapters webMaps;
    final PlaytestDirector playtest;
    final ImperialMinting minting;
    final SiegeExploitGuard exploitGuard;
    final NobleCaptivityAndMorale captivity;
    final GoldenBullElectors electors;
    final DiegeticSignageAndCrises signage;

    private BiConsumer<CommandSender, String[]> surveyHandler;
    private FreightService freightService;

    public void attachSubsystems(BiConsumer<CommandSender, String[]> surveyHandler, FreightService freightService) {
        this.surveyHandler = surveyHandler;
        this.freightService = freightService;
    }

    public void clearance(social.feudal.transport.HaulNetwork.Point point, String bill,
                          social.feudal.transport.TransportCrew.Team team) throws SQLException {
        crossings.clearance(point, bill, team);
    }

    public void checkRoadSecurity(String routeName, social.feudal.transport.HaulNetwork.Point point,
                                  String tripId, String sender,
                                  social.feudal.transport.TransportCrew.Team team) throws SQLException {
        if (logistics != null) logistics.checkRoadSecurity(routeName, point, tripId, sender, team);
    }

    public int routeDanger(List<social.feudal.transport.HaulNetwork.Point> path, boolean sea) {
        if (logistics == null) return 0;
        try { return logistics.routeDanger(path, sea); }
        catch (SQLException e) { return 0; }
    }

    public boolean canCharterRoute(String actor, social.feudal.transport.HaulNetwork.Point start,
                                   social.feudal.transport.HaulNetwork.Point end) {
        try {
            String startTitle = store.owner(start.x() >> 4, start.z() >> 4);
            String endTitle = store.owner(end.x() >> 4, end.z() >> 4);
            return startTitle != null && endTitle != null
                    && actor.equals(store.title(startTitle).seal())
                    && actor.equals(store.title(endTitle).seal());
        } catch (SQLException e) {
            return false;
        }
    }

    public void openFreightRouteForm(Player p) {
        var l = p.getLocation();
        String here = l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
        DiplomacyDesk.form(p, "勘立公共货线",
                "两站须放置登记木桶并由连续铺装道路或通航河道相连。陆运填 route，水运填 sail。",
                "realm freight", List.of(
                        new DiplomacyDesk.Field("mode", "方式（route 或 sail）", "route", 6),
                        new DiplomacyDesk.Field("name", "货线代号（英文/数字）", "", 24),
                        new DiplomacyDesk.Field("coords", "起X 起Y 起Z 终X 终Y 终Z", here + " " + here, 80)));
    }

    final social.feudal.transport.PlayerTravel travel;
    final MarketOffice markets;
    final Council council;
    final FealtyCourt fealty;
    final SwordCourt rites;
    final CharterOffice charters;
    final DepotMarkers markers;
    final WarehouseFixtures fixtures;
    final TaxOffice taxes;
    final social.feudal.transport.TransportCrew crews;
    private MapView view;
    private PoliticalMap renderer;
    record PublicRoute(boolean sea, List<social.feudal.transport.HaulNetwork.Point> path) {}
    final Map<String, PublicRoute> publicRoutes = new LinkedHashMap<>();

    public void recordRoute(String id, boolean sea, List<social.feudal.transport.HaulNetwork.Point> path) {
        publicRoutes.put(id, new PublicRoute(sea, path));
        if (proximity != null) {
            try { proximity.recordRoutePath(sea, path); } catch (SQLException ignored) { }
        }
        changed();
    }

    int mapRevision;

    public RealmService(JavaPlugin plugin, World world, Path path, social.feudal.transport.TransportCrew crews) throws SQLException {
        roads = new social.feudal.transport.HaulNetwork(world);
        this.crews = crews;
        this.plugin = plugin;
        this.world = world;
        store = new RealmStore(path);
        store.checkWorld(world.getUID().toString());
        contributions = new Contributions(store, path.resolveSibling("freight.sqlite"));
        dialogs = new RealmDialogs(this);
        diplomacy = new DiplomacyDesk(this);
        charters = new CharterOffice(this);
        fixtures = new WarehouseFixtures(this);
        taxes = new TaxOffice(this);
        council = new Council(this);
        manors = new ManorOffice(this);
        mills = new MillOffice(this);
        crossings = new CrossingOffice(this);
        markets = new MarketOffice(this);
        labor = new WorkAllocation(store, manors.register);
        rooms = new ManorRooms(this);
        // GeologicalWorldGen MUST register before MineralRegister (+ EventPriority.LOWEST) to rewrite vanilla ores before mineral_map snapshots!
        geology = new GeologicalWorldGen(store, this);
        minerals = new MineralRegister(this);
        mines = new MineOffice(this);
        relief = new ReliefOffice(this);
        smiths = new SmithyOffice(this);
        works = new RoadWorks(this);
        Bukkit.getPluginManager().registerEvents(new ProductionTools(), plugin);
        firstHolding = new FirstHolding(this);
        steward = new StewardDesk(this);
        villages = new FoundingVillages(this);
        refuge = new RefugeOffice(this);
        travel = new social.feudal.transport.PlayerTravel(plugin, world, roads);
        families = new FamilyOffice(this);
        council.succession.families = families.book;
        fealty = new FealtyCourt(this);
        rites = new SwordCourt(this);

        // Initialize and cross-link 0.19.0 Flagship Simulation Engines
        territorial = new ManorialTerritorialization(store, this);
        bureaucracy = new ImperialBureaucracy(store, this);
        ecologies = new ImperialEcologies(store, this);
        resources = new RegionalResourceOverhaul(store, this);
        workshops = new FlexibleStructures(store, this);
        economy = new EconomicInfrastructure(store, this);
        chancellery = new DomainChancellery(store, this);
        campaigns = new CampaignWarfare(store, this);
        proximity = new ProximityControl(store, this);
        contracts = new FeudalContracts(store, this);
        estates = new EstatesLedger(store, this);
        climate = new AgrarianClimate(store, this);
        ecology = new FiniteEcology(store, this);
        banalite = new ManorialBanalite(store, this, plugin.getConfig().getInt("realm.max-banalite-percent", 25));
        logistics = new BulkLogistics(store, this);
        armory = new MedievalArmory(this);
        retinues = new RetinueWarfare(store, this);
        siege = new SiegeFortifications(store, this);
        rituals = new DiegeticRituals(this);

        proximity.bureaucracy = bureaucracy;
        proximity.territorial = territorial;
        proximity.ecologies = ecologies;
        proximity.resources = resources;
        proximity.campaigns = campaigns;
        proximity.economy = economy;
        taxes.ledger.proximity = proximity;
        taxes.ledger.contracts = contracts;
        taxes.ledger.estates = estates;
        taxes.ledger.territorial = territorial;
        taxes.ledger.bureaucracy = bureaucracy;
        taxes.ledger.ecologies = ecologies;
        taxes.ledger.economy = economy;
        labor.estates = estates;
        crossings.court.contracts = contracts;

        if (store.ready()) restoreMap();
        blueAtlas = new BlueAtlas(this);
        webMaps = new WebMapAdapters(this);
        playtest = new PlaytestDirector(this);
        minting = new ImperialMinting(store, this);
        exploitGuard = new SiegeExploitGuard(store, this);
        captivity = new NobleCaptivityAndMorale(store, this);
        electors = new GoldenBullElectors(store, this);
        signage = new DiegeticSignageAndCrises(store, this);
        if (Bukkit.getPluginManager().getPlugin("BlueMap") != null)
            Bukkit.getScheduler().runTaskTimer(plugin, blueAtlas, 40, 100);
        if (Bukkit.getPluginManager().getPlugin("dynmap") != null
                || Bukkit.getPluginManager().getPlugin("squaremap") != null)
            Bukkit.getScheduler().runTaskTimer(plugin, webMaps, 60, 120);
        markers = new DepotMarkers(this);
        new SeatEnvoys(this);
        Objects.requireNonNull(plugin.getCommand("realm")).setExecutor(this);
    }

    public void checkReliefRoute(int id, Player player, int amount, social.feudal.transport.HaulNetwork.Point start,
                                 social.feudal.transport.HaulNetwork.Point end) throws SQLException {
        relief.checkRoute(id, player, amount, start, end);
    }

    public String reliefStatus(int id) throws SQLException {
        return relief.status(id);
    }

    String solePersonalManor(Player p) throws SQLException {
        return store.value("SELECT min(id) FROM manor WHERE owner=? HAVING count(*)=1", p.getUniqueId().toString());
    }

    private void restoreMap() throws SQLException {
        String saved = store.value("SELECT v FROM setting WHERE k='map'");
        if (saved != null) view = Bukkit.getMap(Integer.parseInt(saved));
        if (view == null) {
            view = Bukkit.createMap(world);
            store.update("INSERT OR REPLACE INTO setting VALUES('map',?)", view.getId());
        }
        view.getRenderers().forEach(view::removeRenderer);
        if (renderer == null) {
            renderer = new PoliticalMap(store, this);
            Bukkit.getPluginManager().registerEvents(renderer, plugin);
        }
        view.addRenderer(renderer);
    }

    static void usage(boolean condition, String syntax) { RealmStore.require(condition, "用法 /realm " + syntax); }

    static Player player(CommandSender s) {
        RealmStore.require(s instanceof Player, "请在游戏中操作");
        return (Player) s;
    }

    String actor(String name) {
        Player p = Bukkit.getPlayerExact(name);
        RealmStore.require(p != null, "指定玩家须在线");
        return p.getUniqueId().toString();
    }

    String display(String actor) {
        if (actor == null) return "待任";
        if (families != null) try {
            String name = store.value("""
                SELECT f.name||'·'||k.name FROM family f JOIN clan_name c ON c.family=f.id
                JOIN kin k ON ((f.account=? AND f.ended IS NULL AND k.id=f.rep) OR (k.family=f.id AND '族人·'||k.id=?))
                LIMIT 1""", actor, actor);
            if (name != null) return name;
        } catch (SQLException e) { plugin.getLogger().warning(e.toString()); }
        if (actor.startsWith("族人·") && families != null) try { return families.book.nameOf(actor); } catch (SQLException | IllegalArgumentException ignored) { return actor; }
        try {
            var p = Bukkit.getOfflinePlayer(UUID.fromString(actor));
            return p.getName() == null ? actor : p.getName();
        } catch (IllegalArgumentException ex) { return actor; }
    }

    void inWorld(Player p) { RealmStore.require(p.getWorld().equals(world), "请前往登记的主世界"); }

    @Override
    public boolean onCommand(CommandSender s, Command command, String label, String[] a) {
        try {
            String rawAction = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
            if (rawAction.equals("survey")) {
                if (surveyHandler != null) surveyHandler.accept(s, a);
                else s.sendMessage("勘测子系统未挂载");
                return true;
            }
            if (rawAction.equals("freight")) {
                if (freightService != null) freightService.handleCommand(s, a);
                else s.sendMessage("货运子系统未挂载");
                return true;
            }
            if (s instanceof Player entrant && families.entry.waiting(entrant)) {
                families.entry.form(entrant, "", "", "");
                return true;
            }
            String action = a.length == 0 ? "help" : rawAction;
            if (a.length == 0 && s instanceof Player) action = store.ready() ? "journal" : "start";
            if (a.length > 0) a[0] = action;
            if (s instanceof Player person && !action.equals("family") && store.ready())
                families.checkPublicAct(person, action, a);
            if (Set.of("start", "seekland", "clearhome", "stakehome", "stakebench", "firstname", "firstdeed", "firstmill").contains(action)) {
                firstHolding.run(player(s), a);
                return true;
            }
            if (action.equals("buildings")) { BuildingAtlas.open(this, player(s), a); return true; }
            if (action.equals("travel")) { var p = player(s); inWorld(p); travel.report(p); return true; }
            if (action.equals("help")) {
                s.sendMessage("/realm（或空手潜行按 F）打开经营簿 · /realm prospect 地质贫富五级探矿（贫瘠→王脉）");
                s.sendMessage("/realm economy 深度经济建设（1-30级开发度、石砌引水渠渡槽、驿站/商港/行会公所、商会承兑汇票）");
                s.sendMessage("/realm workshop 6大柔性三级多方块工坊 · /realm trade 12类双用途二级制成品与纯玩家浮动市场");
                s.sendMessage("/realm war 领土战役、3×3要塞ZOC、战地车营粮道与议和 · /realm retinue 九大兵种百人会战与战时民兵");
                s.sendMessage("/realm siege 七大立体攻城与反骑器械（轰城臼炮、扭力床弩、攻城塔楼、爆破雷、铁蒺藜拒马）");
                s.sendMessage("/realm govern 领政枢密院国策 · /realm territorialize 友好立庄与渐进领地化 · /realm map 四层嵌套疆域与地质图");
                s.sendMessage("/realm office 宫廷五官与地方代诉官署 · /realm ecology 五大宪制生态 · /realm contract 七级军盾封契与撤誓");
                s.sendMessage("管理员：/realm init [在线皇帝名] 初始化帝国 · /realm survey [start|status|pause|resume] 开服地质勘测");
                return true;
            }
            if (action.equals("init")) {
                RealmStore.require(s.hasPermission("feudal.realm.admin"), "需要初始化世界的权限");
                usage(a.length <= 2, "init [在线皇帝名]");
                var l = world.getSpawnLocation();
                store.initialize(world.getUID().toString(), l.getBlockX() >> 4, l.getBlockZ() >> 4, a.length == 2 ? actor(a[1]) : "npc-皇廷署理");
                villages.enroll();
                council.succession.sync();
                taxes.openPeriod(1);
                restoreMap();
                changed();
                markers.refresh();
                s.sendMessage("河湾神圣帝国及初始选侯诸邦已登记。空手潜行按 F 或输入 /realm 打开经营簿。");
                return true;
            }
            RealmStore.require(store.ready(), "帝国尚未建立，管理员使用 /realm init [在线君主名]");
            switch (action) {
                case "prospect" -> { var p = player(s); inWorld(p); geology.handleCommand(p, a); }
                case "webmap" -> { var p = player(s); inWorld(p); webMaps.handleCommand(p, a); }
                case "playtest" -> { var p = player(s); inWorld(p); playtest.handleCommand(p, a); }
                case "mint" -> { var p = player(s); inWorld(p); minting.handleCommand(p, a); }
                case "ransom" -> { var p = player(s); inWorld(p); captivity.handleCommand(p, a); }
                case "electors" -> { var p = player(s); inWorld(p); electors.handleCommand(p, a); }
                case "signage", "crisis" -> { var p = player(s); inWorld(p); signage.handleCommand(p, a); }
                case "economy" -> { var p = player(s); inWorld(p); economy.handleCommand(p, a); }
                case "territorialize" -> { var p = player(s); inWorld(p); territorial.handleCommand(p, a); }
                case "office" -> { var p = player(s); inWorld(p); bureaucracy.handleCommand(p, a); }
                case "ecology" -> { var p = player(s); inWorld(p); ecologies.handleCommand(p, a); }
                case "trade" -> { var p = player(s); inWorld(p); resources.handleCommand(p, a); }
                case "workshop" -> { var p = player(s); inWorld(p); workshops.handleCommand(p, a); }
                case "govern" -> { var p = player(s); inWorld(p); chancellery.handleCommand(p, a); }
                case "war" -> { var p = player(s); inWorld(p); campaigns.handleCommand(p, a); }
                case "control" -> { var p = player(s); inWorld(p); proximity.openControlDialog(p, a); }
                case "contract", "diffidatio", "crownlaw", "hooks", "beacon" -> { var p = player(s); inWorld(p); contracts.handleCommand(p, a); }
                case "diet", "regency" -> { var p = player(s); inWorld(p); estates.handleCommand(p, a); }
                case "climate", "granary" -> { var p = player(s); inWorld(p); climate.openClimateDialog(p, a); }
                case "banalite" -> { var p = player(s); inWorld(p); banalite.handleCommand(p, a); }
                case "patrol" -> { var p = player(s); inWorld(p); logistics.openPatrolDialog(p, a); }
                case "retinue" -> { var p = player(s); inWorld(p); retinues.handleCommand(p, a); }
                case "siege" -> { var p = player(s); inWorld(p); siege.handleCommand(p, a); }
                case "fief", "fiefreturn", "fiefrefuse" -> {
                    usage(a.length == 2, "fief 头衔");
                    var p = player(s);
                    inWorld(p);
                    if (action.equals("fief")) rites.details(p, a[1]);
                    else rites.answer(p, a[1], action.equals("fiefreturn"));
                }
                case "fealty", "swear" -> fealty.open(player(s), a);
                case "serviceaudit" -> { usage(a.length == 2 || a.length == 3, "serviceaudit 庄园 [页]"); manors.serviceAudit(player(s), a[1], a.length == 3 ? Integer.parseInt(a[2]) : 1); }
                case "family" -> families.run(player(s), a);
                case "journal" -> steward.open(player(s), a);
                case "commerce" -> steward.commerce(player(s));
                case "localmatch", "millform", "stallform", "depotform" -> steward.forms(player(s), a);
                case "stewardship" -> steward.territory(player(s), a);
                case "grantform", "incomeform" -> steward.charterForm(player(s), a);
                case "foundingvillages" -> {
                    RealmStore.require(s.hasPermission("feudal.realm.admin"), "需要开服管理权限");
                    usage(a.length == 1 || a.length == 4, "foundingvillages [辖区代号 中心X 中心Z]");
                    if (a.length == 4) {
                        villages.selectSite(a[1], Integer.parseInt(a[2]), Integer.parseInt(a[3]));
                        s.sendMessage("选址已验收，聚落将按登记位置开建。");
                    } else {
                        villages.enroll();
                        s.sendMessage("已登记三处初始聚落。需要指定干地时使用 /realm foundingvillages 辖区代号 中心X 中心Z");
                    }
                }
                case "works", "worksurvey", "workdetail", "workform", "workfund", "workaccept", "workendform", "workend" -> works.run(player(s), a);
                case "smith", "mend" -> smiths.run(player(s), a);
                case "relief" -> relief.run(player(s), a);
                case "relayform" -> {
                    usage(a.length == 2, "relayform 赈单号");
                    int id = Integer.parseInt(a[1]);
                    DiplomacyDesk.form(player(s), "赈粮水陆联运 #" + id, "在供粮庄厅仓旁办理。按行程填写公共货线名，用空格分隔。已登记：" + String.join("、", publicRoutes.keySet()),
                            "realm freight relay " + id, List.of(new DiplomacyDesk.Field("routes", "货线顺序", "", 327)));
                }
                case "reliefdepots" -> { usage(a.length == 2, "reliefdepots 赈单号"); dialogs.reliefDepots(player(s), Integer.parseInt(a[1])); }
                case "remitform" -> {
                    usage(a.length == 4, "remitform 赈单号 税仓 税期");
                    var depot = taxes.ledger.depot(a[2]);
                    DiplomacyDesk.form(player(s), "拟定减征 · " + depot.name(), "请输入减征比例（1–100）。按实缴小麦向下取整，余下应税份额仍按税距分配。",
                            "realm remit " + Integer.parseInt(a[1]) + " " + depot.id() + " " + Integer.parseInt(a[3]),
                            List.of(new DiplomacyDesk.Field("percent", "减征百分比", "50", 3)));
                }
                case "remit" -> {
                    usage(a.length == 5, "remit 赈单号 税仓 税期 减征百分比");
                    var p = player(s);
                    inWorld(p);
                    var office = taxes.ledger.remissions;
                    int id = office.propose(Integer.parseInt(a[1]), a[2], Integer.parseInt(a[3]), Integer.parseInt(a[4]), p.getUniqueId().toString());
                    dialogs.remission(p, office.get(id));
                }
                case "writ", "cosign", "revokewrit" -> {
                    usage(a.length == 2, a[0] + " 减征令号");
                    var p = player(s);
                    inWorld(p);
                    int id = Integer.parseInt(a[1]);
                    var office = taxes.ledger.remissions;
                    if (a[0].equals("cosign")) office.sign(id, p.getUniqueId().toString());
                    if (a[0].equals("revokewrit")) office.revoke(id, p.getUniqueId().toString());
                    dialogs.remission(p, office.get(id));
                }
                case "reliefform" -> {
                    usage(a.length == 2, "reliefform 庄园");
                    DiplomacyDesk.form(player(s), "申请跨庄赈粮", "按下季实缺填写面包量。", "realm relief " + a[1] + " 申请", List.of(new DiplomacyDesk.Field("quantity", "面包数量", "1", 2)));
                }
                case "territory" -> new TerritorialControl(this).run(player(s), a);
                case "surrenderform" -> {
                    usage(a.length == 2, "surrenderform 领地");
                    DiplomacyDesk.form(player(s), "整领交接", "对方在治所接印后，人口随整领转入实际占领国。私产仍归原主。", "realm territory " + a[1] + " 交印", List.of(new DiplomacyDesk.Field("nation", "接管国代号", "", 24)));
                }
                case "minegrantform" -> {
                    usage(a.length == 2, "minegrantform 矿场");
                    DiplomacyDesk.form(player(s), "矿场经营特许", "承包人可派班，领印和矿界仍归本领。", "realm minegrant " + a[1], List.of(new DiplomacyDesk.Field("operator", "在线承包人", "", 32)));
                }
                case "pitform" -> DiplomacyDesk.form(player(s), "设立领地矿场", "在已核矿区瞄准配有支柱和工作台的坑口木桶。", "realm mineopen", List.of(new DiplomacyDesk.Field("id", "矿场代号", "", 24)));
                case "sample", "mineopen", "minework", "minegrant", "mine" -> mines.run(player(s), a);
                case "prices", "quote", "pricefilter", "stall", "market", "bidform", "askform", "bid", "ask", "sell", "buy", "unlist" -> markets.run(player(s), a);
                case "bridgeform", "bridgesite", "bridge", "crossing", "toll", "rate", "rateform", "purse", "exchange", "paybill", "tollgrant", "tollform", "passage", "notice", "conflict", "muster", "peace" -> crossings.run(player(s), a);
                case "millpermit", "kitchen", "mill", "watermill", "fieldform", "field", "farmjob", "millup" -> mills.run(player(s), a);
                case "room", "expand", "expandform", "cornerfirst", "cornerlast", "cornerclear", "asylum", "people", "census", "housing", "estates", "estateform", "settle", "manor", "surveyclaim", "found", "frontier", "hearing", "object", "retract", "cancelclaim", "enact", "permit", "peer", "seatvault", "capital" -> manors.run(player(s), a);
                case "diplomacy", "org", "document", "debate", "compose", "cedeform", "cede", "cancelcede", "agenda", "treaty", "sign", "orgsign", "propose", "vote", "withdraw", "stand", "pledge", "accountfor", "pledgeform" -> diplomacy.run(player(s), a);
                case "acts", "relinquish", "heir", "appoint", "support", "petition", "confirm", "vacate", "yield", "resist", "offer", "ratify" -> council.execute(s, a);
                case "patent", "register", "preview", "grant", "extend", "estimate", "estate", "incomepreview" -> charters.execute(s, a);
                case "equip" -> { usage(a.length == 3, "equip 税仓ID speed|pack|mule"); taxes.couriers.equip(player(s), taxes.ledger.depot(a[1]), a[2]); }
                case "crew" -> { usage(a.length == 2, "crew 税仓ID"); dialogs.crew(player(s), taxes.ledger.depot(a[1])); }
                case "desk", "stock", "vault" -> { usage(a.length == 2, action + " 登记代号"); fixtures.register(player(s), action, a[1]); }
                case "visit", "ledger", "collect", "reissue", "deposit", "treasury", "gift" -> taxes.execute(s, a);
                case "atlas" -> {
                    if (s instanceof Player p) dialogs.directory(p, a.length == 2 ? Integer.parseInt(a[1]) : 1);
                    else for (var t : store.titles()) detail(s, t, t.x(), t.z());
                }
                case "brief" -> { usage(a.length == 2, "brief 头衔ID"); dialogs.brief(player(s), store.title(a[1])); }
                case "accounts" -> {
                    usage(a.length <= 3, "accounts [税仓ID] [税期]");
                    if (a.length >= 2) taxes.ledger.depot(a[1]);
                    if (a.length == 1) dialogs.warehouses(player(s), taxes.ledger.period(), 1);
                    else dialogs.accounts(player(s), a.length == 3 ? Integer.parseInt(a[2]) : taxes.ledger.period(), a[1]);
                }
                case "warehouses" -> {
                    usage(a.length == 3, "warehouses 税期 页码");
                    dialogs.warehouses(player(s), Integer.parseInt(a[1]), Integer.parseInt(a[2]));
                }
                case "map", "local" -> {
                    Player p = player(s);
                    inWorld(p);
                    if (action.equals("local")) renderer.local(p.getUniqueId(), p.getLocation().getBlockX() >> 4, p.getLocation().getBlockZ() >> 4);
                    else {
                        usage(a.length == 1 || a.length == 2 && Set.of("empire", "country").contains(a[1]), "map [country|empire]");
                        clearPreview(p);
                        renderer.empire(p.getUniqueId(), a.length == 2 && a[1].equals("empire"));
                    }
                    equipMap(p);
                    String chain = renderer.describeNestedChainAt(p.getLocation().getBlockX() >> 4, p.getLocation().getBlockZ() >> 4);
                    s.sendMessage("已展开四层嵌套疆域与地质图（手持左键空气切换【封建嵌套/要塞ZOC/帝国商路/地质贫富与渡槽】四图层，潜行右键空气四级缩放）｜当前：" + chain);
                }
                case "here" -> {
                    var p = player(s);
                    inWorld(p);
                    var l = p.getLocation();
                    int x = l.getBlockX() >> 4, z = l.getBlockZ() >> 4;
                    String owner = store.owner(x, z);
                    if (owner == null) s.sendMessage("区块 " + x + ", " + z + " · 未登记土地（输入 /realm prospect 锤击探脉，/realm territorialize 草创领地）");
                    else detail(s, store.title(owner), x, z);
                }
                case "title" -> { usage(a.length == 2, "title 头衔ID"); var t = store.title(a[1]); detail(s, t, t.x(), t.z()); }
                case "depot" -> {
                    usage(a.length == 3, "depot 税仓ID 仓名");
                    var p = player(s);
                    inWorld(p);
                    var l = p.getLocation();
                    store.foundDepot(p.getUniqueId().toString(), a[1], a[2], l.getBlockX() >> 4, l.getBlockZ() >> 4);
                    markers.refresh();
                    s.sendMessage("税仓已登记，下个税期开始入账");
                    markers.complete(taxes.ledger.depot(a[1]));
                }
                case "fixtures" -> { usage(a.length == 2, "fixtures 税仓ID"); dialogs.fixtures(player(s), taxes.ledger.depot(a[1])); }
                case "build" -> {
                    var p = player(s);
                    inWorld(p);
                    var chunk = p.getLocation().getChunk();
                    var d = store.depots().stream().filter(row -> row.x() == chunk.getX() && row.z() == chunk.getZ()).findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("此区块没有登记税仓"));
                    String holder = store.title(store.owner(chunk.getX(), chunk.getZ())).seal();
                    RealmStore.require(p.hasPermission("feudal.realm.admin") || p.getUniqueId().toString().equals(holder), "请由该领持印人补建");
                    markers.complete(d);
                    s.sendMessage("税仓已建成");
                }
                case "depots" -> {
                    for (var d : store.depots()) {
                        if (world.isChunkLoaded(d.x(), d.z()) && markers.counter(d.x(), d.z()) != null) {
                            var desk = markers.counter(d.x(), d.z());
                            s.sendMessage(d.name() + " · 账台 " + desk.getBlockX() + "，" + desk.getBlockY() + "，" + desk.getBlockZ() + " · " + d.id());
                        } else s.sendMessage(d.name() + " · 所在区块 " + d.x() + "，" + d.z() + " · " + d.id());
                    }
                }
                default -> throw new IllegalArgumentException("未知操作，使用 /realm help");
            }
        } catch (NumberFormatException ex) {
            s.sendMessage("区块坐标、税期与数量须为有效整数");
        } catch (IllegalArgumentException ex) {
            s.sendMessage(Component.text(ex.getMessage(), NamedTextColor.RED));
        } catch (SQLException ex) {
            plugin.getLogger().log(Level.SEVERE, "政治账本操作失败", ex);
            s.sendMessage("账本读取或写入失败，请查看服务器日志");
        }
        return true;
    }

    void equipMap(Player p) {
        var inv = p.getInventory();
        for (int slot = 0; slot < 36; slot++) if (isAtlas(inv.getItem(slot))) {
            if (slot < 9) inv.setHeldItemSlot(slot);
            else {
                ItemStack old = inv.getItemInMainHand();
                inv.setItemInMainHand(inv.getItem(slot));
                inv.setItem(slot, old);
            }
            return;
        }
        int free = inv.firstEmpty();
        RealmStore.require(free >= 0, "请腾出一个物品栏槽位");
        var item = new ItemStack(Material.FILLED_MAP);
        var meta = (MapMeta) item.getItemMeta();
        meta.setMapView(view);
        meta.displayName(Component.text("帝国疆域图"));
        item.setItemMeta(meta);
        inv.setItem(free, inv.getItemInMainHand());
        inv.setItemInMainHand(item);
    }

    void preview(Player p, Charters.Bounds b, String caption) {
        renderer.select(p.getUniqueId(), b, caption);
        equipMap(p);
        p.sendMessage("疆域图已标出拟授选区与面积");
    }

    void clearPreview(Player p) { if (renderer != null) renderer.forget(p.getUniqueId()); }

    boolean isAtlas(ItemStack item) {
        return view != null && item != null && item.getItemMeta() instanceof MapMeta m
                && m.hasMapView() && m.getMapView() != null && m.getMapView().getId() == view.getId();
    }

    void changed() { mapRevision++; if (renderer != null) renderer.invalidate(); }

    private void detail(CommandSender s, RealmStore.Title t, int x, int z) throws SQLException {
        int ctrl = proximity != null ? proximity.chunkControl(t.id(), x, z) : 100;
        int fort = campaigns != null ? campaigns.evaluateSectorDefense(x, z).totalScore() : 0;
        int dev = economy != null ? economy.effectiveDevelopmentAt(x, z) : 1;
        String polity = t.parent() == null ? t.id() : (store.politics.nation(t.id()) == null ? "crown" : store.politics.nation(t.id()));
        String eco = ecologies != null ? " · " + ecologies.ecologyOf(polity).label : "";
        s.sendMessage(Component.text("◆ " + t.name() + "  ·  区块 " + x + ", " + z + "  ·  控制度 " + ctrl + "%  ·  开发度 "
                + dev + "/30  ·  城防分 " + fort + (fort >= CampaignWarfare.ZOC_FORT_THRESHOLD ? " (ZOC要塞)" : ""), NamedTextColor.GOLD));
        s.sendMessage("领邦 " + store.polity(t.id()) + "  |  " + t.rank() + "（" + Charters.heerschildLabel(t.rank()) + "） · " + t.charter() + eco);
        s.sendMessage("直属封君 " + (t.parent() == null ? "最高主权" : store.title(t.parent()).name()) + "  |  代号 " + t.id());
        s.sendMessage("法定任命 " + display(t.lawful()) + "  |  实际持印 " + display(t.seal()));
        String beneficiary = store.value("SELECT tax_right.title FROM tax_right JOIN depot ON depot.id=tax_right.depot WHERE depot.x=? AND depot.z=?", x, z);
        s.sendMessage("税权 " + (beneficiary == null ? t.name() : store.title(beneficiary).name()) + "公库");
    }

    @Override
    public void close() throws SQLException {
        if (view != null && renderer != null) view.removeRenderer(renderer);
        mills.baking.close();
        travel.close();
        taxes.saveTime();
        store.close();
    }
}
