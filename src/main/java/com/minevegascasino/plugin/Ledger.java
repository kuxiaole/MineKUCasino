package com.minevegascasino.plugin;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 消费流水：一局一行，按天分文件，落盘在 {@code plugins/MineKUCasino/ledger/2026-11-23.csv}。
 *
 * <p>以前这些行是往控制台打的，服务器日志按天压缩、过几天就被轮转掉，查账或者重算榜都没法回溯。
 * 流水独立成文件以后：单局可查、跨天可查、谁也覆盖不了。</p>
 *
 * <p>写盘原则：<b>主线程只入队，不碰磁盘</b>。一局结算时把一行丢进队列就返回，
 * 后台线程每半秒把攒下的行写进文件并 flush。</p>
 *
 * <p>为什么不「每行都 flush」：那是在玩家结算的同一个 tick 里做一次 open/write/flush 系统调用，
 * 盘一慢（机械盘、共享存储、备份正在跑）就直接顶到 tick 上。赌场本来就是多人同时结算，
 * 这个代价会被放大成「一开摇就掉帧」。</p>
 *
 * <p>代价是崩溃时最多丢半个队列（几十行、不到一秒），玩家资产不受影响 ——
 * 钱是在 Vault 里扣的，流水只是账本；而账本丢一秒，远好过让整个服务器卡一下。</p>
 */
public final class Ledger {

    /** 表头 —— 改列顺序会让老文件对新解析器失效，别动。 */
    static final String HEADER = "时间,类型,玩家,UUID,机器,投入,派出,积分,备注";

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    /** 兜底判断文件名是不是我们写的流水：2026-11-23.csv */
    private static final Pattern DAY_FILE = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})\\.csv$");

    private final MineKUCasinoPlugin plugin;
    private final File dir;

    /** 当前打开的是哪一天的文件（yyyy-MM-dd），null 表示还没打开。 */
    private String openDay;
    private Writer out;
    private boolean broken;

    /** 待写队列：主线程 offer，后台线程 poll。无锁队列，写入端不会阻塞 tick。 */
    private final Queue<String> queue = new ConcurrentLinkedQueue<>();
    /** 文件和流的读写互斥（后台刷盘 vs 关服同步收尾）。 */
    private final Object io = new Object();
    /** 后台刷盘任务；null 表示没开（关闭 or 启动失败）。 */
    private Sched.Handle flusher;
    /** 一次刷盘最多写多少行，防止积压时一个 tick 里写太久。 */
    private static final int DRAIN_MAX = 2000;
    /** 开关缓存：结算路径上不该每次去翻配置对象。 */
    private volatile boolean enabled = true;

    Ledger(MineKUCasinoPlugin plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "ledger");
    }

    /** 测试用：只认目录，不依赖插件实例（离线 JVM 里没有 Bukkit）。 */
    Ledger(File dir) {
        this.plugin = null;
        this.dir = dir;
    }

    // ------------------------------------------------------------------ 生命周期

    /** 启动：建目录、清过期文件、先不打开（第一行再开，省一个空文件）。 */
    void start() {
        SlotConfig cfg = plugin.cfg();
        enabled = cfg.ledgerEnabled;
        if (!cfg.ledgerEnabled) {
            plugin.getLogger().info("消费流水已关闭（config.yml 的 ledger.enabled=false）");
            return;
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            broken = true;
            plugin.getLogger().warning("建不出流水目录 " + dir.getAbsolutePath() + "，本次运行的流水只在控制台可见");
            return;
        }
        int removed = purgeOld(cfg.ledgerKeepDays);
        ensureFlusher();

        plugin.getLogger().info("消费流水写入 " + dir.getAbsolutePath()
                + "（按天一个 csv，保留 " + cfg.ledgerKeepDays + " 天"
                + (removed > 0 ? "，本次清掉 " + removed + " 个过期文件" : "") + "）");
    }

    /** 后台每 10 tick（0.5 秒）刷一次：玩家结算只入队，磁盘慢也顶不到 tick 上。 */
    private void ensureFlusher() {
        if (flusher != null || plugin == null) {
            return;
        }
        try {
            flusher = Sched.async(plugin, this::drain, 10L, 10L);
        } catch (RuntimeException e) {
            // 调度器不可用（关服途中）就先不刷，close() 会同步兜底
            flusher = null;
        }
    }

    /**
     * 配置热重载后同步开关。
     *
     * <p>开关被缓存在字段里（结算路径上不该每次去翻配置），所以 reload 必须显式同步一次；
     * 从「关」改回「开」时也要把后台刷盘任务补上，否则新行只会堆在队列里没人写。</p>
     */
    void applyConfig(SlotConfig cfg) {
        if (cfg == null) {
            return;
        }
        enabled = cfg.ledgerEnabled;
        if (enabled) {
            ensureFlusher();
        }
    }

    /**
     * 关服 / 重载：先把队列里剩的行同步写完，再关流。
     *
     * <p>关服时队列里可能有最后几局 —— 异步任务早就被调度器掐了，这里必须自己兜底写完，
     * 否则「最后一把的记录没了」。关服慢几十毫秒无所谓。</p>
     */
    void close() {
        if (flusher != null) {
            Sched.cancel(flusher);
            flusher = null;
        }
        // 关服时调度器可能已经停了，直接同步刷，不依赖后台任务
        drain();
        synchronized (io) {
            closeStream();
        }
    }

    /** 测试用：直接开关流水，跳过 start()（那里要读配置、要调度器）。 */
    void setEnabled(boolean on) {
        this.enabled = on;
    }

    private void warn(String msg) {
        if (plugin != null) {
            plugin.getLogger().warning(msg);
        } else {
            System.err.println("[ledger] " + msg);
        }
    }

    /**
     * 删掉超过保留天数的流水文件。
     *
     * <p>只认 {@code yyyy-MM-dd.csv} 这个命名，别的东西一律不碰 —— 运维往这个目录放个说明文件
     * 不该被顺手删掉。</p>
     */
    /**
     * 从流水里整段删掉指定机器的记录 —— 只在「机器已经拆了、这部分账也单独清算过」时用。
     *
     * <p>三件事必须一起做，否则会把新账写丢：先在 {@code io} 锁里关流（旧句柄指着老文件，
     * 换掉文件后它会继续往已经没人认领的 inode 里写）；再逐文件「读 → 过滤 → 写临时文件 →
     * 原子替换」；最后把 {@code openDay} 清空，让下一次 {@link #writeLine} 按新文件自己重开流。</p>
     *
     * <p>这是同步操作，主线程上跑几十毫秒（按当前 1.2MB 的当日文件算）。流水再涨两个数量级
     * 就得改成流式读写，别一直 readAllLines。</p>
     *
     * @param machineNames 机器名，完全一致才算（区分大小写）
     * @return 删掉的行数
     */
    int purgeMachines(Collection<String> machineNames) {
        if (machineNames == null || machineNames.isEmpty()) {
            return 0;
        }
        Set<String> want = new HashSet<>(machineNames);
        int removed = 0;
        synchronized (io) {
            closeStream();
            File[] all = dir.listFiles();
            if (all == null) {
                return 0;
            }
            Arrays.sort(all, Comparator.comparing(File::getName));
            for (File f : all) {
                if (!f.isFile() || !DAY_FILE.matcher(f.getName()).matches()) {
                    continue;
                }
                List<String> keep = new ArrayList<>();
                int cut = 0;
                try {
                    List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        // 第 0 行是表头；空行也留着，别把文件搓变形
                        if (i == 0 || line.isEmpty()) {
                            keep.add(line);
                            continue;
                        }
                        List<String> cols = Stats.split(line);
                        if (cols.size() >= 5 && want.contains(cols.get(4).trim())) {
                            cut++;
                        } else {
                            keep.add(line);
                        }
                    }
                } catch (IOException e) {
                    warn("读取流水 " + f.getName() + " 失败，跳过：" + e.getMessage());
                    continue;
                }
                if (cut == 0) {
                    continue;
                }
                try {
                    Path tmp = new File(f.getParentFile(), f.getName() + ".tmp").toPath();
                    Files.write(tmp, (String.join("\n", keep) + "\n").getBytes(StandardCharsets.UTF_8));
                    try {
                        Files.move(tmp, f.toPath(), StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException atomicFail) {
                        Files.move(tmp, f.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    }
                    removed += cut;
                } catch (IOException e) {
                    warn("重写流水 " + f.getName() + " 失败：" + e.getMessage());
                }
            }
            // 流的句柄已经被换掉，明确标注「还没打开」，下一行会按新文件重开
            openDay = null;
        }
        return removed;
    }

    /** 删掉保留期以外的老流水文件。 */
    int purgeOld(int keepDays) {
        if (keepDays <= 0) {
            return 0;
        }
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            return 0;
        }
        LocalDate cutoff = LocalDate.now().minusDays(keepDays);
        int removed = 0;
        // 顺手按名字排一下，删的顺序稳定，日志好对
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            if (!f.isFile()) {
                continue;
            }
            Matcher m = DAY_FILE.matcher(f.getName());
            if (!m.matches()) {
                continue;
            }
            LocalDate day;
            try {
                day = LocalDate.parse(m.group(1));
            } catch (RuntimeException e) {
                continue;
            }
            if (day.isBefore(cutoff) && f.delete()) {
                removed++;
            }
        }
        return removed;
    }

    // ------------------------------------------------------------------ 记账

    /**
     * 一局结算。
     *
     * @param bet  真正扣掉的注额
     * @param pay  实际派出（没中就是 0）
     * @param note 附加说明（结果、倍率之类），可为 null
     */
    public void bet(UUID id, String name, Machine machine, long bet, long pay, long points, String note) {
        if (machine == null) {
            return;
        }
        enqueue(row(LocalDateTime.now(), "BET", name, id, machine.name, bet, pay, points, note));
    }

    /** 积分变动：兑换是负数，管理员发放是正数。 */
    public void point(UUID id, String name, long delta, String note) {
        enqueue(row(LocalDateTime.now(), "POINT", name, id, "", 0L, 0L, delta, note));
    }

    /** 机器被删/改名这类事件，留个记号方便日后对账。 */
    public void event(UUID id, String name, String machine, String note) {
        enqueue(row(LocalDateTime.now(), "EVENT", name, id, machine, 0L, 0L, 0L, note));
    }

    /**
     * 主线程唯一要做的事：把一行塞进无锁队列就返回。
     *
     * <p>不打开文件、不判断日期、不碰磁盘 —— 结算路径上多一个系统调用，就等于把磁盘的延迟
     * 直接转嫁给 tick。</p>
     */
    void enqueue(String line) {
        if (broken || line == null || !enabled) {
            return;
        }
        queue.offer(line);
    }

    /**
     * 后台刷盘：把队列里的行写进当天的文件，写完 flush 一次。
     *
     * <p>每 0.5 秒一次，队列空就直接返回（不产生空 flush）。积压时一次最多写 {@link #DRAIN_MAX} 行，
     * 剩下的留给下一轮，避免某一轮写太久。</p>
     */
    void drain() {
        synchronized (io) {
            int n = 0;
            String line;
            while (n < DRAIN_MAX && (line = queue.poll()) != null) {
                writeLine(line);
                n++;
            }
            if (n > 0) {
                flushStream();
            }
        }
    }

    /** 写一行（不 flush）。日期从行首时间取，跨天不会写错文件。 */
    private void writeLine(String line) {
        String day = line.length() >= 10 ? line.substring(0, 10) : LocalDate.now().format(DAY);
        if (!day.equals(openDay)) {
            closeStream();
            open(day);
            if (out == null) {
                return;
            }
        }
        try {
            out.write(line);
            out.write('\n');
        } catch (IOException e) {
            warn("写流水失败（" + e.getMessage() + "）：" + line);
            broken = true;
            closeStream();
        }
    }

    private void flushStream() {
        if (out == null) {
            return;
        }
        try {
            out.flush();
        } catch (IOException e) {
            warn("刷新流水失败：" + e.getMessage());
            broken = true;
            closeStream();
        }
    }

    /** 只关流，不碰队列（换天与关服收尾共用）。 */
    private void closeStream() {
        if (out == null) {
            return;
        }
        try {
            out.flush();
            out.close();
        } catch (IOException e) {
            warn("关闭流水文件失败：" + e.getMessage());
        } finally {
            out = null;
            openDay = null;
        }
    }

    /** 打开某一天的文件（新的带表头）。 */
    private void open(String day) {
        File file = new File(dir, day + ".csv");
        boolean fresh = !file.isFile() || file.length() == 0;
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("建不出目录 " + dir.getAbsolutePath());
            }
            out = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(file, true), StandardCharsets.UTF_8), 16384);
            if (fresh) {
                out.write(HEADER);
                out.write('\n');
                out.flush();
            }
            openDay = day;
        } catch (IOException e) {
            warn("打不开流水文件 " + file.getName() + "：" + e.getMessage());
            out = null;
            openDay = null;
        }
    }

    // ------------------------------------------------------------------ 纯函数（可离线单测）

    /** 一行 CSV。列顺序与 {@link #HEADER} 严格对应。 */
    static String row(LocalDateTime at, String kind, String player, UUID id,
                      String machine, long bet, long pay, long points, String note) {
        return String.join(",",
                at.format(STAMP),
                kind == null ? "" : kind,
                csv(player),
                String.valueOf(id),
                csv(machine),
                String.valueOf(bet),
                String.valueOf(pay),
                points > 0 ? "+" + points : String.valueOf(points),
                csv(note));
    }

    /**
     * CSV 字段转义：含逗号、引号或换行就整体加双引号，内部的引号翻倍。
     *
     * <p>玩家名只有 {@code [A-Za-z0-9_]}，本来不用转义；但备注里会写「三轴同花 · 紫晶」这类中文，
     * 也保不齐哪天有人往备注里塞逗号 —— 转义做对了，Excel 打开才不会被拆列。</p>
     */
    static String csv(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        boolean needQuote = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == ',' || ch == '"' || ch == '\n' || ch == '\r') {
                needQuote = true;
                break;
            }
        }
        if (!needQuote) {
            return s;
        }
        return '"' + s.replace("\"", "\"\"") + '"';
    }
}
