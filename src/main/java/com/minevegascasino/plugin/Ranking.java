package com.minevegascasino.plugin;

import org.bukkit.Bukkit;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 每台机器的累计投入榜。
 *
 * <p>口径：玩家在这台机器上真正结算掉的下注额之和（KU币），退款局不计。
 * 只累加、不清零，所以是「历史总投入」而不是「今天投入」。</p>
 *
 * <p>性能：记账是一次 HashMap 累加，O(1)；取前十是 O(玩家数 × 10) 的插入，
 * 不带排序分配；落盘走「主线程拼字符串 + 异步写文件」，磁盘 IO 永远不在 tick 里。</p>
 */
public final class Ranking {

    /** 榜单长度上限（只留前十，多的不进内存里的排行结构，但累计值全保留）。 */
    public static final int MAX_SIZE = 20;

    /** 两次落盘之间至少隔这么久（毫秒）。排行榜晚半分钟落盘没人看得出来，但磁盘 IO 是实打实的。 */
    private static final long SAVE_GAP_MS = 60_000L;

    /** 一行榜。 */
    public static final class Row {
        public final UUID id;
        public final String name;
        public final long in;
        public int rank;

        Row(UUID id, String name, long in) {
            this.id = id;
            this.name = name;
            this.in = in;
        }
    }

    private final MineKUCasinoPlugin plugin;
    private final File file;

    /** 机器名（原样） → (玩家 → 累计投入)。 */
    /** 机器名 -> (玩家 -> 投入)。各区域线程会并发记账，必须用并发容器。 */
    private final Map<String, Map<UUID, Long>> board = new java.util.concurrent.ConcurrentHashMap<>();
    /** 玩家 → 最后一次见到的名字。离线玩家也要能上榜。 */
    private final Map<UUID, String> names = new java.util.concurrent.ConcurrentHashMap<>();

    private volatile boolean fileDirty;
    private long lastSave;

    /**
     * 落盘顺序号。{@link #write} 只认号最大的那笔，旧号直接丢。
     *
     * <p>不然 {@code purge()} 同步写完之后，{@code tick()} 早先排进异步队列的那份
     * 旧快照还会晚到一步，把刚删掉的机器榜又写回去。</p>
     */
    private final java.util.concurrent.atomic.AtomicLong writeSeq =
            new java.util.concurrent.atomic.AtomicLong();
    private long writtenSeq;
    private final Object writeLock = new Object();

    public Ranking(MineKUCasinoPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "ranking.yml");
    }

    // ------------------------------------------------------------------ 记账

    /**
     * 记一次投入。
     *
     * @param amount 真实扣掉并结算掉的注额（退款局不要调这里）
     * @return 这名玩家在这台机器上的新累计（给日志用，事后可以照着它恢复榜单）
     */
    public long add(Machine machine, UUID id, String name, long amount) {
        if (machine == null || id == null || amount <= 0) {
            return 0L;
        }
        Map<UUID, Long> map = board.computeIfAbsent(machine.name,
                k -> new java.util.concurrent.ConcurrentHashMap<>());
        // merge 是原子累加：两台机器的区域线程同时记账也不会丢
        long total = map.merge(id, amount, Long::sum);
        if (name != null && !name.isEmpty()) {
            // 榜是打开界面时现拼的，名字变化不用通知谁
            names.put(id, name);
        }
        fileDirty = true;
        return total;
    }

    /** 这台机器的前 {@code limit} 名（已按投入降序、同分按名字升序，保证界面不跳）。 */
    public List<Row> top(Machine machine, int limit) {
        if (machine == null) {
            return Collections.emptyList();
        }
        Map<UUID, Long> map = board.get(machine.name);
        if (map == null || map.isEmpty()) {
            return Collections.emptyList();
        }
        return topOf(map, names, limit);
    }

    /** 这台机器一共记了多少人（给启动日志用）。 */
    public int size(Machine machine) {
        Map<UUID, Long> map = board.get(machine.name);
        return map == null ? 0 : map.size();
    }

    public int machines() {
        return board.size();
    }

    /**
     * 取前 N 名，纯函数、不碰 Bukkit —— 可以离线单测。
     *
     * <p>维护一个长度最多 {@code limit} 的有序小数组：新值只跟末尾比一次，
     * 比不过就直接丢。玩家几百上千时也不会产生任何排序开销。</p>
     */
    static List<Row> topOf(Map<UUID, Long> spent, Map<UUID, String> names, int limit) {
        int cap = Math.max(0, Math.min(limit, MAX_SIZE));
        List<Row> out = new ArrayList<>(Math.min(cap, 16));
        if (cap == 0 || spent == null || spent.isEmpty()) {
            return out;
        }
        for (Map.Entry<UUID, Long> e : spent.entrySet()) {
            long v = e.getValue() == null ? 0L : e.getValue();
            if (v <= 0) {
                continue;
            }
            // 连当前第十名都追不上就直接丢；正好追平还得往下走 —— 同分按名字排，可能挤得进去
            if (out.size() >= cap && v < out.get(cap - 1).in) {
                continue;
            }
            String nm = names == null ? null : names.get(e.getKey());
            if (nm == null || nm.isEmpty()) {
                nm = shortId(e.getKey());
            }
            Row row = new Row(e.getKey(), nm, v);
            if (out.size() < cap) {
                out.add(row);
                bubbleUp(out, out.size() - 1);
            } else if (better(row, out.get(cap - 1))) {
                out.set(cap - 1, row);
                bubbleUp(out, cap - 1);
            }
        }
        for (int i = 0; i < out.size(); i++) {
            out.get(i).rank = i + 1;
        }
        return out;
    }

    private static void bubbleUp(List<Row> out, int i) {
        while (i > 0 && better(out.get(i), out.get(i - 1))) {
            Row tmp = out.get(i);
            out.set(i, out.get(i - 1));
            out.set(i - 1, tmp);
            i--;
        }
    }

    /** 排序规则：投入多的在前；同分按名字（忽略大小写）字典序，保证每次刷新顺序一致。 */
    private static boolean better(Row a, Row b) {
        if (a.in != b.in) {
            return a.in > b.in;
        }
        int c = a.name.compareToIgnoreCase(b.name);
        if (c != 0) {
            return c < 0;
        }
        return a.id.toString().compareTo(b.id.toString()) < 0;
    }

    private static String shortId(UUID id) {
        String s = id.toString();
        return s.substring(0, 8);
    }

    // ------------------------------------------------------------------ 落盘

    public void load() {
        board.clear();
        names.clear();
        if (!file.isFile()) {
            return;
        }
        try {
            byte[] raw = Files.readAllBytes(file.toPath());
            decodeInto(new String(raw, StandardCharsets.UTF_8), board, names);
            int rows = 0;
            for (Map<UUID, Long> m : board.values()) {
                rows += m.size();
            }
            if (rows > 0) {
                plugin.getLogger().info("排行榜已载入：" + board.size() + " 台机器 / " + rows + " 条投注记录");
            }
        } catch (IOException e) {
            plugin.getLogger().warning("读取 ranking.yml 失败（按空榜启动）：" + e.getMessage());
        } catch (RuntimeException e) {
            plugin.getLogger().warning("ranking.yml 内容异常（按空榜启动）：" + e);
        }
        normalizeAll();
    }

    /**
     * 同一台机器上同一个名字占了两行时并成一行。
     *
     * <p>本插件早期关着正版验证，玩家 UUID 是按名字算出来的（v3）；转正版后换成 Mojang 的随机 UUID（v4）。
     * 榜是按 UUID 记的，于是同一个人会带着两个身份各上一次榜 —— 榜上看着就是「一个人两个排名」。
     * 这里按名字归并，保留 v4 那条：正版验证开着（online-mode=true）时 v4 才是玩家真正登录用的 UUID。</p>
     */
    private void normalizeAll() {
        if (board.isEmpty()) {
            return;
        }
        Map<String, UUID> online = onlineMap(names);
        int moved = 0;
        for (Map<UUID, Long> map : board.values()) {
            moved += normalize(map, names, online);
        }
        if (moved > 0) {
            // 归并出来的结果必须写回磁盘，否则下次启动又按老文件还原成两份
            fileDirty = true;
            plugin.getLogger().info("榜上 " + moved + " 位玩家已统一到正版 UUID（旧离线模式的记录并入）");
        }
    }

    /**
     * 名字 → 玩家现在的身份（正版 UUID）。
     *
     * <p>只有 v4 才算：正版验证（online-mode=true）下发的是 Mojang 的随机 UUID（v4），
     * 早先离线模式按名字算出来的是 v3。正版与 Geyser 基岩端都是 v4，离线 Java 端才是 v3，
     * 所以 v3 只可能是历史残留，不能拿来当现在的身份。</p>
     *
     * <p>纯函数，可离线单测 —— 挑错这里会让整榜的人被搬到错误的 UUID 上。</p>
     */
    static Map<String, UUID> onlineMap(Map<UUID, String> names) {
        Map<String, UUID> online = new HashMap<>();
        if (names == null) {
            return online;
        }
        for (Map.Entry<UUID, String> e : names.entrySet()) {
            UUID id = e.getKey();
            String nm = e.getValue();
            if (id.version() != 4 || nm == null || nm.isEmpty()) {
                continue;
            }
            String key = nm.toLowerCase(Locale.ROOT);
            UUID prev = online.get(key);
            // 同一个名字理论上只有一个 v4；万一有两条也取固定的那条，保证每次启动结果一样
            if (prev == null || id.toString().compareTo(prev.toString()) < 0) {
                online.put(key, id);
            }
        }
        return online;
    }

    /**
     * 把一台机器上同名的多个 UUID 并成一条，返回并了几组（纯函数，可离线单测）。
     *
     * <p>不动没名字的记录：连名字都没有，就无从判断是不是同一个人，宁可留着也别乱并。</p>
     */
    static int normalize(Map<UUID, Long> map, Map<UUID, String> names, Map<String, UUID> online) {
        if (map == null || map.isEmpty() || names == null) {
            return 0;
        }
        Map<String, List<UUID>> byName = new HashMap<>();
        for (UUID id : map.keySet()) {
            String nm = names.get(id);
            if (nm == null || nm.isEmpty()) {
                continue;
            }
            byName.computeIfAbsent(nm.toLowerCase(Locale.ROOT), k -> new ArrayList<>(2)).add(id);
        }
        int groups = 0;
        for (Map.Entry<String, List<UUID>> e : byName.entrySet()) {
            List<UUID> ids = e.getValue();
            UUID target = online == null ? null : online.get(e.getKey());
            if (target == null) {
                if (ids.size() < 2) {
                    continue;
                }
                target = pick(ids, map);
            } else if (ids.size() == 1 && ids.get(0).equals(target)) {
                continue;   // 已经是正版 UUID，没什么可搬的
            }
            long sum = 0L;
            for (UUID id : ids) {
                Long v = map.remove(id);
                sum += v == null ? 0L : v;
            }
            // 正版那条若在这台机器上另有独立条目（中间改过名），也一并算进来
            Long extra = map.remove(target);
            if (extra != null) {
                sum += extra;
            }
            map.put(target, sum);
            groups++;
        }
        return groups;
    }

    /** 留哪条：优先正版 UUID（v4），其次投入多的，最后按 UUID 字典序 —— 保证每次启动挑到同一条。 */
    private static UUID pick(List<UUID> ids, Map<UUID, Long> map) {
        UUID best = null;
        for (UUID id : ids) {
            if (best == null) {
                best = id;
                continue;
            }
            boolean online = id.version() == 4;
            boolean bestOnline = best.version() == 4;
            if (online != bestOnline) {
                if (online) {
                    best = id;
                }
                continue;
            }
            long a = map.getOrDefault(id, 0L);
            long b = map.getOrDefault(best, 0L);
            if (a != b) {
                if (a > b) {
                    best = id;
                }
                continue;
            }
            if (id.toString().compareTo(best.toString()) < 0) {
                best = id;
            }
        }
        return best;
    }

    /**
     * 每 40 tick 由主类调：攒够间隔就把当前榜刷到磁盘。
     *
     * <p>拼字符串在主线程（几毫秒），真正写文件丢到异步线程 —— 磁盘卡一下也不会顶到 tick。</p>
     */
    public void tick() {
        if (!fileDirty) {
            return;
        }
        long now = System.currentTimeMillis();
        if (lastSave != 0 && now - lastSave < SAVE_GAP_MS) {
            return;
        }
        lastSave = now;
        fileDirty = false;
        writeAsync(encode(board, names));
    }

    /**
     * 整段删掉一台机器的榜（名字大小写不敏感）。
     *
     * <p>删机器（{@code /slot admin remove}）只清 machines.yml，不动这里的历史榜 ——
     * 那台桌子已经没了，榜却还留在文件里，重建同名新桌时牌子会直接把旧数据摆在上面。
     * 这个方法是给「机器已删、只剩榜单残留」收尾用的：删完立刻同步落盘，
     * 免得下一次 tick 又把内存里的旧数据写回去。</p>
     *
     * @return 删掉的人数；榜里没有这台机器返回 0
     */
    public int purge(String machineName) {
        if (machineName == null || machineName.isEmpty()) {
            return 0;
        }
        Map<UUID, Long> gone = board.remove(machineName);
        if (gone == null) {
            for (String k : board.keySet()) {
                if (k.equalsIgnoreCase(machineName)) {
                    gone = board.remove(k);
                    break;
                }
            }
        }
        if (gone == null) {
            return 0;
        }
        fileDirty = false;
        writeSync(encode(board, names));
        plugin.getLogger().info("[排行榜] 已删除机器「" + machineName + "」的榜（" + gone.size() + " 人）");
        return gone.size();
    }

    /** 榜里现有的机器名（给 tab 补全用）。 */
    public java.util.Set<String> machineNames() {
        return new java.util.HashSet<>(board.keySet());
    }

    /** 关服 / 重载：同步写一次，别留半截数据。 */
    public void saveNow() {
        if (!fileDirty) {
            return;
        }
        fileDirty = false;
        writeSync(encode(board, names));
    }

    /** 排一笔异步写。落盘时按顺序号丢弃旧号，旧快照不会盖掉新数据。 */
    private void writeAsync(String text) {
        final long seq = writeSeq.incrementAndGet();
        try {
            Sched.async(plugin, () -> write(text, seq), 0L, 0L);
        } catch (RuntimeException e) {
            // 调度器已关（关服途中）就直接写，总比丢数据好
            write(text, seq);
        }
    }

    /** 同步落盘（命令 / 关服路径）。 */
    private void writeSync(String text) {
        write(text, writeSeq.incrementAndGet());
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
                Path tmp = new File(dir, "ranking.yml.tmp").toPath();
                Files.write(tmp, text.getBytes(StandardCharsets.UTF_8));
                try {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFail) {
                    Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                writtenSeq = seq;
            } catch (IOException e) {
                plugin.getLogger().warning("保存 ranking.yml 失败：" + e.getMessage());
                fileDirty = true;
            }
        }
    }

    /**
     * 序列化成文件文本（纯函数，可离线单测）。
     *
     * <p>自己写自己读，格式故意做得极简：每台机器一行段头、每个玩家一行「uuid: 投入|名字」。
     * 机器名里的冒号转义成 %3A，避免和分隔符打架。</p>
     */
    static String encode(Map<String, Map<UUID, Long>> board, Map<UUID, String> names) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("# MineKU Casino · 每台机器的累计投入榜（KU币，插件自动维护，别手改）\n");
        sb.append("board:\n");
        List<String> keys = new ArrayList<>(board.keySet());
        Collections.sort(keys);
        for (String machine : keys) {
            Map<UUID, Long> map = board.get(machine);
            if (map == null || map.isEmpty()) {
                continue;
            }
            sb.append("  ").append(escape(machine)).append(":\n");
            // 按投入降序写，人肉翻文件时一眼能看出谁是豪客
            List<Map.Entry<UUID, Long>> entries = new ArrayList<>(map.entrySet());
            entries.sort((a, b) -> Long.compare(
                    b.getValue() == null ? 0L : b.getValue(),
                    a.getValue() == null ? 0L : a.getValue()));
            for (Map.Entry<UUID, Long> e : entries) {
                String nm = names == null ? null : names.get(e.getKey());
                if (nm == null) {
                    nm = "";
                }
                sb.append("    ").append(e.getKey()).append(": ")
                        .append(e.getValue() == null ? 0L : e.getValue())
                        .append('|').append(escape(nm)).append('\n');
            }
        }
        return sb.toString();
    }

    /** {@link #encode} 的逆过程。能容忍空行、注释行、Windows 换行。 */
    static void decodeInto(String text, Map<String, Map<UUID, Long>> board, Map<UUID, String> names) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Map<UUID, Long> cur = null;
        for (String raw : text.split("\r?\n")) {
            if (raw.isEmpty() || raw.charAt(0) == '#') {
                continue;
            }
            if (raw.startsWith("    ")) {
                if (cur == null) {
                    continue;
                }
                String body = raw.substring(4).trim();
                int c = body.indexOf(':');
                if (c <= 0) {
                    continue;
                }
                UUID id;
                try {
                    id = UUID.fromString(body.substring(0, c).trim());
                } catch (IllegalArgumentException bad) {
                    continue;
                }
                String val = body.substring(c + 1).trim();
                int bar = val.indexOf('|');
                long amount;
                String name = "";
                try {
                    amount = Long.parseLong(bar < 0 ? val : val.substring(0, bar).trim());
                } catch (NumberFormatException bad) {
                    continue;
                }
                if (bar >= 0) {
                    name = unescape(val.substring(bar + 1));
                }
                if (amount > 0) {
                    cur.merge(id, amount, Long::sum);
                }
                if (!name.isEmpty()) {
                    names.put(id, name);
                }
            } else if (raw.startsWith("  ") && raw.endsWith(":")) {
                String machine = unescape(raw.substring(2, raw.length() - 1));
                cur = board.computeIfAbsent(machine, k -> new java.util.concurrent.ConcurrentHashMap<>());
            }
        }
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("%", "%25").replace(":", "%3A");
    }

    private static String unescape(String s) {
        return s == null ? "" : s.replace("%3A", ":").replace("%25", "%");
    }
}
