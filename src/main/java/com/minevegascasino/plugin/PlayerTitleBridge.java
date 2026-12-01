package com.minevegascasino.plugin;

import cn.handyplus.title.api.PlayerTitleApi;
import cn.handyplus.title.api.param.TitleListParam;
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

/**
 * PlayerTitle 联动：按赌场累计净输赢授予称号。
 *
 * <p>PlayerTitle API 统一放到异步任务；只传 UUID、称号 ID 和数字快照，
 * 不读取 Bukkit 的实时实体状态。</p>
 */
public final class PlayerTitleBridge {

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

    /** 每 2 秒由全局调度器调用，合并处理称号授予和状态落盘。 */
    void tick() {
        if (closed || !loaded) {
            return;
        }
        if (!enabled) {
            persistWhenDisabled();
            return;
        }
        synchronized (lock) {
            if (initializing || processing) {
                return;
            }
            if (!initialized) {
                // A failed API call can be retried on the next timer tick.
                initializing = true;
            } else if (!dirty && pending.isEmpty()) {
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
        }
        try {
            processTask = Sched.async(plugin, this::process, 0L, 0L);
        } catch (RuntimeException e) {
            synchronized (lock) {
                processing = false;
            }
            plugin.getLogger().warning("PlayerTitle 联动任务调度失败：" + e.getMessage());
        }
    }

    /** 记录一局结算后的玩家净变化；只做内存计算，不做磁盘和外部 API 调用。 */
    void record(UUID id, String name, long bet, long pay) {
        if (!loaded || closed || id == null || bet <= 0) {
            return;
        }
        synchronized (lock) {
            Entry entry = players.computeIfAbsent(id, ignored -> new Entry());
            String playerName = name == null || name.isBlank() ? entry.name : name;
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
            pending.add(id);
            dirty = true;
        }
    }

    /** 关服时取消待调度任务并同步保存称号进度。 */
    void close() {
        if (!loaded) {
            return;
        }
        closed = true;
        Sched.cancel(initTask);
        Sched.cancel(processTask);
        String snapshot;
        long seq;
        synchronized (lock) {
            snapshot = encode();
            dirty = false;
            seq = writeSeq.incrementAndGet();
        }
        write(snapshot, seq);
    }

    private void initialize() {
        if (closed || !enabled || !plugin.cfg().titlesEnabled) {
            synchronized (lock) {
                initializing = false;
            }
            return;
        }
        try {
            Integer god = ensureTitle(true);
            if (god != null) {
                synchronized (lock) {
                    godTitleId = god;
                    dirty = true;
                }
                saveDirtySnapshot();
            }
            Integer gambler = ensureTitle(false);
            if (gambler != null) {
                synchronized (lock) {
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

            if (!ledgerInitialized) {
                Map<UUID, Stats.PlayerTotals> history =
                        Stats.byPlayer(new File(plugin.getDataFolder(), "ledger"), startedAt);
                synchronized (lock) {
                    for (Stats.PlayerTotals total : history.values()) {
                        Entry entry = players.computeIfAbsent(total.id(), ignored -> new Entry());
                        entry.name = total.name();
                        entry.net = total.net();
                    }
                    for (Map.Entry<UUID, Long> delta : bootstrapNet.entrySet()) {
                        Entry entry = players.computeIfAbsent(delta.getKey(), ignored -> new Entry());
                        entry.net = safeAdd(entry.net, delta.getValue());
                        String latestName = bootstrapNames.get(delta.getKey());
                        if (latestName != null && !latestName.isBlank()) {
                            entry.name = latestName;
                        }
                    }
                    bootstrapNet.clear();
                    bootstrapNames.clear();
                    ledgerInitialized = true;
                    pending.addAll(players.keySet());
                    dirty = true;
                }
            }
            synchronized (lock) {
                initialized = godTitleId != null && gamblerTitleId != null;
                initializing = false;
            }
            if (initialized) {
                plugin.getLogger().info("PlayerTitle 联动已启用：赌神 / 赌徒称号已就绪");
            }
        } catch (Throwable error) {
            synchronized (lock) {
                initializing = false;
                initialized = false;
            }
            plugin.getLogger().warning("PlayerTitle 联动初始化失败：" + error.getMessage());
        }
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
                    ? "MineKU Casino 累计净赚达到 " + plugin.cfg().titleGodThreshold + " KU币"
                    : "MineKU Casino 累计净亏达到 " + plugin.cfg().titleGamblerLossThreshold + " KU币";
        }
        if (saved > 0 && PlayerTitleApi.existTitleId(saved)) {
            // 同步颜色/名称配置，同时强制使用默认 [ ] 前后缀。
            PlayerTitleApi.updateTitleName(saved, name, true);
            PlayerTitleApi.updateTitleDesc(saved, description);
            return saved;
        }

        TitleListParam param = new TitleListParam();
        param.setTitleName(name);
        param.setDay(0);
        param.setIsHide(0);
        param.setDescription(description);
        param.setRequires(new ArrayList<>());
        param.setBuffs(new ArrayList<>());
        param.setParticle(null);
        param.setIsPrefixAndSuffix(true);
        Integer created = PlayerTitleApi.addTitle(param);
        if (created == null || created <= 0) {
            plugin.getLogger().warning("PlayerTitle 创建" + (god ? "赌神" : "赌徒") + "称号失败");
            return null;
        }
        return created;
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
            Set<UUID> godGranted = new HashSet<>();
            Set<UUID> gamblerGranted = new HashSet<>();
            long godThreshold = plugin.cfg().titleGodThreshold;
            long gamblerLoss = plugin.cfg().titleGamblerLossThreshold;
            Integer godId;
            Integer gamblerId;
            synchronized (lock) {
                godId = godTitleId;
                gamblerId = gamblerTitleId;
            }

            for (Map.Entry<UUID, EntrySnapshot> item : work.entrySet()) {
                UUID id = item.getKey();
                EntrySnapshot entry = item.getValue();
                if (entry.name == null || entry.name.isBlank()) {
                    failed.add(id);
                    continue;
                }
                if (godId != null && !entry.godAwarded && entry.net >= godThreshold) {
                    if (PlayerTitleApi.setPlayerTitle(id, godId, 0)) {
                        godGranted.add(id);
                    } else {
                        failed.add(id);
                    }
                }
                if (gamblerId != null && !entry.gamblerAwarded && entry.net <= -gamblerLoss) {
                    if (PlayerTitleApi.setPlayerTitle(id, gamblerId, 0)) {
                        gamblerGranted.add(id);
                    } else {
                        failed.add(id);
                    }
                }
            }

            String snapshot = null;
            long seq = 0L;
            synchronized (lock) {
                for (UUID id : godGranted) {
                    Entry entry = players.get(id);
                    if (entry != null) {
                        entry.godAwarded = true;
                        dirty = true;
                    }
                }
                for (UUID id : gamblerGranted) {
                    Entry entry = players.get(id);
                    if (entry != null) {
                        entry.gamblerAwarded = true;
                        dirty = true;
                    }
                }
                pending.addAll(failed);
                if (dirty) {
                    snapshot = encode();
                    dirty = false;
                    seq = writeSeq.incrementAndGet();
                }
            }
            if (snapshot != null) {
                write(snapshot, seq);
            }
        } catch (Throwable error) {
            synchronized (lock) {
                pending.addAll(attempted);
            }
            plugin.getLogger().warning("PlayerTitle 授予称号失败：" + error.getMessage());
        } finally {
            synchronized (lock) {
                processing = false;
            }
        }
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
            if (!enabled || closed || initializing || initialized) {
                return;
            }
            initializing = true;
        }
        try {
            initTask = Sched.async(plugin, this::initialize, 0L, 0L);
        } catch (RuntimeException e) {
            synchronized (lock) {
                initializing = false;
            }
            plugin.getLogger().warning("PlayerTitle 联动初始化失败：" + e.getMessage());
        }
    }

    /** Persist asynchronously captured state without holding the data lock during file I/O. */
    private void saveDirtySnapshot() {
        String snapshot;
        long seq;
        synchronized (lock) {
            if (!dirty) {
                return;
            }
            snapshot = encode();
            dirty = false;
            seq = writeSeq.incrementAndGet();
        }
        write(snapshot, seq);
    }

    /** 配置关闭称号时仍持久化净输赢，之后重新启用不会漏计。 */
    private void persistWhenDisabled() {
        synchronized (lock) {
            if (processing || !dirty) {
                return;
            }
            processing = true;
        }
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
            synchronized (lock) {
                processing = false;
            }
            plugin.getLogger().warning("PlayerTitle 进度保存任务调度失败：" + e.getMessage());
        }
    }

    /** 在 lock 内调用，返回当前状态的完整 YAML 快照。 */
    private String encode() {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("titles.god", valueOf(godTitleId));
        yml.set("titles.gambler", valueOf(gamblerTitleId));
        yml.set("ledger-initialized", ledgerInitialized);
        List<UUID> ids = new ArrayList<>(players.keySet());
        ids.sort(UUID::compareTo);
        for (UUID id : ids) {
            Entry entry = players.get(id);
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

    private static final class Entry {
        String name = "";
        long net;
        boolean godAwarded;
        boolean gamblerAwarded;

        EntrySnapshot snapshot() {
            return new EntrySnapshot(name, net, godAwarded, gamblerAwarded);
        }
    }

    private record EntrySnapshot(String name, long net, boolean godAwarded, boolean gamblerAwarded) {
    }
}
