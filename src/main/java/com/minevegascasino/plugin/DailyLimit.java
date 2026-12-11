package com.minevegascasino.plugin;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/** Per-player daily wager turnover. Prize returns do not replenish the daily allowance. */
final class DailyLimit {
    private record Entry(LocalDate day, long amount) {}

    private final File file;
    private final Plugin plugin;
    private final Logger logger;
    private final Map<UUID, Entry> spent = new HashMap<>();
    private final AtomicLong writeSeq = new AtomicLong();
    private final Object writeLock = new Object();
    private LocalDate activeDay;
    private long writtenSeq;
    private boolean dirty;
    private boolean saveQueued;

    DailyLimit(File file, Plugin plugin, Logger logger) {
        this.file = file;
        this.plugin = plugin;
        this.logger = logger;
    }

    synchronized void load(LocalDate today) {
        spent.clear();
        activeDay = today;
        if (!file.isFile()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        LocalDate savedDay;
        try {
            savedDay = LocalDate.parse(yaml.getString("date", ""));
        } catch (RuntimeException e) {
            logger.warning("daily-spend.yml 日期无效，今日额度从 0 开始");
            dirty = true;
            return;
        }
        if (!today.equals(savedDay)) {
            dirty = true;
            return;
        }
        var section = yaml.getConfigurationSection("spend");
        if (section == null) return;
        for (String key : section.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                long amount = section.getLong(key, -1L);
                if (amount > 0L) spent.put(id, new Entry(today, amount));
            } catch (IllegalArgumentException ignored) {
                logger.warning("daily-spend.yml 含无效玩家 UUID，已忽略一条记录");
            }
        }
    }

    /** Reserves quota before calling Vault, preventing simultaneous Folia regions from overspending it. */
    synchronized boolean reserve(UUID id, long amount, long limit, LocalDate day) {
        if (id == null || amount <= 0 || limit <= 0) return false;
        switchDay(day);
        Entry old = spent.get(id);
        long used = old != null && old.day.equals(day) ? old.amount : 0L;
        if (amount > limit - Math.min(limit, used)) return false;
        spent.put(id, new Entry(day, used + amount));
        dirty = true;
        return true;
    }

    /** Releases a reservation only when the Vault withdrawal failed or a game never started. */
    synchronized void rollback(UUID id, long amount, LocalDate day) {
        if (id == null || amount <= 0) return;
        if (!day.equals(activeDay)) return;
        Entry old = spent.get(id);
        if (old == null || !old.day.equals(day)) return;
        long left = Math.max(0L, old.amount - amount);
        if (left == 0L) spent.remove(id);
        else spent.put(id, new Entry(day, left));
        dirty = true;
    }

    synchronized long spent(UUID id, LocalDate day) {
        if (!day.equals(activeDay)) return 0L;
        Entry entry = spent.get(id);
        return entry != null && entry.day.equals(day) ? entry.amount : 0L;
    }

    /** Called on the global scheduler; snapshots data before dispatching file IO. */
    void tick() {
        final String text;
        final long seq;
        synchronized (this) {
            switchDay(LocalDate.now());
            if (!dirty || saveQueued) return;
            text = encode(LocalDate.now());
            dirty = false;
            saveQueued = true;
            seq = writeSeq.incrementAndGet();
        }
        try {
            Sched.async(plugin, () -> {
                boolean ok = write(text, seq);
                synchronized (DailyLimit.this) {
                    saveQueued = false;
                    if (!ok) dirty = true;
                }
            }, 0L, 0L);
        } catch (RuntimeException e) {
            synchronized (this) {
                saveQueued = false;
                dirty = true;
            }
            logger.warning("保存每日投入额度时调度失败：" + e.getMessage());
        }
    }

    /** Synchronous final snapshot during plugin shutdown. */
    void saveNow() {
        final String text;
        final long seq;
        synchronized (this) {
            text = encode(LocalDate.now());
            dirty = false;
            seq = writeSeq.incrementAndGet();
        }
        if (!write(text, seq)) {
            synchronized (this) { dirty = true; }
        }
    }

    private synchronized String encode(LocalDate today) {
        StringBuilder out = new StringBuilder("date: '").append(today).append("'\nspend:\n");
        spent.entrySet().stream()
                .filter(e -> e.getValue().day.equals(today) && e.getValue().amount > 0L)
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> out.append("  ").append(e.getKey()).append(": ")
                        .append(e.getValue().amount).append('\n'));
        return out.toString();
    }

    private void switchDay(LocalDate day) {
        if (day.equals(activeDay)) return;
        spent.clear();
        activeDay = day;
    }

    private boolean write(String text, long seq) {
        synchronized (writeLock) {
            if (seq < writtenSeq) return true;
            try {
                File parent = file.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("无法创建插件数据目录");
                }
                Path tmp = new File(file.getPath() + ".tmp").toPath();
                Files.writeString(tmp, text, StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFail) {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                writtenSeq = seq;
                return true;
            } catch (IOException e) {
                logger.warning("保存 daily-spend.yml 失败：" + e.getMessage());
                return false;
            }
        }
    }
}
