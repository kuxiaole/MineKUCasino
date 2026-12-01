package com.minevegascasino.plugin;

/**
 * 弹珠机（Plinko）的赔率与概率核心。纯 JDK，方便离线枚举 / 蒙特卡洛。
 *
 * <p>几何与规则采用固定方案 {@code PlinkoGame}：8 行钉子、9 个口袋，
 * 球每行左右各 50% 概率 → 落进第 k 个口袋的概率是二项分布 {@code C(8,k)/256}。</p>
 *
 * <p>口袋倍率 {@code 8 / 3 / 2 / 0.5 / 0.25} 按默认规则，盘面印的数字就是实付数字。</p>
 */
public final class PlinkoTable {

    public static final int ROWS = 8;
    public static final int POCKETS = 9;
    public static final int PATHS = 1 << ROWS;

    /** 每个口袋的派彩倍数（含本金），左右对称、中心最小。 */
    public static final double[] MULT = {8.0, 3.0, 2.0, 0.5, 0.25, 0.5, 2.0, 3.0, 8.0};

    public static final int NONE = 0;
    public static final int PARTIAL = 1;
    public static final int WIN = 2;
    public static final int BIG = 3;
    public static final int JACKPOT = 4;

    private PlinkoTable() {
    }

    /** 落进第 {@code pocket} 个口袋的概率。 */
    public static double probability(int pocket) {
        if (pocket < 0 || pocket >= POCKETS) {
            return 0.0;
        }
        double c = 1.0;
        for (int i = 0; i < pocket; i++) {
            c = c * (ROWS - i) / (i + 1);
        }
        return c / PATHS;
    }

    public static int count(int pocket) {
        int c = 1;
        for (int i = 0; i < pocket; i++) {
            c = c * (ROWS - i) / (i + 1);
        }
        return c;
    }

    public static double multiplier(int pocket) {
        return MULT[Math.floorMod(pocket, POCKETS)];
    }

    /** 派彩（KU币）。一笔一球，所以直接按倍数取整。 */
    public static long payout(int bet, int pocket) {
        if (bet <= 0) {
            return 0;
        }
        return Math.round(bet * multiplier(pocket));
    }

    /** 理论回收率 Σ p·m。 */
    public static double rtp() {
        double ev = 0.0;
        for (int k = 0; k < POCKETS; k++) {
            ev += probability(k) * multiplier(k);
        }
        return ev;
    }

    /** 有派彩的概率（所有口袋都给钱，所以是 100%）。 */
    public static double hitRate() {
        double hit = 0.0;
        for (int k = 0; k < POCKETS; k++) {
            if (multiplier(k) > 0) {
                hit += probability(k);
            }
        }
        return hit;
    }

    /** 派彩高于本金的概率。 */
    public static double profitRate() {
        double p = 0.0;
        for (int k = 0; k < POCKETS; k++) {
            if (multiplier(k) > 1.0) {
                p += probability(k);
            }
        }
        return p;
    }

    /** 回本（派彩正好等于本金）的概率。 */
    public static double pushRate() {
        double p = 0.0;
        for (int k = 0; k < POCKETS; k++) {
            if (multiplier(k) == 1.0) {
                p += probability(k);
            }
        }
        return p;
    }

    public static int kindOf(int pocket) {
        double m = multiplier(pocket);
        if (m >= 5.0) {
            return JACKPOT;
        }
        if (m >= 2.5) {
            return BIG;
        }
        if (m >= 1.0) {
            return WIN;
        }
        if (m > 0.0) {
            return PARTIAL;
        }
        return NONE;
    }

    /** 口袋上印的那个数字的文本，必须和贴图一致。 */
    public static String multiplierText(int pocket) {
        double m = multiplier(pocket);
        if (m == Math.rint(m)) {
            return String.valueOf((long) m);
        }
        String s = String.format("%.2f", m);
        while (s.endsWith("0")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
