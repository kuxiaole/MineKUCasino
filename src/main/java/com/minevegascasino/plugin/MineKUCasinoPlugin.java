package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * MineKU Casino。
 *
 * <p>三轴老虎机：机身与转轴都是展示实体（不改世界方块），下注/赔付走 Vault KU币，
 * 概率表在 config.yml 里，启动时会把理论回收率算出来写日志。</p>
 */
public final class MineKUCasinoPlugin extends JavaPlugin {

    private static MineKUCasinoPlugin instance;

    private volatile SlotConfig config = new SlotConfig();
    private MachineManager machines;
    private Eco eco;
    private Msg msg;
    private Ranking rank;
    private Ledger ledger;
    private DailyLimit dailyLimit;
    private AccountLevelGate accountLevels;
    private Points points;
    private Shop shop;
    private ChatInput chat;
    private PlayerTitleBridge titles;
    /** 管理员调试：谁下一把在哪台机器上必中（只存内存，重载即清）。 */
    private final Debug debug = new Debug();

    private final Random random = new Random();
    private final Map<UUID, Integer> bets = new java.util.concurrent.ConcurrentHashMap<>();
    /** 玩家押的鸭子跑道（0..3）。 */
    private final Map<UUID, Integer> lanes = new java.util.concurrent.ConcurrentHashMap<>();
    /** 轮盘上押的颜色（0 红 / 1 黑 / 2 绿）。 */
    private final Map<UUID, Integer> colors = new java.util.concurrent.ConcurrentHashMap<>();
    /** 扑克桌的等桌大厅，按机器存。只存内存：入座不扣钱，重启散桌不涉及退款。 */
    private final Map<Machine, PokerLobby> lobbies = new java.util.concurrent.ConcurrentHashMap<>();
    /** 正在进行的对局。各区域线程都会 track/untrack，用并发 Set（按对象身份比较）。 */
    private final Set<GameTask> running = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<UUID, String> onlineNames = new java.util.concurrent.ConcurrentHashMap<>();
    private File betsFile;
    private Sched.Handle saveTask;
    /** 注额/跑道/颜色这类玩家偏好，2 秒合并写一次盘。 */
    private Sched.Handle betsSaveTask;
    /** 排行榜刷新 + 落盘的定时任务。 */
    private Sched.Handle rankTicker;

    public static MineKUCasinoPlugin inst() {
        return instance;
    }

    public SlotConfig cfg() {
        return config;
    }

    public MachineManager machines() {
        return machines;
    }

    public Eco eco() {
        return eco;
    }

    public Msg msg() {
        return msg;
    }

    /** 每台机器的累计投入榜（机器面板里的豪客榜都走这里）。 */
    public Ranking rank() {
        return rank;
    }

    /** 消费流水文件（一局一行，按天分文件）。 */
    public Ledger ledger() {
        return ledger;
    }

    DailyLimit dailyLimit() {
        return dailyLimit;
    }

    /** 消费积分。 */
    public Points points() {
        return points;
    }

    /** 积分商店的商品配置（shop.yml）。 */
    public Shop shop() {
        return shop;
    }

    /** 聊天框输入（编辑器里改价格、改名字用）。 */
    public ChatInput chat() {
        return chat;
    }

    /** PlayerTitle 自动称号联动；PlayerTitle 未安装时不会启用。 */
    public PlayerTitleBridge titles() {
        return titles;
    }

    /** 管理员调试（下一把必中）。 */
    public Debug debug() {
        return debug;
    }

    // ------------------------------------------------------------------ 生命周期

    @Override
    public void onEnable() {
        Sched.initialize();
        instance = this;
        for (Player player : Bukkit.getOnlinePlayers()) {
            onlineNames.put(player.getUniqueId(), player.getName());
        }
        saveDefaultConfig();
        migrateBetTiers();

        config = new SlotConfig();
        config.load(getConfig(), getLogger());
        reportWarnings();

        if (!config.ready()) {
            getLogger().severe("符号表不可用（有效图案不足 2 个），插件停用。检查 config.yml 的 symbols 段。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        eco = Eco.hook();
        if (eco == null) {
            getLogger().severe("没有找到 Vault Economy 服务；请确认 Vault 与 XConomy 已启动并注册经济服务。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().info("经济接入：" + eco.providerName());

        msg = new Msg(config.prefix);
        accountLevels = new AccountLevelGate(getLogger());
        getLogger().info("参与条件：KUAccount 账号等级达到 " + AccountLevelGate.REQUIRED_LEVEL + " 级");
        if (!getServer().getPluginManager().isPluginEnabled("KUAccount")) {
            getLogger().warning("未启用 KUAccount，暂不受理游戏投入；账号服务恢复后自动重新校验");
        }
        chat = new ChatInput(this);
        // 手工改过的数据文件优先，必须在任何 load 之前替换：
        // 以前这行排得很靠后，points.load() 比它早 17 行，等于积分那份 pending
        // 文件永远不会生效 —— 文件是换了，内存里还是旧数据。
        applyPending("ranking.yml", "machines.yml", "players.yml", "points.yml");
        // 流水与积分要先于游戏任务就位：玩家第一局结算就会用到
        ledger = new Ledger(this);
        ledger.start();
        dailyLimit = new DailyLimit(new File(getDataFolder(), "daily-spend.yml"), this, getLogger());
        dailyLimit.load(LocalDate.now());
        titles = new PlayerTitleBridge(this);
        titles.start();
        points = new Points(this);
        points.load();
        shop = new Shop();
        shop.load(this, getLogger());
        if (!shop.empty()) {
            for (String w : shop.warnings()) {
                getLogger().warning("[商店] " + w);
            }
        }
        // 自定义物品全靠物品序列化，启动时先自检一次（结果写日志，出问题不用等玩家兑换）
        if (Shop.selfTest()) {
            getLogger().info("[商店] 物品序列化自检通过，自定义物品可以正常存取");
        } else {
            getLogger().severe("[商店] 物品序列化自检失败：上架的自定义物品可能存不住，先别上架");
        }
        // 榜要先于机器载入：spawnAll 时面板就要能取到名次
        rank = new Ranking(this);
        rank.load();
        machines = new MachineManager(this);
        betsFile = new File(getDataFolder(), "players.yml");
        loadBets();
        machines.load();

        int stale = machines.cleanStale();
        if (stale > 0) {
            getLogger().info("清掉 " + stale + " 个上次遗留的展示实体");
        }
        machines.spawnAll();

        CmdSlot cmd = new CmdSlot(this);
        if (getCommand("slot") != null) {
            getCommand("slot").setExecutor(cmd);
            getCommand("slot").setTabCompleter(cmd);
        }
        getServer().getPluginManager().registerEvents(new Listeners(this), this);
        getServer().getPluginManager().registerEvents(chat, this);

        // 2 秒看一次：榜与积分攒够间隔就落盘（都是异步写，不占 tick）
        rankTicker = Sched.timerGlobal(this, () -> {
            if (rank != null) {
                rank.tick();
            }
            if (points != null) {
                points.tick();
            }
            if (titles != null) {
                titles.tick();
            }
            if (dailyLimit != null) {
                dailyLimit.tick();
            }
            if (++auditTick % AUDIT_EVERY == 0) {
                logEntityAudit();
            }
        }, 40L, 40L);

        logSummary();
    }

    @Override
    public void onDisable() {
        // 先退款再落盘：正在玩的那几把不能因为重载/关服把钱吞掉
        abortRunning();

        if (rankTicker != null) {
            Sched.cancel(rankTicker);
            rankTicker = null;
        }
        if (machines != null) {
            machines.save();
            // 展示实体是我们自己创建的、每次启用都会重建 —— 卸下时一并清掉才不会叠影子
            machines.shutdown();
        }
        if (rank != null) {
            rank.saveNow();
        }
        if (points != null) {
            points.saveNow();
        }
        if (dailyLimit != null) {
            dailyLimit.saveNow();
        }
        if (titles != null) {
            titles.close();
            titles = null;
        }
        if (ledger != null) {
            ledger.close();
        }
        if (betsSaveTask != null) {
            Sched.cancel(betsSaveTask);
            betsSaveTask = null;
        }
        saveBets();
        if (saveTask != null) {
            Sched.cancel(saveTask);
            saveTask = null;
        }
        // 静态线程池不关就会把旧 ClassLoader 吊住，/plugman reload 之后
        // 新旧两份类共存，枚举 switch 直接抛 NoClassDefFoundError
        CmdSlot.shutdownPool();
        onlineNames.clear();
        instance = null;
    }

    private void abortRunning() {
        for (GameTask task : new ArrayList<>(running)) {
            Machine machine = task.machine();
            org.bukkit.Location location = machine == null ? null : machine.at();
            if (Sched.folia() && location != null && !Bukkit.isOwnedByCurrentRegion(location)) {
                Sched.runAt(this, location, task::abort);
            } else {
                task.abort();
            }
        }
        running.clear();
    }

    public void playerJoined(Player player) {
        onlineNames.put(player.getUniqueId(), player.getName());
    }

    public void playerQuit(Player player) {
        onlineNames.remove(player.getUniqueId());
    }

    public List<String> onlinePlayerNames() {
        return new ArrayList<>(onlineNames.values());
    }

    // ------------------------------------------------------------------ 巡检

    /** 巡检节拍：rankTicker 每 2 秒一次，攒够 150 次（5 分钟）记一行。 */
    private int auditTick;
    private static final int AUDIT_EVERY = 150;

    /**
     * 每 5 分钟往日志写一行实体体检。
     *
     * <p>「在赌场待得越久越卡」如果真是实体叠出来的，这里的「实际」会一条条往上爬；
     * 数字一直不动，就说明不是插件在攒实体，得往客户端渲染量或者别的插件上找。
     * 只查机器周围十几格（走实体索引），14 台机器一轮是微秒级，不影响 tick。</p>
     */
    private void logEntityAudit() {
        // 先自愈再统计：区块被钉住之后，{@code ChunkLoadEvent} 这条自愈路径基本不会再触发，
        // 实体万一手滑被 /kill 掉就永远回不来。每 5 分钟兜一次底，代价是 14 台 × 20 次
        // getEntity（走实体索引，微秒级），比让玩家看到半台机器强得多。
        //
        // 读/摆实体都只能在机器所在的区域线程上做（Folia 会在全局线程上直接拦下），
        // 所以这两步都走回调：自愈跑完再体检，体检跑完再记日志。
        machines.ensureAll(healed -> {
            if (healed > 0) {
                getLogger().warning("[巡检] 补齐了 " + healed + " 台机器的展示实体");
            }
            machines.audit(this::logAuditRows);
        });
    }

    /** 把一轮体检结果写成一行日志（回调线程不保证，这里只做纯计算 + 写日志）。 */
    private void logAuditRows(List<MachineManager.Health> rows) {
        int want = 0;
        int have = 0;
        int loaded = 0;
        for (MachineManager.Health h : rows) {
            if (h.actual() < 0) {
                continue;                       // 区块没加载，查不到实体，别拿它算账
            }
            loaded++;
            want += h.expected();
            have += h.actual();
        }
        Runtime rt = Runtime.getRuntime();
        long mb = 1024L * 1024L;
        getLogger().info(String.format(
                "[巡检] 机器 %d 台（%d 台在加载区）· 实体 实际 %d / 应有 %d · 累计 建%d 拆%d 重建%d"
                        + " · 对局中 %d · 在线 %d · 堆 %d/%d MB",
                rows.size(), loaded, have, want,
                machines.spawnedTotal(), machines.despawnedTotal(), machines.rebuildTotal(),
                running.size(), onlineNames.size(),
                (rt.totalMemory() - rt.freeMemory()) / mb, rt.maxMemory() / mb));
        if (have > want) {
            // 自动兜底：多出来的全是「不在任何机器账上」的孤儿实体，留着只会一直吃客户端渲染。
            // Folia 下不能一次遍历全世界，改成逐台在各自区域线程上清周围那一圈。
            final int extra = have - want;
            machines.purgeEach(cleaned -> getLogger().warning("[巡检] 实体比应有多了 " + extra
                    + " 个，已自动清掉 " + cleaned + " 个孤儿"));
        }
        if (machines.rebuildTotal() - lastRebuild > 0) {
            // 两台以上在同一个巡检周期里被整台重建，基本就是区块在被反复装卸
            getLogger().warning("[巡检] 本周期内有 " + (machines.rebuildTotal() - lastRebuild)
                    + " 次整机重建，留意是不是区块反复加载/卸载");
        }
        lastRebuild = machines.rebuildTotal();
    }

    /** 上一次巡检时的重建计数，用来报「本周期新增了几次」。 */
    private long lastRebuild;

    // ------------------------------------------------------------------ 下注

    public int betOf(Player player) {
        Integer v = bets.get(player.getUniqueId());
        if (v == null || !config.tiers.contains(v)) {
            return config.defaultBet;
        }
        return v;
    }

    public void setBet(Player player, int bet) {
        Integer old = bets.put(player.getUniqueId(), bet);
        if (old != null && old == bet) {
            return;                      // 点的还是这一档，不标脏、不写盘
        }
        requestSaveBets();
    }

    public boolean isSpinning(Player player) {
        for (GameTask task : running) {
            if (task.playerId() != null && task.playerId().equals(player.getUniqueId())) {
                return true;
            }
            if (task instanceof PokerRound round && round.has(player.getUniqueId())) {
                return true;
            }
        }
        return false;
    }

    /** 玩家押的鸭子跑道（0..3）。 */
    public int laneOf(Player player) {
        Integer v = lanes.get(player.getUniqueId());
        return v == null ? 0 : Math.floorMod(v, 4);
    }

    public void setLane(Player player, int lane) {
        int want = Math.floorMod(lane, 4);
        Integer old = lanes.put(player.getUniqueId(), want);
        if (old != null && old == want) {
            return;
        }
        requestSaveBets();
    }

    public int colorOf(Player player) {
        Integer v = colors.get(player.getUniqueId());
        return v == null ? RouletteTable.RED : Math.floorMod(v, 3);
    }

    public void setColor(Player player, int color) {
        int want = Math.floorMod(color, 3);
        Integer old = colors.put(player.getUniqueId(), want);
        if (old != null && old == want) {
            return;
        }
        requestSaveBets();
    }

    /**
     * 开一把（按机器类型分流）。
     *
     * <p>三种机器共用 {@link #charge} 的校验与扣款顺序，结果都在扣款之前定死，
     * 之后只回滚不重算 —— 中途出任何问题都是原路退款，不允许静默吞钱。</p>
     */
    public boolean startSpin(Player player, Machine machine) {
        switch (machine.kind) {
            case WHEEL:
                return startWheel(player, machine);
            case DERBY:
                return startRace(player, machine);
            case PLINKO:
                return startPlinko(player, machine);
            case ROULETTE:
                return startRoulette(player, machine);
            case BLACKJACK:
                return startBlackjack(player, machine);
            case POKER:
                return startPoker(player, machine);
            default:
                return startSlot(player, machine);
        }
    }

    /** 玩家是否站在机器附近（8 格内，同一世界）。 */
    private boolean nearMachine(Player player, Machine machine) {
        org.bukkit.World world = Bukkit.getWorld(machine.worldName);
        if (world == null || !player.getWorld().equals(world)) {
            return false;
        }
        return player.getLocation().distanceSquared(machine.center(world)) <= 64.0;
    }

    /**
     * 公共校验 + 扣款：先查配置 → 权限 → 机器锁 → 个人锁 → 余额 → 实体在位 → 距离，最后才扣钱。
     *
     * @return 真正扣到钱返回 true；任何一步不过都返回 false（界面留在原地让玩家改注额）
     */
    private boolean charge(Player player, Machine machine, int bet, LocalDate chargeDay) {
        if (Sched.folia()) {
            org.bukkit.Location location = machine.at();
            if (location == null || !Bukkit.isOwnedByCurrentRegion(location)) {
                msg.send(player, "&c这台机器不在你当前的 Folia 区域，请管理员将机器移离区域边界后再试。");
                return false;
            }
        }
        if (!config.ready()) {
            msg.send(player, "&c机器配置有问题，暂时不能玩。");
            return false;
        }
        if (!player.hasPermission("minevegascasino.use")) {
            msg.send(player, "&c你没有使用游艺中心机器的权限。");
            return false;
        }
        if (!canParticipate(player)) return false;
        if (machine.busy) {
            msg.send(player, config.msgSpinning);
            return false;
        }
        if (isSpinning(player)) {
            msg.send(player, config.msgBusy);
            return false;
        }
        if (!eco.has(player, bet)) {
            msg.send(player, Msg.fill(config.msgNoMoney, "bet", String.valueOf(bet)));
            return false;
        }
        if (!machines.ensure(machine)) {
            msg.send(player, "&c这台机器所在的世界没加载，先用不了。");
            return false;
        }
        // 界面允许开着走开，但开摇必须在机器跟前：不然动画在远处播，玩家什么都看不见
        if (!nearMachine(player, machine)) {
            msg.send(player, "&c离机器太远了，走到机器旁边再玩。");
            return false;
        }
        if (!takeGameFunds(player, bet, "投入", chargeDay)) {
            getLogger().warning("[投入未受理] " + player.getName() + " 投入额 " + bet + " @ " + machine.name);
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ 三轴老虎机

    /**
     * 扣款 → 开局，一条链走完。
     *
     * <p>钱扣完到任务真正跑起来之间只要抛一次异常（实体被删、世界卸载、某个字段为空），
     * 玩家就会白丢一次注额、机器还会永久锁在 busy 上。这里统一兜住：失败必退款、必解锁。</p>
     */
    private boolean play(Player player, Machine machine, int bet, Runnable start) {
        LocalDate chargeDay = LocalDate.now();
        if (!charge(player, machine, bet, chargeDay)) {
            return false;
        }
        try {
            machine.busy = true;
            start.run();
            return true;
        } catch (Throwable t) {
            machine.busy = false;
            getLogger().log(java.util.logging.Level.SEVERE,
                    "[开局失败] " + player.getName() + " @" + machine.name + " 投入额 " + bet + " 已回滚", t);
            boolean back = eco.give(player, bet);
            if (back && dailyLimit != null) {
                dailyLimit.rollback(player.getUniqueId(), bet, chargeDay);
            }
            msg.send(player, back
                    ? "&c开局出了点问题，投入额 &f" + bet + " &cKU币已经退回。"
                    : "&c开局出了点问题，投入额退回失败，请联系管理员。");
            return false;
        }
    }

    boolean canParticipate(Player player) {
        AccountLevelGate.Decision decision = accountLevels == null
                ? new AccountLevelGate.Decision(-1) : accountLevels.check(player.getUniqueId());
        if (decision.allowed()) return true;
        Sched.player(this, player, () -> msg.send(player, decision.denialMessage()));
        return false;
    }

    /** Check account eligibility, then reserve the daily allowance before withdrawing KU币. */
    boolean takeGameFunds(Player player, long amount, String insufficientText) {
        return takeGameFunds(player, amount, insufficientText, LocalDate.now());
    }

    boolean takeGameFunds(Player player, long amount, String insufficientText, LocalDate today) {
        if (!canParticipate(player)) return false;
        if (amount <= 0L || !eco.has(player, amount)) {
            msg.send(player, "&cKU币不足以支付本次" + insufficientText + "。");
            return false;
        }
        long limit = config.dailySpendLimit;
        if (dailyLimit == null || !dailyLimit.reserve(player.getUniqueId(), amount, limit, today)) {
            long used = dailyLimit == null ? 0L : dailyLimit.spent(player.getUniqueId(), today);
            long remaining = Math.max(0L, limit - Math.min(limit, used));
            msg.send(player, "&c本次需投入 &e" + MachineManager.fmt(amount)
                    + "&c，今日累计已投入 &e" + MachineManager.fmt(used)
                    + "&c/&e" + MachineManager.fmt(limit) + "&c KU币，剩余 &e"
                    + MachineManager.fmt(remaining) + "&c KU币；服务器日期每日 00:00 重置。");
            return false;
        }
        if (!eco.take(player, amount)) {
            dailyLimit.rollback(player.getUniqueId(), amount, today);
            msg.send(player, "&c扣款失败，请稍后再试。");
            return false;
        }
        return true;
    }

    void releaseDailySpend(UUID playerId, long amount, LocalDate day) {
        if (dailyLimit != null) dailyLimit.rollback(playerId, amount, day);
    }

    private boolean startSlot(Player player, Machine machine) {
        final int bet = betOf(player);
        return play(player, machine, bet, () -> {
            // 调试挂着的「下一把必中」在这里取用：扣款已经成功，取完即删
            Debug.Entry dbg = debug.take(player.getUniqueId(), machine);
            SlotConfig cfg = config;
            SlotMachineGame.Spin spin = dbg == null
                    ? SlotMachineGame.spin(random, cfg.slotJackpotChance, cfg.slotPrizeChance)
                    : Debug.slotResult(dbg);
            new SpinTask(this, machine, player, bet, spin).begin();
        });
    }

    // ------------------------------------------------------------------ 财富轮盘

    private boolean startWheel(Player player, Machine machine) {
        final int bet = betOf(player);
        return play(player, machine, bet, () -> {
            Debug.Entry dbg = debug.take(player.getUniqueId(), machine);
            int forced = Debug.wheelSegment(dbg);
            int segment = forced >= 0 ? forced : WheelTable.roll(random);
            long pay = WheelTable.payout(bet, segment, config.wheelDivisor);
            new WheelTask(this, machine, player, bet, segment, pay).begin();
        });
    }

    // ------------------------------------------------------------------ 鸭子赛跑

    private boolean startRace(Player player, Machine machine) {
        final int bet = betOf(player);
        final int lane = laneOf(player);
        return play(player, machine, bet, () -> {
            Debug.Entry dbg = debug.take(player.getUniqueId(), machine);
            int forced = Debug.derbyWinner(dbg, lane);
            int winner = forced >= 0 ? forced : random.nextInt(RacePlan.LANES);
            RacePlan.Plan plan = RacePlan.plan(winner, random.nextLong());
            new DerbyTask(this, machine, player, bet, lane, plan).begin();
        });
    }

    // ------------------------------------------------------------------ 弹珠机

    private boolean startPlinko(Player player, Machine machine) {
        final int bet = betOf(player);
        return play(player, machine, bet, () -> {
            Debug.Entry dbg = debug.take(player.getUniqueId(), machine);
            new PlinkoTask(this, machine, player, bet, random.nextLong(),
                    Debug.plinkoPocket(dbg)).begin();
        });
    }

    // ------------------------------------------------------------------ 轮盘赌桌

    private boolean startRoulette(Player player, Machine machine) {
        final int bet = betOf(player);
        final int color = colorOf(player);
        return play(player, machine, bet, () -> {
            Debug.Entry dbg = debug.take(player.getUniqueId(), machine);
            int forced = Debug.roulettePocket(dbg, color);
            int pocket = forced >= 0 ? forced : random.nextInt(RoulettePlan.POCKETS);
            new RouletteTask(this, machine, player, bet, color, pocket).begin();
        });
    }

    // ------------------------------------------------------------------ 21 点

    private boolean startBlackjack(Player player, Machine machine) {
        final int bet = betOf(player);
        return play(player, machine, bet, () -> {
            Debug.Entry dbg = debug.take(player.getUniqueId(), machine);
            new BlackjackTask(this, machine, player, bet, random.nextLong(),
                    Debug.blackjackNatural(dbg)).begin();
        });
    }

    /** 这台机器上正在进行的 21 点局（右键机器时用来重开行动界面）。 */
    public BlackjackTask blackjackTask(Machine machine) {
        for (GameTask task : running) {
            if (task instanceof BlackjackTask bj && bj.machine() == machine) {
                return bj;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 扑克

    private boolean startPoker(Player player, Machine machine) {
        final int ante = betOf(player);
        boolean ok = play(player, machine, ante, () ->
                new PokerTask(this, machine, player, ante, random.nextLong()).begin());
        if (ok) {
            // 单人局占了桌子，等桌的人自动散场（他们没付钱，不用退）
            lobby(machine).clear();
        }
        return ok;
    }

    /** 这台机器上正在进行的扑克局（右键机器时用来重开决策界面）。 */
    public PokerTask pokerTask(Machine machine) {
        for (GameTask task : running) {
            if (task instanceof PokerTask pk && pk.machine() == machine) {
                return pk;
            }
        }
        return null;
    }

    /** 这台机器上正在进行的多人扑克局。 */
    public PokerRound roundTask(Machine machine) {
        for (GameTask task : running) {
            if (task instanceof PokerRound pr && pr.machine() == machine) {
                return pr;
            }
        }
        return null;
    }

    /** 这台机器的等桌大厅（没有就按默认注额建一个）。 */
    public PokerLobby lobby(Machine machine) {
        PokerLobby lobby = lobbies.get(machine);
        if (lobby == null) {
            lobby = new PokerLobby(machine, config.defaultBet);
            lobbies.put(machine, lobby);
        }
        return lobby;
    }

    /** 机器被拆掉时把大厅一起丢掉，免得地图里留一堆没人用的空桌。 */
    public void dropLobby(Machine machine) {
        if (machine != null) {
            lobbies.remove(machine);
        }
    }

    // ------------------------------------------------------------------ 流水落盘

    public void track(GameTask task) {
        running.add(task);
    }

    public void untrack(GameTask task) {
        running.remove(task);
    }

    /** 正在跑的对局（体检命令用来核对有没有任务泄漏）。 */
    public java.util.Set<GameTask> running() {
        return running;
    }

    /**
     * 一局结算后的记账：流水文件一行 + 按消费金额折算积分。
     *
     * <p>六类机器共用这一个入口，口径只有一处：<b>只记真正扣掉并结算掉的注额</b>，
     * 退款局、开局失败回滚的注额都不算 —— 那是玩家的钱没花出去。</p>
     */
    public long book(Machine machine, UUID id, String name, long bet, long pay, String note) {
        if (machine == null || id == null || bet <= 0) {
            return 0L;
        }
        if (titles != null) {
            titles.record(id, name, bet, pay);
        }
        long gain = points == null ? 0L : points.earn(id, name, bet);
        if (ledger != null) {
            ledger.bet(id, name, machine, bet, pay, gain, note);
        }
        return gain;
    }

    /**
     * 注额/跑道/颜色改成 2 秒合并写盘。
     *
     * <p>原来这三个 setter 每调一次就同步 {@code YamlConfiguration.save()} 一次。
     * 玩家在界面里挑注额是连点行为，点五下就是连着写五次文件 —— 那是在主线程做磁盘 IO，
     * 人多的时候会顶到 tick。这里只标脏，2 秒内多次改动合并成一次。</p>
     */
    public void requestSaveBets() {
        if (betsSaveTask != null) {
            return;
        }
        betsSaveTask = Sched.later(this, () -> {
            betsSaveTask = null;
            saveBets();
        }, 40L);
    }

    /** 5 秒合并写一次，避免每把都写盘。 */
    public void requestSave() {
        if (saveTask != null) {
            return;
        }
        saveTask = Sched.later(this, () -> {
            saveTask = null;
            if (machines != null) {
                machines.save();
            }
        }, 100L);
    }

    private void loadBets() {
        bets.clear();
        if (!betsFile.isFile()) {
            return;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(betsFile);
        if (yml.getConfigurationSection("bets") != null) {
            for (String key : yml.getConfigurationSection("bets").getKeys(false)) {
                try {
                    bets.put(UUID.fromString(key), yml.getInt("bets." + key));
                } catch (IllegalArgumentException ignored) {
                    getLogger().warning("players.yml 里有非法 UUID：" + key);
                }
            }
        }
        if (yml.getConfigurationSection("colors") != null) {
            for (String key : yml.getConfigurationSection("colors").getKeys(false)) {
                try {
                    colors.put(UUID.fromString(key), yml.getInt("colors." + key));
                } catch (IllegalArgumentException ignored) {
                    // 同上，忽略
                }
            }
        }
        if (yml.getConfigurationSection("lanes") != null) {
            for (String key : yml.getConfigurationSection("lanes").getKeys(false)) {
                try {
                    lanes.put(UUID.fromString(key), yml.getInt("lanes." + key));
                } catch (IllegalArgumentException ignored) {
                    // 同上，忽略
                }
            }
        }
    }

    private void saveBets() {
        if (betsFile == null) {
            return;
        }
        int rows = bets.size() + lanes.size() + colors.size();
        if (rows > 20000) {
            // 这三个表只增不减，人多了 YAML 会越来越肥；超过这个量就提示运维清一次
            getLogger().warning("玩家人数偏好表已有 " + rows + " 条（bets/lanes/colors），"
                    + "建议清理 players.yml 里长期不上线的条目");
        }
        YamlConfiguration yml = new YamlConfiguration();
        for (Map.Entry<UUID, Integer> e : bets.entrySet()) {
            yml.set("bets." + e.getKey(), e.getValue());
        }
        for (Map.Entry<UUID, Integer> e : lanes.entrySet()) {
            yml.set("lanes." + e.getKey(), e.getValue());
        }
        for (Map.Entry<UUID, Integer> e : colors.entrySet()) {
            yml.set("colors." + e.getKey(), e.getValue());
        }
        try {
            if (!getDataFolder().isDirectory() && !getDataFolder().mkdirs()) {
                return;
            }
            yml.save(betsFile);
        } catch (IOException e) {
            getLogger().warning("保存 players.yml 失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 重载 / 自检

    /**
     * 把 {@code xxx.yml.pending} 换成正式文件（下次加载就读新数据）。
     *
     * <p>为什么需要这套：{@code onDisable} 会把内存里的榜与累计写回 yml，
     * 于是「先上传文件、再重载」的顺序一定失败 —— 上传的内容在 onDisable 那一刻被内存盖掉。
     * 直接改线上文件又必须停机，对在线玩家影响太大。</p>
     *
     * <p>改成 pending 之后：上传 {@code .pending} → 重载 → onDisable 正常写盘 →
     * onEnable 在加载前把 pending 顶上去，全程只用一条命令。</p>
     *
     * <p>旧文件会留一份 {@code .bak_pending_<时间>}，替换出错也能退回去。</p>
     */
    private void applyPending(String... names) {
        for (String name : names) {
            File pending = new File(getDataFolder(), name + ".pending");
            if (!pending.isFile()) {
                continue;
            }
            File target = new File(getDataFolder(), name);
            try {
                if (target.isFile()) {
                    File bak = new File(getDataFolder(),
                            name + ".bak_pending_" + System.currentTimeMillis());
                    Files.copy(target.toPath(), bak.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                Files.copy(pending.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                Files.deleteIfExists(pending.toPath());
                getLogger().info("[数据] 已应用待替换的 " + name
                        + "（" + target.length() + " 字节）");
            } catch (IOException e) {
                getLogger().severe("[数据] 应用 " + name + " 失败，继续用原文件：" + e);
            }
        }
    }

    public void reloadEverything() {
        abortRunning();

        reloadConfig();
        migrateBetTiers();
        config = new SlotConfig();
        config.load(getConfig(), getLogger());
        reportWarnings();
        msg = new Msg(config.prefix);

        // 商品与价格都在 shop.yml，重载时一起刷新
        reloadShop();

        // 流水开关是缓存字段，重载时同步一次（含「关→开」时补回后台刷盘任务）
        if (ledger != null) {
            ledger.applyConfig(config);
        }
        if (titles != null) {
            titles.applyConfig();
        }

        if (machines != null) {
            machines.despawnAll();
            if (config.ready()) {
                machines.spawnAll();
            }
        }
        logSummary();
    }

    /**
     * 只重新读一遍 shop.yml（编辑器里的「重新读取」按钮用）。
     *
     * <p>商品是纯配置，读一份新的换上去就行，不用碰机器、不用断正在玩的局。</p>
     */
    public void reloadShop() {
        Shop fresh = new Shop();
        fresh.load(this, getLogger());
        shop = fresh;
        for (String w : shop.warnings()) {
            getLogger().warning("[商店] " + w);
        }
    }

    private void reportWarnings() {
        for (String w : config.warnings) {
            getLogger().warning("[配置] " + w);
        }
    }

    /**
     * 把旧版服务器配置升级到当前下注档位。Bukkit 的 saveDefaultConfig 不会把
     * 新默认键合并进已经存在的 config.yml，因此旧服会一直缺少 10000 档。
     */
    private void migrateBetTiers() {
        boolean configChanged = Wording.migrate(getConfig());
        if (!getConfig().isSet("limits.daily-spend")) {
            getConfig().set("limits.daily-spend", 100_000L);
            configChanged = true;
        }
        if (configChanged) {
            saveConfig();
            getLogger().info("[配置] 已迁移游艺展示文案并补全每日投入额度；称号 ID、玩家进度与经济配置保留");
        }
        List<Integer> tiers = getConfig().getIntegerList("bet.tiers");
        if (!tiers.isEmpty() && tiers.contains(10000)) {
            return;
        }
        List<Integer> upgraded;
        if (tiers.isEmpty()) {
            upgraded = new ArrayList<>(List.of(10, 50, 100, 500, 1000, 10000));
        } else {
            upgraded = new ArrayList<>(tiers);
            upgraded.add(10000);
        }
        getConfig().set("bet.tiers", upgraded);
        saveConfig();
        getLogger().info("[配置] 已更新 bet.tiers：" + upgraded + " KU币");
    }

    private void logSummary() {
        if (!config.ready()) {
            return;
        }
        getLogger().info(String.format(
                "转轴机 · 默认 8×8×8 停位表 · 回收率 %.2f%% · 奖励命中率 %.2f%% · 三连率 %.2f%%",
                SlotMachineGame.returnRate(config.slotJackpotChance, config.slotPrizeChance) * 100,
                SlotMachineGame.hitRate(config.slotJackpotChance, config.slotPrizeChance) * 100,
                SlotMachineGame.tripleRate(config.slotJackpotChance, config.slotPrizeChance) * 100));
        getLogger().info(String.format(
                "命运之轮 · 回收率 %.2f%% · 空转 %.0f%% · 有回报 %.0f%% · 赚到 %.0f%%（盘面倍率原样，除数 %d）",
                WheelTable.rtp(config.wheelDivisor) * 100,
                (1.0 - WheelTable.hitRate()) * 100, WheelTable.hitRate() * 100,
                WheelTable.profitRate(config.wheelDivisor) * 100, config.wheelDivisor));
        getLogger().info(String.format(
                "鸭子赛跑 · 回收率 %.2f%%（冠军 %d%% / 亚军 %d%%）",
                (config.derbyChampion + config.derbySecond) / 4.0, config.derbyChampion, config.derbySecond));
        getLogger().info("游艺中心机器就绪：" + machines.all().size() + " 台 · 投入额档位 " + config.tiers
                + " · 默认 " + config.defaultBet);
        if (rank != null) {
            int boards = 0;
            int rows = 0;
            for (Machine m : machines.all()) {
                int n = rank.size(m);
                if (n > 0) {
                    boards++;
                }
                rows += n;
            }
            getLogger().info("参与榜 " + (config.rankEnabled ? "已开启（机器面板内，前 "
                    + config.rankSize + " 名）" : "已关闭") + " · 有记录 " + boards + " 台 / " + rows + " 人");
        }
        if (points != null) {
            getLogger().info("积分 " + (config.pointsEnabled
                    ? "已开启（消费 " + config.pointsPer + " KU币 = 1 积分）" : "已关闭")
                    + " · 已有 " + points.size() + " 人 / 共 " + points.total() + " 分"
                    + " · 兑换商品 " + (shop == null ? 0 : Math.min(shop.items().size(), Shop.MAX_ITEMS)) + " 种);");
        }
        logBuildStamp();
    }

    /**
     * 把「本次加载的 jar 到底是哪一版」打进日志。
     *
     * <p>线上最容易踩的坑不是代码错，而是<b>jar 被覆盖了但插件没重载</b>：JVM 还拿着旧 jar 的
     * 中央目录偏移，去读新文件里的字节，凡是「还没被加载过」的类全都会 ClassNotFoundException，
     * 表现就是命令报错、右键没反应，但服务器本身不报启动失败。</p>
     *
     * <p>有了这行戳，出问题时拿它跟 {@code ls -l plugins/MineKUCasino-1.0.0.jar} 对一眼就知道
     * 要不要 reload。</p>
     */
    private void logBuildStamp() {
        try {
            java.io.File self = new java.io.File(getClass().getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            byte[] buf = java.nio.file.Files.readAllBytes(self.toPath());
            byte[] dig = java.security.MessageDigest.getInstance("SHA-256").digest(buf);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", dig[i]));
            }
            getLogger().info("载入的 jar：" + self.getName() + " · " + buf.length
                    + " B · sha256 " + sb + "…（改过 jar 就必须重载插件，否则会出现找不到类）");
        } catch (Throwable t) {
            getLogger().fine("读取自身 jar 指纹失败（不影响运行）：" + t);
        }
    }

    /** 给仿真脚本用的自检入口，正常运行时不用。 */
    public Set<UUID> runningPlayers() {
        Set<UUID> out = new HashSet<>();
        for (GameTask t : running) {
            if (t instanceof PokerRound round) {
                for (PokerRound.Seat seat : round.seats()) {
                    out.add(seat.id());
                }
            } else if (t.playerId() != null) {
                out.add(t.playerId());
            }
        }
        return out;
    }
}
