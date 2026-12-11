package com.minevegascasino.plugin;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 管理员调试：给某个玩家挂一次「下一把那台机器必中」。
 *
 * <p>只放内存，不落盘 —— 重载或重启就自动清空，避免哪次忘了关一直生效。
 * 玩家在<b>指定机器</b>上真正扣钱开局时才取用一次，取完即删；在别的机器上玩不消耗。</p>
 *
 * <p>{@code pick} 的取值：{@code >= 0} 是机型内的具体编号（老虎机符号下标 / 轮盘扇区 /
 * 弹珠口袋 / 轮盘桌颜色 / 跑道），{@code -1} = 该机型的最高档，{@code -2} = 跟着玩家押注走
 * （轮盘赌桌押的颜色、鸭子押的跑道）。</p>
 */
public final class Debug {

    public static final int MAX = -1;
    public static final int FOLLOW = -2;

    /** 一条待生效的调试。 */
    public static final class Entry {
        public final UUID id;
        public final String playerName;
        public final String machine;
        public final Machine.Kind kind;
        public final int pick;
        public final String label;

        Entry(UUID id, String playerName, String machine, Machine.Kind kind, int pick, String label) {
            this.id = id;
            this.playerName = playerName;
            this.machine = machine;
            this.kind = kind;
            this.pick = pick;
            this.label = label;
        }
    }

    private final Map<UUID, Entry> pending = new LinkedHashMap<>();

    public void put(Entry e) {
        pending.put(e.id, e);
    }

    public boolean remove(UUID id) {
        return pending.remove(id) != null;
    }

    public void clear() {
        pending.clear();
    }

    public List<Entry> all() {
        return new ArrayList<>(pending.values());
    }

    public Entry peek(UUID id) {
        return pending.get(id);
    }

    /** 该玩家在这台机器上挂着调试就取走，否则返回 null（不动别台机器的调试）。 */
    public Entry take(UUID id, Machine machine) {
        Iterator<Map.Entry<UUID, Entry>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (e.id.equals(id) && e.machine.equalsIgnoreCase(machine.name) && e.kind == machine.kind) {
                it.remove();
                return e;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 解析

    /**
     * 把管理员敲的目标解析成一条调试。
     *
     * @param raw 目标原文；空 = {@code max}
     * @throws IllegalArgumentException 目标与机器类型对不上，消息可直接回给管理员
     */
    static Entry make(UUID id, String playerName, Machine m, SlotConfig cfg, String raw) {
        String t = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) {
            t = "max";
        }
        boolean top = t.equals("max") || t.equals("最高") || t.equals("必中");
        boolean follow = t.equals("hit") || t.equals("押");

        int pick;
        String label;
        switch (m.kind) {
            case SLOT -> {
                int n = SlotMachineGame.SYMBOLS;
                int idx = top || follow ? bestTriple(cfg) : symbolIndex(cfg, t);
                if (idx < 0 || idx >= n) {
                    throw new IllegalArgumentException("转轴机的目标写 max，或 1~" + n + " 的符号编号 / 符号名");
                }
                pick = idx;
                label = "三连 · " + SlotMachineGame.symbolName(idx)
                        + " &8(" + trim(SlotMachineGame.tripleMultiplier(idx)) + "x)";
            }
            case WHEEL -> {
                int seg = top || follow ? bestWheel() : number(t, 1, WheelTable.SEGMENTS) - 1;
                pick = seg;
                label = "扇区 " + (seg + 1) + " &8(" + WheelTable.multiplierText(seg, cfg.wheelDivisor) + "x)";
            }
            case PLINKO -> {
                int pocket = top || follow ? bestPlinko() : number(t, 1, PlinkoTable.POCKETS) - 1;
                pick = pocket;
                label = "第 " + (pocket + 1) + " 格 &8(" + PlinkoTable.multiplierText(pocket) + "x)";
            }
            case ROULETTE -> {
                if (follow) {
                    pick = FOLLOW;
                    label = "落在你选择的颜色上";
                } else {
                    int color = top ? RouletteTable.GREEN : rouletteColor(t);
                    pick = color;
                    label = "落在 " + RouletteTable.colorTag(color) + RouletteTable.betName(color)
                            + " &8(" + RouletteTable.multiplierText(color) + "x)";
                }
            }
            case DERBY -> {
                if (top || follow) {
                    pick = FOLLOW;
                    label = "你选择的那条道夺冠 &8(" + cfg.derbyChampion / 100.0 + "x)";
                } else {
                    int lane = number(t, 1, RacePlan.LANES) - 1;
                    pick = lane;
                    label = "第 " + (lane + 1) + " 道夺冠";
                }
            }
            case BLACKJACK -> {
                pick = MAX;
                label = "天生 21 点 &8(" + BlackjackTable.MULT_NATURAL + "x)";
            }
            default -> throw new IllegalArgumentException("这台机器还不支持调试指定");
        }
        return new Entry(id, playerName, m.name, m.kind, pick, label);
    }

    /** 有明确编号、可以直接落地的调试（轮盘 / 跑道的 MAX 其实等于 FOLLOW）。 */
    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int number(String t, int lo, int hi) {
        int n;
        try {
            n = Integer.parseInt(t);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("目标要写 max，或 " + lo + "~" + hi + " 的编号");
        }
        if (n < lo || n > hi) {
            throw new IllegalArgumentException("编号要在 " + lo + "~" + hi + " 之间");
        }
        return n;
    }

    /** 老虎机符号：1 起编号，或符号 id / 名字的一部分。 */
    private static int symbolIndex(SlotConfig cfg, String t) {
        int n;
        try {
            n = Integer.parseInt(t);
        } catch (NumberFormatException e) {
            String[] ids = {"seven", "diamond", "bar", "bell", "lemon", "cherry"};
            String[] names = {"7", "钻石", "bar", "铃铛", "柠檬", "樱桃"};
            for (int i = 0; i < ids.length; i++) {
                if (ids[i].equalsIgnoreCase(t) || names[i].toLowerCase(Locale.ROOT).contains(t)
                        || (i == SlotMachineGame.SEVEN && "seven".contains(t))) {
                    return i;
                }
            }
            return -1;
        }
        return n - 1;
    }

    private static int rouletteColor(String t) {
        return switch (t) {
            case "红", "red", "1" -> RouletteTable.RED;
            case "黑", "black", "2" -> RouletteTable.BLACK;
            case "绿", "green", "0", "3" -> RouletteTable.GREEN;
            default -> throw new IllegalArgumentException("色彩转盘的目标写 max / hit，或 红(1) 黑(2) 绿(3)");
        };
    }

    /** 三连赔率最高的符号。 */
    private static int bestTriple(SlotConfig cfg) {
        return SlotMachineGame.SEVEN;
    }

    /** 扇区值（四分之一注）最大的那一格。 */
    private static int bestWheel() {
        int at = 0;
        int best = -1;
        for (int s = 0; s < WheelTable.SEGMENTS; s++) {
            if (WheelTable.quarters(s) > best) {
                best = WheelTable.quarters(s);
                at = s;
            }
        }
        return at;
    }

    /** 倍数最高的口袋。 */
    private static int bestPlinko() {
        int at = 0;
        double best = -1.0;
        for (int k = 0; k < PlinkoTable.POCKETS; k++) {
            if (PlinkoTable.multiplier(k) > best) {
                best = PlinkoTable.multiplier(k);
                at = k;
            }
        }
        return at;
    }

    // ------------------------------------------------------------------ 落地

    /** 老虎机三轴落点。 */
    public static SlotMachineGame.Spin slotResult(Entry e) {
        int symbol = clamp(e.pick, 0, SlotMachineGame.SYMBOLS - 1);
        return SlotMachineGame.forcedTriple(symbol);
    }

    /** 财富轮盘扇区；{@code -1} = 不强指定。 */
    public static int wheelSegment(Entry e) {
        return e == null ? -1 : clamp(e.pick, 0, WheelTable.SEGMENTS - 1);
    }

    /** 弹珠口袋；{@code -1} = 不强指定。 */
    public static int plinkoPocket(Entry e) {
        return e == null ? -1 : clamp(e.pick, 0, PlinkoTable.POCKETS - 1);
    }

    /** 轮盘落袋；{@code -1} = 不强指定。{@code FOLLOW} 时落在玩家押的颜色上。 */
    public static int roulettePocket(Entry e, int playerColor) {
        if (e == null) {
            return -1;
        }
        int color = e.pick == FOLLOW ? playerColor : clamp(e.pick, 0, 2);
        for (int p = 0; p < RouletteTable.POCKETS; p++) {
            if (RouletteTable.color(p) == color) {
                return p;
            }
        }
        return -1;
    }

    /** 赛跑冠军道次；{@code -1} = 不强指定。 */
    public static int derbyWinner(Entry e, int playerLane) {
        if (e == null) {
            return -1;
        }
        return e.pick == FOLLOW ? playerLane : clamp(e.pick, 0, RacePlan.LANES - 1);
    }

    /** 21 点是否要发天生 21。 */
    public static boolean blackjackNatural(Entry e) {
        return e != null;
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
