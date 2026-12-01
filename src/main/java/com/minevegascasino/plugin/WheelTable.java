package com.minevegascasino.plugin;

import java.util.Random;

/**
 * 财富轮盘的 16 个扇区与赔率。
 *
 * <p>派彩 = 注 * 季度 / 4，扇区值和抽取权重均按默认规则。</p>
 */
public final class WheelTable {

    public static final int SEGMENTS = 16;
    /** 每个扇区值多少个「四分之一注」；盘面印的倍率 = 这个数 / 4。 */
    static final int[] QUARTERS = {20, 0, 2, 6, 0, 1, 4, 3, 0, 8, 2, 4, 0, 3, 6, 1};
    /** 默认各扇区抽取权重，总和为 64。 */
    static final int[] WEIGHTS = {1, 5, 2, 6, 4, 4, 2, 1, 5, 15, 2, 2, 4, 1, 6, 4};
    public static final int TOTAL_WEIGHT = 64;

    /** 结果等级，顺序与默认 Kind 一致（庆祝时长按这个下标查表）。 */
    public static final int NONE = 0;
    public static final int PARTIAL = 1;
    public static final int PUSH = 2;
    public static final int WIN = 3;
    public static final int JACKPOT = 4;

    private WheelTable() {
    }

    public static int quarters(int segment) {
        return QUARTERS[Math.floorMod(segment, SEGMENTS)];
    }

    public static int weight(int segment) {
        return WEIGHTS[Math.floorMod(segment, SEGMENTS)];
    }

    public static int kindOf(int quarters) {
        if (quarters <= 0) {
            return NONE;
        }
        if (quarters < 4) {
            return PARTIAL;
        }
        if (quarters == 4) {
            return PUSH;
        }
        if (quarters < 20) {
            return WIN;
        }
        return JACKPOT;
    }

    public static int kindOfSegment(int segment) {
        return kindOf(quarters(segment));
    }

    /** 按权重抽一个扇区。 */
    public static int roll(Random random) {
        int r = random.nextInt(TOTAL_WEIGHT);
        for (int s = 0; s < SEGMENTS; s++) {
            if (r < WEIGHTS[s]) {
                return s;
            }
            r -= WEIGHTS[s];
        }
        return SEGMENTS - 1;
    }

    /** 派彩：{@code 注 * 扇区值 / 除数}，向下取整。 */
    public static long payout(long stake, int segment, int divisor) {
        int q = quarters(segment);
        if (stake <= 0 || q <= 0) {
            return 0;
        }
        return stake * q / divisor;
    }

    /** 理论回收率。 */
    public static double rtp(int divisor) {
        long total = 0;
        for (int s = 0; s < SEGMENTS; s++) {
            total += (long) QUARTERS[s] * WEIGHTS[s];
        }
        return (double) total / (double) (divisor * TOTAL_WEIGHT);
    }

    /** 有回报（派彩 > 0）的概率。 */
    public static double hitRate() {
        int hits = 0;
        for (int s = 0; s < SEGMENTS; s++) {
            if (QUARTERS[s] > 0) {
                hits += WEIGHTS[s];
            }
        }
        return (double) hits / TOTAL_WEIGHT;
    }

    /** 派彩超过本金的概率。 */
    public static double profitRate(int divisor) {
        int wins = 0;
        for (int s = 0; s < SEGMENTS; s++) {
            if (QUARTERS[s] > divisor) {
                wins += WEIGHTS[s];
            }
        }
        return (double) wins / TOTAL_WEIGHT;
    }

    /** 显示用倍率文本，如 {@code 1.25x}。 */
    public static String multiplierText(int segment, int divisor) {
        int q = quarters(segment);
        if (q <= 0) {
            return "-";
        }
        double m = (double) q / divisor;
        String s = String.format("%.3f", m).replaceAll("0+$", "");
        if (s.endsWith(".")) {
            s = s.substring(0, s.length() - 1);
        }
        return s + "x";
    }
}
