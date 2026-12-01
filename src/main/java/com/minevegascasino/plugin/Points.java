package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 消费积分：在机器上每花掉一笔KU币，按比例攒积分，积分在兑换界面里换东西。
 *
 * <p><b>折算不丢零头</b>：不是每局单独 {@code bet / 10}，那样投 15 KU币每局都会丢 5 的零头。
 * 这里存「累计消费」，每次拿 {@code (新累计/10) - (旧累计/10)} 的差额记账 ——
 * 三局 15 KU币合起来该得 4 分，实际也正好得 4 分。</p>
 *
 * <p>口径与豪客榜一致：只算真正扣掉并结算掉的注额，退款局不计。</p>
 */
public final class Points {

    /** 单个玩家积分上限，防手滑写个天文数字把界面撑爆。 */
    static final long MAX = 100_000_000L;

    private final MineKUCasinoPlugin plugin;
    private final File file;

    private final Map<UUID, Long> points = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, String> names = new java.util.concurrent.ConcurrentHashMap<>();
    /** 累计消费KU币（算积分的基数）。 */
    private final Map<UUID, Long> spent = new java.util.concurrent.ConcurrentHashMap<>();
    /** 累计兑换掉的积分。 */
    private final Map<UUID, Long> redeemed = new java.util.concurrent.ConcurrentHashMap<>();

    private volatile boolean dirty;
    private Sched.Handle saveTask;
    /**
     * 落盘顺序号。{@link #write} 只认号最大的那笔，旧号直接丢。
     *
     * <p>不然 {@code saveNow()} 同步写完之后，{@code tick()} 早先排进异步队列的那份
     * 旧快照还会晚到一步，把新数据盖回去。</p>
     */
    private final java.util.concurrent.atomic.AtomicLong writeSeq =
            new java.util.concurrent.atomic.AtomicLong();
    private long writtenSeq;
    private final Object writeLock = new Object();

    Points(MineKUCasinoPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "points.yml");
    }

    // ------------------------------------------------------------------ 生命周期

    void load() {
        points.clear();
        names.clear();
        spent.clear();
        redeemed.clear();
        if (!file.isFile()) {
            return;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        if (yml.getConfigurationSection("points") == null) {
            return;
        }
        int bad = 0;
        for (String key : yml.getConfigurationSection("points").getKeys(false)) {
            UUID id;
            try {
                id = UUID.fromString(key);
            } catch (IllegalArgumentException e) {
                bad++;
                continue;
            }
            Entry e = parse(yml.getString("points." + key));
            if (e == null) {
                bad++;
                continue;
            }
            points.put(id, e.points);
            spent.put(id, e.spent);
            redeemed.put(id, e.redeemed);
            if (!e.name.isEmpty()) {
                names.put(id, e.name);
            }
        }
        if (bad > 0) {
            plugin.getLogger().warning("points.yml 里有 " + bad + " 条无法解析的记录，已跳过");
        }
    }

    /** 每 40 tick 调一次：有变动就异步落盘，2 秒内的连续改动合并成一次写。 */
    void tick() {
        if (!dirty || saveTask != null) {
            return;
        }
        dirty = false;
        final String text = encode(points, names, spent, redeemed);
        final long seq = writeSeq.incrementAndGet();
        try {
            saveTask = Sched.async(plugin, () -> {
                saveTask = null;
                write(text, seq);
            }, 0L, 0L);
        } catch (RuntimeException e) {
            // 调度器已关（关服途中）就直接写，总比丢了好
            saveTask = null;
            write(text, seq);
        }
    }

    /** 关服 / 重载：同步写一次。 */
    void saveNow() {
        if (saveTask != null) {
            Sched.cancel(saveTask);
            saveTask = null;
        }
        if (!dirty && file.isFile()) {
            return;
        }
        dirty = false;
        write(encode(points, names, spent, redeemed), writeSeq.incrementAndGet());
    }

    private void write(String text, long seq) {
        synchronized (writeLock) {
            if (seq < writtenSeq) {
                // 有更新的一笔已经落盘了，这份是旧快照，丢掉
                return;
            }
            try {
                File dir = plugin.getDataFolder();
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    return;
                }
                Path tmp = new File(dir, "points.yml.tmp").toPath();
                Files.write(tmp, text.getBytes(StandardCharsets.UTF_8));
                try {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFail) {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                writtenSeq = seq;
            } catch (IOException e) {
                plugin.getLogger().warning("保存 points.yml 失败：" + e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------ 查询

    public long get(UUID id) {
        Long v = points.get(id);
        return v == null ? 0L : v;
    }

    public String nameOf(UUID id) {
        String v = names.get(id);
        return v == null ? "" : v;
    }

    /** 累计消费KU币（算积分用的基数，界面上给玩家看“我在这花了多少”）。 */
    public long spentOf(UUID id) {
        Long v = spent.get(id);
        return v == null ? 0L : v;
    }

    public long redeemedOf(UUID id) {
        Long v = redeemed.get(id);
        return v == null ? 0L : v;
    }

    public int size() {
        return points.size();
    }

    /** 按名字反查 UUID（管理员命令先用它，免得为了查个分去联网拉正版档案）。 */
    public UUID findByName(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        for (Map.Entry<UUID, String> e : names.entrySet()) {
            if (name.equalsIgnoreCase(e.getValue())) {
                return e.getKey();
            }
        }
        return null;
    }

    public long total() {
        long sum = 0L;
        for (long v : points.values()) {
            sum += v;
        }
        return sum;
    }

    // ------------------------------------------------------------------ 记账

    /**
     * 记一次消费并折算积分。
     *
     * @return 本次真正新增的积分（可能为 0）
     */
    public synchronized long earn(UUID id, String name, long spend) {
        if (id == null || spend <= 0) {
            return 0L;
        }
        if (name != null && !name.isEmpty()) {
            names.put(id, name);
        }
        long before = spentOf(id);
        long after = before + spend;
        spent.put(id, after);

        if (!plugin.cfg().pointsEnabled) {
            dirty = true;
            return 0L;
        }
        int per = Math.max(1, plugin.cfg().pointsPer);
        // 差额法：把零头留在累计额里，下一局接着攒
        long gain = gain(before, after, per);
        if (gain <= 0) {
            dirty = true;
            return 0L;
        }
        long old = get(id);
        long now = clampAdd(old, gain);
        points.put(id, now);
        dirty = true;
        return now - old;
    }

    /** 兑换扣分。余额不足返回 false（不动任何数据）。 */
    public synchronized boolean redeem(UUID id, long cost, String note) {
        if (id == null || cost <= 0) {
            return false;
        }
        long have = get(id);
        if (have < cost) {
            return false;
        }
        long left = have - cost;
        points.put(id, left);
        redeemed.put(id, clampAdd(redeemedOf(id), cost));
        dirty = true;
        plugin.ledger().point(id, names.get(id), -cost, note);
        return true;
    }

    /** 兑换失败把扣掉的积分退回去（流水里写清原因，方便和玩家对账）。 */
    public synchronized void refund(UUID id, String name, long amount, String note) {
        if (id == null || amount <= 0) {
            return;
        }
        points.put(id, clampAdd(get(id), amount));
        dirty = true;
        plugin.ledger().point(id, name, amount, note);
    }

    // ------------------------------------------------------------------ 管理操作

    /** 管理员加积分，返回加完之后的余额。 */
    public synchronized long give(UUID id, String name, long amount) {
        if (id == null || amount <= 0) {
            return get(id);
        }
        if (name != null && !name.isEmpty()) {
            names.put(id, name);
        }
        long now = clampAdd(get(id), amount);
        points.put(id, now);
        dirty = true;
        plugin.ledger().point(id, name, amount, "管理员发放");
        return now;
    }

    /** 管理员扣积分，扣不满就扣到 0，返回实际扣掉的数。 */
    public synchronized long take(UUID id, long amount) {
        if (id == null || amount <= 0) {
            return 0L;
        }
        long have = get(id);
        long cut = Math.min(have, amount);
        if (cut <= 0) {
            return 0L;
        }
        points.put(id, have - cut);
        dirty = true;
        plugin.ledger().point(id, names.get(id), -cut, "管理员扣除");
        return cut;
    }

    /** 管理员直接设成某个数，返回旧值。 */
    public synchronized long set(UUID id, String name, long amount) {
        if (id == null) {
            return 0L;
        }
        if (name != null && !name.isEmpty()) {
            names.put(id, name);
        }
        long old = get(id);
        points.put(id, Math.max(0L, Math.min(MAX, amount)));
        dirty = true;
        plugin.ledger().point(id, name, get(id) - old, "管理员设置");
        return old;
    }

    private static long clampAdd(long a, long b) {
        long v = a + b;
        if (v < 0) {
            return 0L;
        }
        return Math.min(MAX, v);
    }

    // ------------------------------------------------------------------ 编解码（纯函数，可离线单测）

    /**
     * 差额法算这一笔该得几分（纯函数，可离线单测）。
     *
     * <p>为什么不是 {@code spend / per}：注额档位是 10/50/100/500/1000，都能被 10 整除，
     * 看起来一局一算也没事；但管理员随时可能改档位、也可能是自定的零碎金额，
     * 一局一截会把每一笔的零头都丢掉，累计越玩越少。用累计差额算，零头一直留在账上。</p>
     */
    static long gain(long spentBefore, long spentAfter, int per) {
        int p = Math.max(1, per);
        return Math.max(0L, spentAfter / p - spentBefore / p);
    }

    /** 一条玩家记录：积分 / 累计消费 / 已兑换 / 名字。 */
    static final class Entry {
        final long points;
        final long spent;
        final long redeemed;
        final String name;

        Entry(long points, long spent, long redeemed, String name) {
            this.points = points;
            this.spent = spent;
            this.redeemed = redeemed;
            this.name = name == null ? "" : name;
        }
    }

    /**
     * 解析 {@code 积分|名字|累计消费|已兑换}。
     *
     * <p>只写了两段（早期文件 / 手改过）也能读：缺的字段按 0 处理，别为一行坏数据把整张表清空。</p>
     */
    static Entry parse(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        String[] parts = value.split("\\|", 4);
        try {
            long pts = parseLong(parts[0], 0L);
            String name = parts.length > 1 ? parts[1] : "";
            long spent = parts.length > 2 ? parseLong(parts[2], 0L) : 0L;
            long redeemed = parts.length > 3 ? parseLong(parts[3], 0L) : 0L;
            return new Entry(Math.max(0L, Math.min(MAX, pts)), Math.max(0L, spent),
                    Math.max(0L, redeemed), name);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** 整表编成 YAML 文本（主线程调用，异步写盘）。 */
    static String encode(Map<UUID, Long> points, Map<UUID, String> names,
                         Map<UUID, Long> spent, Map<UUID, Long> redeemed) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("# MineKU Casino · 玩家积分（插件自动维护，别手改）\n");
        sb.append("# 格式：`积分|名字|累计消费KU币|累计兑换积分`\n");
        sb.append("points:\n");
        List<UUID> keys = new ArrayList<>(points.keySet());
        Collections.sort(keys);
        for (UUID id : keys) {
            long v = points.getOrDefault(id, 0L);
            String nm = names.getOrDefault(id, "");
            long sp = spent.getOrDefault(id, 0L);
            long rd = redeemed.getOrDefault(id, 0L);
            if (nm.indexOf('|') >= 0) {
                nm = nm.replace('|', '_');    // 名字里不该有竖线，坏了也不能撕坏格式
            }
            sb.append("  ").append(id).append(": \"")
                    .append(v).append('|').append(nm).append('|')
                    .append(sp).append('|').append(rd).append("\"\n");
        }
        return sb.toString();
    }

    /** 小工具：把数字写成带千分位的串（界面里用）。 */
    static String fmt(long v) {
        return String.format(Locale.ROOT, "%,d", v);
    }
}
