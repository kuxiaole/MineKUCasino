package com.minevegascasino.plugin;

import cn.handyplus.title.api.PlayerTitleApi;
import cn.handyplus.title.api.param.TitleListParam;
import cn.handyplus.title.api.param.TitleRequireParam;
import cn.handyplus.title.constants.BuyTypeEnum;
import cn.handyplus.title.constants.TitlePositionEnum;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/**
 * PlayerTitle 联动：按赌场当前累计净输赢授予或收回称号。
 *
 * <p>PlayerTitle API 统一放到异步任务；只传 UUID、称号 ID 和数字快照，
 * 不读取 Bukkit 的实时实体状态。</p>
 */
public final class PlayerTitleBridge {

    private static final long VERIFY_INTERVAL_MS = 30_000L;

    private final TitleAccess titleAccess = new TitleAccess() {
        @Override
        public boolean exists(UUID id, int titleId) {
            return PlayerTitleApi.playerExistTitleId(id, titleId);
        }

        @Override
        public boolean grant(String name, UUID id, int titleId) {
            return !closed && enabled && plugin.cfg().titlesEnabled
                    && PlayerTitleApi.setPlayerTitle(name, id, titleId, 0);
        }

        @Override
        public boolean revoke(UUID id, int titleId) {
            return !closed && enabled && plugin.cfg().titlesEnabled
                    && PlayerTitleApi.removePlayerTitle(id, titleId);
        }
    };

    private final MineKUCasinoPlugin plugin;
    private final File file;
    private final LocalDateTime startedAt = LocalDateTime.now();
    private final Object lock = new Object();
    private final Object writeLock = new Object();
    private final Map<UUID, Entry> players = new HashMap<>();
    /** New settlements arriving while the first ledger scan runs. */
    private final Map<UUID, Long> bootstrapNet = new HashMap<>();
    private final Map<UUID, String> bootstrapNames = new HashMap<>();
    private final Set<UUID> pending = new HashSet<>();
    private final AtomicLong writeSeq = new AtomicLong();

    private Integer godTitleId;
    private Integer gamblerTitleId;
    private boolean ledgerInitialized;
    private volatile boolean enabled;
    private volatile boolean loaded;
    private volatile boolean playerTitleAvailable;
    private volatile boolean initializing;
    private boolean initialized;
    private boolean processing;
    private volatile boolean closed;
    private boolean dirty;
    private long writtenSeq;
    private long nextPersistAt;
    private long retryAfter;
    private String lastError = "";
    private Sched.Handle initTask;
    private Sched.Handle processTask;

    PlayerTitleBridge(MineKUCasinoPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "player-titles.yml");
    }

    /** 启动时检查软依赖，并异步初始化称号与历史流水。 */
    void start() {
        Plugin titlePlugin = Bukkit.getPluginManager().getPlugin("PlayerTitle");
        if (titlePlugin == null || !titlePlugin.isEnabled()) {
            plugin.getLogger().info("未找到 PlayerTitle，称号联动已跳过");
            return;
        }
        playerTitleAvailable = true;
        load();
        loaded = true;
        if (!plugin.cfg().titlesEnabled) {
            return;
        }
        enabled = true;
        requestInitialize();
    }

    /** Sync runtime enablement and title definitions after /slot admin reload. */
    void applyConfig() {
        if (!plugin.cfg().titlesEnabled) {
            enabled = false;
            return;
        }
        if (!playerTitleAvailable) {
            enabled = false;
            return;
        }
        if (!loaded) {
            enabled = false;
            plugin.getLogger().warning("PlayerTitle 数据未在启动时加载；请重启服务器后再启用称号联动");
            return;
        }
        enabled = true;
        synchronized (lock) {
            initialized = false;
        }
        requestInitialize();
    }

    /** 结算后立即请求同步；全局每 2 秒调用作为重试和落盘兜底。 */
    void tick() {
        if (closed || !loaded) {
            return;
        }
        if (!enabled) {
            persistWhenDisabled();
            return;
        }
        synchronized (lock) {
            if (closed || initializing || processing) {
                return;
            }
            if (System.currentTimeMillis() < retryAfter) {
                return;
            }
            if (!initialized) {
                // A failed API call can be retried on the next timer tick.
                initializing = true;
            } else if (pending.isEmpty() && (!dirty || System.currentTimeMillis() < nextPersistAt)) {
                return;
            }
            if (!initialized) {
                try {
                    initTask = Sched.async(plugin, this::initialize, 0L, 0L);
                } catch (RuntimeException e) {
                    initializing = false;
                    plugin.getLogger().warning("PlayerTitle 联动任务调度失败：" + e.getMessage());
                }
                return;
            }
            processing = true;
            try {
                processTask = Sched.async(plugin, this::process, 0L, 0L);
            } catch (RuntimeException e) {
                processing = false;
                plugin.getLogger().warning("PlayerTitle 联动任务调度失败：" + e.getMessage());
            }
        }
    }

    /** 记录一局结算后的玩家净变化；只做内存计算，不做磁盘和外部 API 调用。 */
    void record(UUID id, String name, long bet, long pay) {
        if (!loaded || closed || id == null || bet <= 0) {
            return;
        }
        synchronized (lock) {
            if (closed) return;
            Entry entry = players.computeIfAbsent(id, ignored -> new Entry());
            String playerName = name == null || name.isBlank() ? entry.name : name;
            entry.name = playerName;
            if (!ledgerInitialized) {
                bootstrapNet.merge(id, safeSubtract(pay, bet), PlayerTitleBridge::safeAdd);
                if (playerName != null && !playerName.isBlank()) {
                    bootstrapNames.put(id, playerName);
                }
            } else {
                entry.net = safeAdd(entry.net, safeSubtract(pay, bet));
                if (playerName != null && !playerName.isBlank()) {
                    entry.name = playerName;
                }
            }
            SlotConfig cfg = plugin.cfg();
            if (entry.needsSync(cfg.titleGodThreshold, cfg.titleGamblerLossThreshold,
                    System.currentTimeMillis())) pending.add(id);
            dirty = true;
        }
        if (enabled) tick();
    }

    /** 关服时取消待调度任务并同步保存称号进度。 */
    void close() {
        if (!loaded) {
            return;
        }
        SaveSnapshot snapshot;
        synchronized (lock) {
            closed = true;
            Sched.cancel(initTask);
            Sched.cancel(processTask);
            snapshot = captureSnapshot();
        }
        writeSnapshot(snapshot);
    }

    private void initialize() {
        if (closed || !enabled || !plugin.cfg().titlesEnabled) {
            synchronized (lock) {
                initializing = false;
            }
            return;
        }
        try {
            // 恢复进度不依赖第三方称号创建成功，避免接口异常让全部统计停摆。
            initializeLedger();
            if (closed) return;
            saveDirtySnapshot();
            Integer god = ensureTitle(true);
            if (god != null) {
                synchronized (lock) {
                    if (closed) return;
                    godTitleId = god;
                    dirty = true;
                }
                saveDirtySnapshot();
            }
            Integer gambler = ensureTitle(false);
            if (gambler != null) {
                synchronized (lock) {
                    if (closed) return;
                    gamblerTitleId = gambler;
                    dirty = true;
                }
                saveDirtySnapshot();
            }
            synchronized (lock) {
                if (god == null || gambler == null) {
                    initializing = false;
                    return;
                }
            }

            synchronized (lock) {
                if (closed) return;
                initialized = godTitleId != null && gamblerTitleId != null;
                // 重启或配置重载后复查实际持有，旧版永久奖励也按当前净收益同步。
                pending.addAll(players.keySet());
                lastError = "";
                retryAfter = 0L;
                initializing = false;
            }
            if (initialized) {
                plugin.getLogger().info("PlayerTitle 联动已启用：游艺之星 / 历练者称号已就绪");
                tick();
            }
        } catch (Throwable error) {
            synchronized (lock) {
                initializing = false;
                initialized = false;
            }
            reportFailure("联动初始化", error);
        }
    }

    private void initializeLedger() {
        synchronized (lock) {
            if (ledgerInitialized || closed) return;
        }
        Map<UUID, Stats.PlayerTotals> history =
                Stats.byPlayer(new File(plugin.getDataFolder(), "ledger"), startedAt);
        synchronized (lock) {
            if (closed) return;
            for (Stats.PlayerTotals total : history.values()) {
                Entry entry = players.computeIfAbsent(total.id(), ignored -> new Entry());
                entry.name = total.name();
                entry.net = total.net();
            }
            for (Map.Entry<UUID, Long> delta : bootstrapNet.entrySet()) {
                Entry entry = players.computeIfAbsent(delta.getKey(), ignored -> new Entry());
                entry.net = safeAdd(entry.net, delta.getValue());
                String latestName = bootstrapNames.get(delta.getKey());
                if (latestName != null && !latestName.isBlank()) entry.name = latestName;
            }
            bootstrapNet.clear();
            bootstrapNames.clear();
            ledgerInitialized = true;
            pending.addAll(players.keySet());
            dirty = true;
        }
        saveDirtySnapshot();
    }

    /** 创建或校验插件自己的称号，并显式保留 PlayerTitle 默认前后缀。 */
    private Integer ensureTitle(boolean god) {
        int saved;
        String name;
        String description;
        synchronized (lock) {
            saved = god ? valueOf(godTitleId) : valueOf(gamblerTitleId);
            name = god ? plugin.cfg().titleGodName : plugin.cfg().titleGamblerName;
            description = god
                    ? "MineKU Casino 当前累计净赚达到 " + plugin.cfg().titleGodThreshold + " KU币，未达标时收回"
                    : "MineKU Casino 当前累计净亏达到 " + plugin.cfg().titleGamblerLossThreshold + " KU币，未达标时收回";
        }
        if (saved > 0 && PlayerTitleApi.existTitleId(saved)) {
            // 同步颜色/名称配置，同时强制使用默认 [ ] 前后缀。
            PlayerTitleApi.updateTitleName(saved, name, true);
            PlayerTitleApi.updateTitleDesc(saved, description);
            return saved;
        }

        Integer created = PlayerTitleApi.addTitle(titleParam(name, description));
        if (created == null || created <= 0) {
            throw new IllegalStateException("PlayerTitle 创建" + (god ? "游艺之星" : "历练者")
                    + "称号返回无效 ID：" + created);
        }
        return created;
    }

    static TitleListParam titleParam(String name, String description) {
        TitleListParam param = new TitleListParam();
        param.setTitleName(name);
        param.setDay(0);
        param.setIsHide(0);
        param.setPosition(TitlePositionEnum.ALL);
        param.setDescription(description);
        // PlayerTitle 创建时会读取首个获取条件；空列表会导致 get(0) 越界。
        // 活动称号仅由达标奖励授予，不能使用可免费领取的 NOT 类型。
        TitleRequireParam activity = new TitleRequireParam();
        activity.setBuyType(BuyTypeEnum.ACTIVITY);
        activity.setBuyTypeName(BuyTypeEnum.ACTIVITY.getBuyType());
        activity.setAmount(0);
        activity.setBuyData("");
        param.setRequires(new ArrayList<>(List.of(activity)));
        param.setBuffs(new ArrayList<>());
        param.setParticle(null);
        param.setIsPrefixAndSuffix(true);
        return param;
    }

    private void process() {
        if (closed || !enabled || !plugin.cfg().titlesEnabled) {
            synchronized (lock) {
                processing = false;
            }
            return;
        }
        Set<UUID> attempted = new HashSet<>();
        try {
            Map<UUID, EntrySnapshot> work = new HashMap<>();
            synchronized (lock) {
                for (UUID id : pending) {
                    Entry entry = players.get(id);
                    if (entry != null) {
                        work.put(id, entry.snapshot());
                        attempted.add(id);
                    }
                }
                pending.clear();
            }

            Set<UUID> failed = new HashSet<>();
            Map<UUID, PlayerSync> applied = new HashMap<>();
            SlotConfig cfg = plugin.cfg();
            Integer godId;
            Integer gamblerId;
            synchronized (lock) {
                godId = godTitleId;
                gamblerId = gamblerTitleId;
            }

            for (Map.Entry<UUID, EntrySnapshot> item : work.entrySet()) {
                UUID id = item.getKey();
                if (closed || !enabled || !plugin.cfg().titlesEnabled) {
                    failed.add(id);
                    continue;
                }
                EntrySnapshot entry = item.getValue();
                PlayerSync result = reconcileTitles(titleAccess, id, entry.name, entry.net,
                        cfg.titleGodThreshold, cfg.titleGamblerLossThreshold, godId, gamblerId);
                applied.put(id, result);
                if (!result.success()) failed.add(id);
            }

            SaveSnapshot snapshot = null;
            synchronized (lock) {
                if (closed) return;
                for (Map.Entry<UUID, PlayerSync> item : applied.entrySet()) {
                    Entry entry = players.get(item.getKey());
                    if (entry != null) {
                        PlayerSync result = item.getValue();
                        if (entry.confirm(result, System.currentTimeMillis())) dirty = true;
                        // A settlement may have crossed back while the API request was in flight.
                        if (result.success() && entry.needsSync(cfg.titleGodThreshold,
                                cfg.titleGamblerLossThreshold, System.currentTimeMillis())) {
                            pending.add(item.getKey());
                        }
                    }
                }
                pending.addAll(failed);
                if (failed.isEmpty()) {
                    lastError = "";
                    retryAfter = 0L;
                } else {
                    lastError = "PlayerTitle 称号同步未完成，等待重试（" + failed.size() + " 名玩家）";
                    retryAfter = System.currentTimeMillis() + 30_000L;
                }
                // 称号立即同步，整份 YAML 仍按至少 2 秒合并写盘，避免每局重写全部历史。
                if (dirty && System.currentTimeMillis() >= nextPersistAt) {
                    snapshot = captureSnapshot();
                }
            }
            if (snapshot != null) {
                writeSnapshot(snapshot);
            }
            applied.forEach((id, result) -> {
                notifyChange(id, cfg.titleGodName, result.god.change);
                notifyChange(id, cfg.titleGamblerName, result.gambler.change);
            });
        } catch (Throwable error) {
            synchronized (lock) {
                for (UUID id : attempted) {
                    Entry entry = players.get(id);
                    if (entry != null) entry.verifiedUntil = 0L;
                }
                pending.addAll(attempted);
            }
            reportFailure("同步称号", error);
        } finally {
            boolean moreWork;
            synchronized (lock) {
                processing = false;
                moreWork = !pending.isEmpty() || !initialized;
            }
            // 处理期间发生的新结算保留在 pending 中，立即继续，无需等待下次定时检查。
            // 仅落盘失败时仍交给定时器重试，避免磁盘异常造成无间隔循环。
            if (moreWork) tick();
        }
    }

    /** Always inspect actual ownership: saved flags from older versions are not lifetime entitlements. */
    static PlayerSync reconcileTitles(TitleAccess api, UUID id, String name, long net,
                                      long godThreshold, long gamblerLoss, int godId, int gamblerId) {
        boolean wantGod = net >= godThreshold;
        boolean wantGambler = net <= -gamblerLoss;
        TitleSync god = new TitleSync(true, api.exists(id, godId), TitleChange.UNCHANGED);
        TitleSync gambler = new TitleSync(true, api.exists(id, gamblerId), TitleChange.UNCHANGED);
        // Remove ineligible titles first, so switching cannot leave both achievements owned.
        if (!wantGod) god = syncTitle(api, id, name, godId, god.held, false);
        if (!wantGambler) gambler = syncTitle(api, id, name, gamblerId, gambler.held, false);
        if (god.success && gambler.success) {
            if (wantGod) god = syncTitle(api, id, name, godId, god.held, true);
            if (wantGambler) gambler = syncTitle(api, id, name, gamblerId, gambler.held, true);
        }
        return new PlayerSync(god, gambler);
    }

    private static TitleSync syncTitle(TitleAccess api, UUID id, String name, int titleId,
                                       boolean held, boolean wanted) {
        if (held == wanted) return new TitleSync(true, held, TitleChange.UNCHANGED);
        boolean success = wanted
                ? name != null && !name.isBlank() && api.grant(name, id, titleId)
                : api.revoke(id, titleId);
        return new TitleSync(success, success ? wanted : held, !success ? TitleChange.UNCHANGED
                : wanted ? TitleChange.GRANTED : TitleChange.REVOKED);
    }

    interface TitleAccess {
        boolean exists(UUID id, int titleId);
        boolean grant(String name, UUID id, int titleId);
        boolean revoke(UUID id, int titleId);
    }

    enum TitleChange { UNCHANGED, GRANTED, REVOKED }

    record TitleSync(boolean success, boolean held, TitleChange change) {}

    record PlayerSync(TitleSync god, TitleSync gambler) {
        boolean success() { return god.success && gambler.success; }
    }

    private void notifyChange(UUID id, String title, TitleChange change) {
        if (closed || change == TitleChange.UNCHANGED) return;
        boolean granted = change == TitleChange.GRANTED;
        plugin.getLogger().info("PlayerTitle 称号已" + (granted ? "发放：" : "收回：") + id + " / " + title);
        Sched.run(plugin, () -> {
            if (closed) return;
            org.bukkit.entity.Player player = Bukkit.getPlayer(id);
            Sched.player(plugin, player, () -> {
                if (!closed) plugin.msg().send(player, granted
                        ? "&a当前累计净盈亏已达标，获得称号 " + title
                                + "&a！使用 &e/plt open &a佩戴；不再达标时自动收回。"
                        : "&e当前累计净盈亏已不满足条件，称号 " + title + "&e已收回，再次达标可重新获得。");
            });
        });
    }

    private void reportFailure(String action, Throwable error) {
        synchronized (lock) {
            lastError = action + "：" + error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage());
            retryAfter = System.currentTimeMillis() + 30_000L;
        }
        if (!closed) plugin.getLogger().log(Level.WARNING,
                "PlayerTitle " + action + "失败，30 秒后自动重试；/slot titles 可查看状态", error);
    }

    Status status(UUID id) {
        synchronized (lock) {
            Entry entry = id == null ? null : players.get(id);
            return new Status(playerTitleAvailable, enabled, ledgerInitialized, initialized,
                    valueOf(godTitleId), valueOf(gamblerTitleId),
                    entry == null ? 0L : entry.net, entry != null && entry.godAwarded,
                    entry != null && entry.gamblerAwarded, lastError);
        }
    }

    boolean retry() {
        synchronized (lock) {
            if (closed || !loaded || !enabled || initializing || processing) return false;
            initialized = false;
            retryAfter = 0L;
            pending.addAll(players.keySet());
        }
        requestInitialize();
        return true;
    }

    record Status(boolean available, boolean enabled, boolean ledgerReady, boolean ready,
                  int godId, int gamblerId, long net, boolean godAwarded,
                  boolean gamblerAwarded, String error) {
    }

    private void load() {
        if (!file.isFile()) {
            return;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        int god = yml.getInt("titles.god", 0);
        int gambler = yml.getInt("titles.gambler", 0);
        godTitleId = god > 0 ? god : null;
        gamblerTitleId = gambler > 0 ? gambler : null;
        ledgerInitialized = yml.getBoolean("ledger-initialized", false);
        if (yml.getConfigurationSection("players") == null) {
            return;
        }
        for (String raw : yml.getConfigurationSection("players").getKeys(false)) {
            UUID id;
            try {
                id = UUID.fromString(raw);
            } catch (IllegalArgumentException e) {
                continue;
            }
            Entry entry = new Entry();
            String base = "players." + raw;
            entry.name = yml.getString(base + ".name", "");
            entry.net = yml.getLong(base + ".net", 0L);
            entry.godAwarded = yml.getBoolean(base + ".god-awarded", false);
            entry.gamblerAwarded = yml.getBoolean(base + ".gambler-awarded", false);
            players.put(id, entry);
        }
    }

    private void requestInitialize() {
        synchronized (lock) {
            if (!enabled || closed || initializing || initialized || processing) {
                return;
            }
            initializing = true;
            try {
                initTask = Sched.async(plugin, this::initialize, 0L, 0L);
            } catch (RuntimeException e) {
                initializing = false;
                plugin.getLogger().warning("PlayerTitle 联动初始化失败：" + e.getMessage());
            }
        }
    }

    /** Capture immutable data under lock; serialize and write on this async caller outside it. */
    private void saveDirtySnapshot() {
        SaveSnapshot snapshot;
        synchronized (lock) {
            if (closed || !dirty) {
                return;
            }
            snapshot = captureSnapshot();
        }
        writeSnapshot(snapshot);
    }

    /** 配置关闭称号时仍持久化净输赢，之后重新启用不会漏计。 */
    private void persistWhenDisabled() {
        synchronized (lock) {
            if (closed || processing || initializing || !dirty) {
                return;
            }
            processing = true;
            try {
                processTask = Sched.async(plugin, () -> {
                    try {
                        saveDirtySnapshot();
                    } finally {
                        synchronized (lock) {
                            processing = false;
                        }
                    }
                }, 0L, 0L);
            } catch (RuntimeException e) {
                processing = false;
                plugin.getLogger().warning("PlayerTitle 进度保存任务调度失败：" + e.getMessage());
            }
        }
    }

    /** Called under lock; no sorting, YAML construction or I/O may occur here. */
    private SaveSnapshot captureSnapshot() {
        Map<UUID, SavedEntry> entries = new HashMap<>(players.size());
        players.forEach((id, entry) -> entries.put(id, entry.saved()));
        SaveSnapshot snapshot = new SaveSnapshot(valueOf(godTitleId), valueOf(gamblerTitleId),
                ledgerInitialized, Map.copyOf(entries), writeSeq.incrementAndGet());
        dirty = false;
        nextPersistAt = System.currentTimeMillis() + 2_000L;
        return snapshot;
    }

    private void writeSnapshot(SaveSnapshot snapshot) {
        try {
            write(encode(snapshot), snapshot.seq);
        } catch (RuntimeException error) {
            synchronized (lock) {
                if (!closed) dirty = true;
            }
            throw error;
        }
    }

    static String encode(SaveSnapshot snapshot) {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("titles.god", snapshot.godId);
        yml.set("titles.gambler", snapshot.gamblerId);
        yml.set("ledger-initialized", snapshot.ledgerInitialized);
        List<UUID> ids = new ArrayList<>(snapshot.entries.keySet());
        ids.sort(UUID::compareTo);
        for (UUID id : ids) {
            SavedEntry entry = snapshot.entries.get(id);
            String base = "players." + id;
            yml.set(base + ".name", entry.name == null ? "" : entry.name);
            yml.set(base + ".net", entry.net);
            yml.set(base + ".god-awarded", entry.godAwarded);
            yml.set(base + ".gambler-awarded", entry.gamblerAwarded);
        }
        return "# MineKU Casino · PlayerTitle 联动数据，请勿手改\n" + yml.saveToString();
    }

    private void write(String text, long seq) {
        synchronized (writeLock) {
            if (seq < writtenSeq) {
                return;
            }
            try {
                File dir = plugin.getDataFolder();
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    return;
                }
                Path tmp = new File(dir, "player-titles.yml.tmp").toPath();
                Files.write(tmp, text.getBytes(StandardCharsets.UTF_8));
                try {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFail) {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                writtenSeq = seq;
            } catch (IOException e) {
                synchronized (lock) {
                    if (!closed) dirty = true;
                }
                plugin.getLogger().warning("保存 player-titles.yml 失败：" + e.getMessage());
            }
        }
    }

    private static int valueOf(Integer value) {
        return value == null ? 0 : value;
    }

    private static long safeAdd(long a, long b) {
        if (b > 0L && a > Long.MAX_VALUE - b) {
            return Long.MAX_VALUE;
        }
        if (b < 0L && a < Long.MIN_VALUE - b) {
            return Long.MIN_VALUE;
        }
        return a + b;
    }

    private static long safeSubtract(long a, long b) {
        if (b > 0L && a < Long.MIN_VALUE + b) {
            return Long.MIN_VALUE;
        }
        if (b < 0L && a > Long.MAX_VALUE + b) {
            return Long.MAX_VALUE;
        }
        return a - b;
    }

    static final class Entry {
        String name = "";
        long net;
        boolean godAwarded;
        boolean gamblerAwarded;
        // Transient: YAML award flags alone never establish verified API ownership.
        long verifiedUntil;

        boolean needsSync(long godThreshold, long gamblerLoss, long now) {
            return verifiedUntil == 0L || now >= verifiedUntil
                    || godAwarded != (net >= godThreshold)
                    || gamblerAwarded != (net <= -gamblerLoss);
        }

        boolean confirm(PlayerSync result, long now) {
            boolean changed = godAwarded != result.god.held || gamblerAwarded != result.gambler.held;
            godAwarded = result.god.held;
            gamblerAwarded = result.gambler.held;
            verifiedUntil = result.success() ? now + VERIFY_INTERVAL_MS : 0L;
            return changed;
        }

        SavedEntry saved() {
            return new SavedEntry(name, net, godAwarded, gamblerAwarded);
        }

        EntrySnapshot snapshot() {
            return new EntrySnapshot(name, net);
        }
    }

    private record EntrySnapshot(String name, long net) {
    }

    record SavedEntry(String name, long net, boolean godAwarded, boolean gamblerAwarded) {}

    record SaveSnapshot(int godId, int gamblerId, boolean ledgerInitialized,
                        Map<UUID, SavedEntry> entries, long seq) {}
}
