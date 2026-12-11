package com.minevegascasino.plugin;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 账目汇总：两条口径，各管各的。
 *
 * <ul>
 *   <li><b>机器累计</b>（内存里的 {@link Machine#moneyIn} / {@link Machine#moneyOut}）——
 *       跨重启、和 {@code /slot rate} 同一份，机器被删掉就跟着没了。</li>
 *   <li><b>消费流水</b>（{@code ledger/yyyy-MM-dd.csv}）—— 逐局可查、机器删了也还在，
 *       但只从流水功能上线那天开始有。</li>
 * </ul>
 *
 * <p>所以「全服总账」走机器累计（历史最长），「今日 / 某个人」走流水（能按天、按人切）。
 * 混着用会让两个数字互相打架，这里刻意分开。</p>
 */
public final class Stats {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern DAY_FILE = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})\\.csv$");

    private Stats() {
    }

    /** 一段区间（或一群人）的收支汇总。金额单位都是KU币。 */
    public static final class Totals {
        public long bet;
        public long pay;
        public long rounds;
        /** 单局最大净赚（正数，没有就是 0）。 */
        public long bestGain;
        /** 单局最大净亏（正数，没有就是 0）。 */
        public long worstLoss;
        /** 派发金额没留下的历史局数（老日志只看得到投注）。 */
        public long missingRounds;

        void add(long b, long p) {
            add(b, p, false);
        }

        void add(long b, long p, boolean missing) {
            bet += b;
            pay += p;
            rounds++;
            if (missing) {
                missingRounds++;
                // 派出不可知，别拿它去评「最惨一局」
                return;
            }
            long d = p - b;
            if (d > bestGain) {
                bestGain = d;
            }
            if (-d > worstLoss) {
                worstLoss = -d;
            }
        }

        void merge(Totals o) {
            bet += o.bet;
            pay += o.pay;
            rounds += o.rounds;
            missingRounds += o.missingRounds;
            bestGain = Math.max(bestGain, o.bestGain);
            worstLoss = Math.max(worstLoss, o.worstLoss);
        }

        /** 玩家视角净额：正数 = 玩家赚了，负数 = 玩家亏了（庄家反过来）。 */
        public long net() {
            return pay - bet;
        }

        /** 返奖率 = 派出 ÷ 投入。没投入时按 0 处理，别除出 NaN。 */
        public double rtp() {
            return bet <= 0 ? 0.0 : (double) pay / bet;
        }

        public boolean empty() {
            return rounds == 0 && bet == 0 && pay == 0;
        }
    }

    // ------------------------------------------------------------------ 机器累计

    /** 把所有机器的累计金额加起来。纯内存，不开文件。 */
    public static Totals machines(Iterable<Machine> all) {
        Totals t = new Totals();
        if (all == null) {
            return t;
        }
        for (Machine m : all) {
            if (m == null) {
                continue;
            }
            long bet = Math.round(m.moneyIn);
            long pay = Math.round(m.moneyOut);
            t.bet += bet;
            t.pay += pay;
            t.rounds += m.spins;
        }
        return t;
    }

    /** 只统计某一类机器。 */
    public static Totals machines(Iterable<Machine> all, Machine.Kind kind) {
        Totals t = new Totals();
        if (all == null) {
            return t;
        }
        for (Machine m : all) {
            if (m == null || m.kind != kind) {
                continue;
            }
            t.bet += Math.round(m.moneyIn);
            t.pay += Math.round(m.moneyOut);
            t.rounds += m.spins;
        }
        return t;
    }

    // ------------------------------------------------------------------ 流水

    /**
     * 扫流水。
     *
     * @param dir  流水目录（不存在就返回空，不报错）
     * @param from 起始日（含），null 表示不限
     * @param to   结束日（含），null 表示不限
     * @param id   只统计这个 UUID，null 表示所有人
     * @param name 名字兜底：老记录里可能有离线 UUID 和正版 UUID 混着，单靠 UUID 会漏
     */
    public static Totals scan(File dir, LocalDate from, LocalDate to, UUID id, String name) {
        return scan(dir, from, to, id, name, null);
    }

    /**
     * 同上，额外跳过 {@code ignore} 里的机器名。
     *
     * <p>拆掉的机器（账已经单独清过）不该再进全服总账，但流水文件是审计底稿、插件绝不改写，
     * 所以只能在读的时候按机器名跳过。名单为空 / null 就是全算。</p>
     */
    public static Totals scan(File dir, LocalDate from, LocalDate to, UUID id, String name,
                              Set<String> ignore) {
        Totals t = new Totals();
        for (File f : files(dir, from, to)) {
            t.merge(scanFile(f, id, name, ignore));
        }
        return t;
    }

    /** 读单个文件。读不了一半就跳过，绝不因为一行坏数据让整个统计失败。 */
    static Totals scanFile(File file, UUID id, String name) {
        return scanFile(file, id, name, null);
    }

    static Totals scanFile(File file, UUID id, String name, Set<String> ignore) {
        Totals t = new Totals();
        if (file == null || !file.isFile()) {
            return t;
        }
        try (BufferedReader in = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            String line;
            boolean header = true;
            while ((line = in.readLine()) != null) {
                if (header) {
                    header = false;
                    continue;
                }
                long[] pair = bet(line, id, name, ignore);
                if (pair != null) {
                    t.add(pair[0], pair[1], pair[2] != 0);
                }
            }
        } catch (IOException e) {
            // 文件被占用 / 权限不足：这一天的账读不到，别的照旧算
            return t;
        }
        return t;
    }

    /**
     * 按机器类型汇总全部流水。
     *
     * <p>流水里的机器名换过好几轮（一号机 / 老虎 / 老虎机3 …），
     * 所以不能按名字直接分组，得先认回六种类型，同一类合成一份。</p>
     */
    public static Map<Machine.Kind, Totals> byKind(File dir) {
        return byKind(dir, null);
    }

    public static Map<Machine.Kind, Totals> byKind(File dir, Set<String> ignore) {
        Map<Machine.Kind, Totals> out = new EnumMap<>(Machine.Kind.class);
        for (File f : files(dir, null, null)) {
            if (f == null || !f.isFile()) {
                continue;
            }
            try (BufferedReader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
                String line;
                boolean header = true;
                while ((line = in.readLine()) != null) {
                    if (header) {
                        header = false;
                        continue;
                    }
                    long[] pair = bet(line, null, null, ignore);
                    if (pair == null) {
                        continue;
                    }
                    List<String> cols = split(line);
                    Machine.Kind kind = kindOf(cols.get(4));
                    if (kind == null) {
                        continue;
                    }
                    out.computeIfAbsent(kind, k -> new Totals()).add(pair[0], pair[1], pair[2] != 0);
                }
            } catch (IOException e) {
                // 这一天的账读不到就跳过，别的照旧算
            }
        }
        return out;
    }

    /**
     * 按玩家汇总流水，用于一次性初始化外部称号联动的历史净输赢。
     * 只返回能解析出 UUID 的 BET 行；名字取该玩家最后一条流水里的名字。
     */
    public static Map<UUID, PlayerTotals> byPlayer(File dir) {
        return byPlayer(dir, null);
    }

    /**
     * As above, but only includes entries written before {@code before}; this allows startup
     * history loading to run beside live settlements without counting a new round twice.
     */
    public static Map<UUID, PlayerTotals> byPlayer(File dir, LocalDateTime before) {
        Map<UUID, PlayerTotals> out = new HashMap<>();
        String beforeStamp = before == null ? null : before.format(STAMP);
        for (File f : files(dir, null, null)) {
            if (f == null || !f.isFile()) {
                continue;
            }
            try (BufferedReader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
                String line;
                boolean header = true;
                while ((line = in.readLine()) != null) {
                    if (header) {
                        header = false;
                        continue;
                    }
                    List<String> cols = split(line);
                    long[] pair = bet(line, null, null, null);
                    if (pair == null || cols.size() < 7) {
                        continue;
                    }
                    if (beforeStamp != null && !cols.get(0).trim().isEmpty()
                            && cols.get(0).trim().compareTo(beforeStamp) >= 0) {
                        continue;
                    }
                    UUID id;
                    try {
                        id = UUID.fromString(cols.get(3).trim());
                    } catch (IllegalArgumentException e) {
                        continue;
                    }
                    String name = cols.get(2).trim();
                    PlayerTotals old = out.get(id);
                    long bet = old == null ? pair[0] : safeAdd(old.bet(), pair[0]);
                    long pay = old == null ? pair[1] : safeAdd(old.pay(), pair[1]);
                    out.put(id, new PlayerTotals(id, name, bet, pay));
                }
            } catch (IOException ignored) {
                // 单天文件读不了就跳过，其余日期仍可用于初始化。
            }
        }
        return out;
    }

    private static long safeAdd(long a, long b) {
        if (b > 0 && a > Long.MAX_VALUE - b) {
            return Long.MAX_VALUE;
        }
        if (b < 0 && a < Long.MIN_VALUE - b) {
            return Long.MIN_VALUE;
        }
        return a + b;
    }

    /** 按玩家汇总的投入、派出和名字快照。 */
    public record PlayerTotals(UUID id, String name, long bet, long pay) {
        public long net() {
            return pay - bet;
        }
    }

    /** 机器显示名 → 机器类型；认不出来返回 null。 */
    static Machine.Kind kindOf(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        // 新显示名也要与旧流水兼容；先识别色彩转盘，避免被通用「转盘」归入 wheel。
        if (name.contains("色彩转盘")) {
            return Machine.Kind.ROULETTE;
        }
        if (name.contains("财富轮盘") || name.contains("幸运转盘")
                || name.contains("命运之轮") || name.contains("转盘")) {
            return Machine.Kind.WHEEL;
        }
        if (name.contains("扑克") || name.contains("德州")) {
            return Machine.Kind.POKER;
        }
        if (name.contains("轮盘")) {
            return Machine.Kind.ROULETTE;
        }
        if (name.contains("老虎") || name.contains("转轴机") || name.contains("一号机")) {
            return Machine.Kind.SLOT;
        }
        if (name.contains("弹珠")) {
            return Machine.Kind.PLINKO;
        }
        if (name.contains("鸭")) {
            return Machine.Kind.DERBY;
        }
        if (name.contains("点") || name.contains("21")) {
            return Machine.Kind.BLACKJACK;
        }
        return null;
    }

    /** 目录里按日期范围挑出流水文件，名字不合规的一律不碰。 */    static List<File> files(File dir, LocalDate from, LocalDate to) {
        List<File> out = new ArrayList<>();
        File[] all = dir == null ? null : dir.listFiles();
        if (all == null) {
            return out;
        }
        for (File f : all) {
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
            if (from != null && day.isBefore(from)) {
                continue;
            }
            if (to != null && day.isAfter(to)) {
                continue;
            }
            out.add(f);
        }
        out.sort(Comparator.comparing(File::getName));
        return out;
    }

    /** 流水最早的哪一天（用来告诉玩家「统计自哪天」），没有就 null。 */
    public static LocalDate firstDay(File dir) {
        List<File> list = files(dir, null, null);
        if (list.isEmpty()) {
            return null;
        }
        Matcher m = DAY_FILE.matcher(list.get(0).getName());
        return m.matches() ? LocalDate.parse(m.group(1)) : null;
    }

    /** 一共记了多少天。 */
    public static int days(File dir) {
        return files(dir, null, null).size();
    }

    // ------------------------------------------------------------------ 纯函数

    /**
     * 从一行 CSV 里取投入和派出（第三位标记「派出缺失」）；不是下注行或这行不是目标玩家，返回 null。
     *
     * <p>只看 {@code BET} 类型：{@code POINT} 是积分兑换、{@code EVENT} 是删机改名，
     * 都不该混进赌场收支。</p>
     */
    static long[] bet(String line, UUID id, String name) {
        return bet(line, id, name, null);
    }

    static long[] bet(String line, UUID id, String name, Set<String> ignore) {
        if (line == null || line.isEmpty()) {
            return null;
        }
        List<String> cols = split(line);
        if (cols.size() < 7 || !"BET".equals(cols.get(1))) {
            return null;
        }
        if (skipMachine(cols, ignore)) {
            return null;
        }
        if (!matches(cols, id, name)) {
            return null;
        }
        try {
            long b = Long.parseLong(cols.get(5).trim());
            long p = Long.parseLong(cols.get(6).trim());
            if (b < 0 || p < 0) {
                return null;
            }
            // 历史补录里只找回投入的局，派出当时没留记录
            boolean missing = cols.size() > 8 && cols.get(8).contains("派发未记录");
            return new long[]{b, p, missing ? 1 : 0};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean matches(List<String> cols, UUID id, String name) {
        if (id == null && (name == null || name.isEmpty())) {
            return true;
        }
        String rowId = cols.get(3).trim();
        if (id != null && id.toString().equalsIgnoreCase(rowId)) {
            return true;
        }
        // UUID 对不上时按名字兜底：回填数据与线上正版 UUID 混用过，只认 UUID 会漏账
        String rowName = cols.get(2).trim();
        return name != null && !name.isEmpty() && name.equalsIgnoreCase(rowName);
    }

    /**
     * CSV 拆列，支持双引号包裹与引号翻倍。
     *
     * <p>备注列会写「三轴同花 · 紫晶」这种中文，也会有人写逗号；规规矩矩按 Excel 的规则解，
     * 才能和 {@link Ledger#csv(String)} 的转义对上。</p>
     */
    /** 这行流水所属的机器是不是被排除在统计之外（拆掉的机器，账已单独清算）。 */
    static boolean skipMachine(List<String> cols, Set<String> ignore) {
        if (ignore == null || ignore.isEmpty() || cols == null || cols.size() < 5) {
            return false;
        }
        String m = cols.get(4);
        return m != null && ignore.contains(m.trim());
    }

    static List<String> split(String line) {
        List<String> out = new ArrayList<>(9);
        StringBuilder cur = new StringBuilder();
        boolean quote = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (quote) {
                if (ch == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        quote = false;
                    }
                } else {
                    cur.append(ch);
                }
            } else if (ch == '"') {
                quote = true;
            } else if (ch == ',') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        out.add(cur.toString());
        return out;
    }

    /** 日期 → 流水文件名，测试里也用得上。 */
    static String fileName(LocalDate day) {
        return day.format(DAY) + ".csv";
    }
}
