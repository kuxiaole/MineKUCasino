package com.minevegascasino.plugin;

/**
 * 轮盘赌桌的规则。纯 JDK。
 *
 * <p>37 个口袋，红 18 / 黑 18 / 绿 1（只有 0 是绿的）。<b>颜色取自转子贴图本身</b>：
 * {@link #SLOT_COLOR} 是把转子模型 37 个凹槽逐个按 UV 采样贴图读出来的底色，
 * 所以「球停在哪一格」和「按什么颜色结算」永远是同一格，不会出现看红赔黑。</p>
 *
 * <p>红黑派彩 2 倍、绿色 36 倍，含本金，与默认规则一致。</p>
 */
public final class RouletteTable {

    public static final int POCKETS = 37;
    public static final int RED = 0;
    public static final int BLACK = 1;
    public static final int GREEN = 2;

    /**
     * 转子 37 个槽位的底色，按槽位顺序（{@code R} 红 / {@code K} 黑 / {@code G} 绿）。
     * 由 {@code _probe_rotor.py} 按模型 UV 逐槽采样 {@code roulette_wheel.png} 得到，
     * 半径 7~9px 一圈采样结果完全一致。
     */
    static final String SLOT_COLOR = "RKRKRKRKRKRKRKRKRKRKRKRKRKRKGRKRKRKRK";

    /** 转子模型上第 28 个槽就是 0 号口袋（采样转子贴图得到的偏移）。 */
    static final int SLOT_OFFSET = 28;

    /** 押中红 / 黑的派彩倍数（含本金）。 */
    public static final double MULT_EVEN = 2.0;
    /** 押中 0（绿）的派彩倍数（含本金）。 */
    public static final double MULT_GREEN = 36.0;

    private RouletteTable() {
    }

    /** 某个物理槽位的底色字符（{@code R} / {@code K} / {@code G}）。 */
    public static char slotColor(int slot) {
        return SLOT_COLOR.charAt(Math.floorMod(slot, POCKETS));
    }

    /**
     * 口袋的颜色。口袋编号是内部用的，玩家看不到，所以直接让颜色跟着贴图走：
     * 口径 = 第 {@link #slotOf} 个槽在转子贴图上的底色。
     */
    public static int color(int pocket) {
        char c = slotColor(slotOf(pocket));
        return c == 'R' ? RED : (c == 'K' ? BLACK : GREEN);
    }

    /** 口袋 → 转子上的物理槽位。为了让球落在正确的颜色上，开转前就要用它。 */
    public static int slotOf(int pocket) {
        return Math.floorMod(Math.floorMod(pocket, POCKETS) + SLOT_OFFSET, POCKETS);
    }

    public static double multiplier(int color) {
        return color == GREEN ? MULT_GREEN : MULT_EVEN;
    }

    /** 某个颜色被抽中的概率。 */
    public static double probability(int color) {
        int n = 0;
        for (int p = 0; p < POCKETS; p++) {
            if (color(p) == color) {
                n++;
            }
        }
        return n / (double) POCKETS;
    }

    public static int count(int color) {
        int n = 0;
        for (int p = 0; p < POCKETS; p++) {
            if (color(p) == color) {
                n++;
            }
        }
        return n;
    }

    /** 押某个颜色的理论回收率。 */
    public static double rtp(int color) {
        return probability(color) * multiplier(color);
    }

    public static long payout(int bet, int color, int pocket) {
        if (bet <= 0 || color(pocket) != color) {
            return 0;
        }
        return Math.round(bet * multiplier(color));
    }

    public static String colorName(int color) {
        return switch (color) {
            case RED -> "红";
            case BLACK -> "黑";
            default -> "绿";
        };
    }

    public static String colorTag(int color) {
        return switch (color) {
            case RED -> "&c";
            case BLACK -> "&8";
            default -> "&a";
        };
    }

    /** 押注按钮的显示名。 */
    public static String betName(int color) {
        return switch (color) {
            case RED -> "红";
            case BLACK -> "黑";
            default -> "绿 · 0";
        };
    }

    public static String multiplierText(int color) {
        double m = multiplier(color);
        if (m == Math.rint(m)) {
            return String.valueOf((long) m);
        }
        return String.format("%.2f", m);
    }
}
