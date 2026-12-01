package com.minevegascasino.plugin;

/**
 * 弹珠机的几何与下落时间轴。纯数学，不依赖 Bukkit。
 *
 * <p>坐标是「板坐标」：x 0..48 从左到右，y 0..48 从下到上，球在 z=12 的平面上。
 * 钉子与口袋的位置采用固定布局 {@code PlinkoGame}：
 * 第 r 行有 r+3 颗钉，x 间距 4px，行距 3px；9 个口袋间距 4px。</p>
 *
 * <p>球的路由由 8 位 {@code path} 决定：第 r 位是 1 表示在第 r 行被弹向右边。
 * 落袋索引 = 路数 = {@code bitCount(path)}，概率自然是二项分布。</p>
 */
public final class PlinkoPlan {

    public static final int ROWS = 8;
    public static final double CENTRE_X = 24.0;
    public static final double CHUTE_Y = 38.5;
    public static final double ROW0_Y = 36.5;
    public static final double ROW_PITCH = 3.0;
    public static final double PIN_PITCH = 4.0;
    public static final double POCKET_LEFT = 8.0;
    public static final double POCKET_Y = 12.6;
    public static final double BALL_Z = 12.0;

    /** 段时长：出球口 → 第一行 5 tick，之后每行 6 tick，落袋 8 tick。 */
    static final int ENTRY = 5;
    static final int PER_ROW = 6;
    static final int TAIL = 8;
    /** 落袋后停顿才揭晓，再停一会儿才收球。 */
    public static final int RESULT_DELAY = 6;
    public static final int HOLD = 30;

    public static final int POINTS = ROWS + 2;          // 10 个点 = 9 段
    private static final double[] PX = new double[POINTS];
    private static final double[] PY = new double[POINTS];

    private final int path;
    private final int pocket;
    private final int landTick;
    private final int resultTick;
    private final int endTick;

    public PlinkoPlan(long seed) {
        this(seed, -1);
    }

    /**
     * @param forcePocket 调试用：指定落袋下标（0..8），{@code < 0} 表示按 seed 随机
     */
    public PlinkoPlan(long seed, int forcePocket) {
        Rng rng = new Rng(seed);
        if (forcePocket >= 0 && forcePocket < PlinkoTable.POCKETS) {
            // 落袋索引 = path 的二进制位数，所以 1 的个数就是落点
            this.path = forcePocket == 0 ? 0 : (1 << forcePocket) - 1;
            this.pocket = forcePocket;
        } else {
            this.path = rng.below(PlinkoTable.PATHS);
            this.pocket = Math.min(Integer.bitCount(this.path), PlinkoTable.POCKETS - 1);
        }
        this.landTick = ENTRY + 7 * PER_ROW + TAIL;
        this.resultTick = landTick + RESULT_DELAY;
        this.endTick = resultTick + HOLD;
    }

    public int path() {
        return path;
    }

    public int pocket() {
        return pocket;
    }

    /** 第 r 行被弹向右边？ */
    public boolean right(int row) {
        return (path >> row & 1) != 0;
    }

    public int landTick() {
        return landTick;
    }

    public int resultTick() {
        return resultTick;
    }

    public int endTick() {
        return endTick;
    }

    // ---------------------------------------------------------------- 几何

    public static int pinsInRow(int row) {
        return row + 3;
    }

    public static double pinX(int row, int index) {
        return CENTRE_X + (index - (row + 2) / 2.0) * PIN_PITCH;
    }

    public static double rowY(int row) {
        return ROW0_Y - row * ROW_PITCH;
    }

    public static double pocketX(int pocket) {
        return POCKET_LEFT + pocket * PIN_PITCH;
    }

    /** 球在第 r 行击中第几颗钉（1 起）。 */
    public int pinStruck(int row) {
        return 1 + Integer.bitCount(path & ((1 << row) - 1));
    }

    /** 第 i 个轨迹点（0 = 出球口，1..8 = 各行的钉，9 = 口袋）。 */
    public double px(int i) {
        if (i <= 0) {
            return CENTRE_X;
        }
        if (i >= POINTS - 1) {
            return pocketX(pocket);
        }
        return pinX(i - 1, pinStruck(i - 1));
    }

    public double py(int i) {
        if (i <= 0) {
            return CHUTE_Y;
        }
        if (i >= POINTS - 1) {
            return POCKET_Y;
        }
        return rowY(i - 1);
    }

    /** 第 i 段的起始 tick。 */
    private static int segStart(int i) {
        return i == 0 ? 0 : ENTRY + (i - 1) * PER_ROW;
    }

    private static int segLength(int i) {
        if (i == 0) {
            return ENTRY;
        }
        return i == POINTS - 2 ? TAIL : PER_ROW;
    }

    /** 第 i 段在 {@code u}(0..1) 处的球位置：横向 smoothstep，纵向按重力加速。 */
    private double pos(int i, double u, int axis) {
        double a = axis == 0 ? px(i) : py(i);
        double b = axis == 0 ? px(i + 1) : py(i + 1);
        if (axis == 0) {
            double s = u * u * (3 - 2 * u);
            // 被钉子顶一下的横向摆动：先往回缩一点再弹过去
            double wobble = Math.sin(Math.PI * u) * (b > a ? -0.55 : 0.55) * (1.0 - u);
            return a + (b - a) * s + wobble;
        }
        return a + (b - a) * (u * u);
    }

    /** 某一 tick 的球位置 {x, y}（已经是落袋后的静止位置）。 */
    public double[] at(double elapsed) {
        double t = Math.max(0.0, elapsed);
        if (t >= landTick) {
            double x = pocketX(pocket);
            double y = POCKET_Y;
            // 落袋后小弹一下
            double since = t - landTick;
            if (since < 4) {
                y += 0.5 * Math.sin(Math.PI * since / 4.0);
            }
            return new double[]{x, y};
        }
        for (int i = 0; i < POINTS - 1; i++) {
            int s0 = segStart(i);
            int len = segLength(i);
            if (t < s0 + len) {
                double u = (t - s0) / len;
                return new double[]{pos(i, u, 0), pos(i, u, 1)};
            }
        }
        return new double[]{pocketX(pocket), POCKET_Y};
    }

    /** 当前在第几段（用于「叮」的音效节奏）。 */
    public int segment(double elapsed) {
        for (int i = 0; i < POINTS - 1; i++) {
            if (elapsed < segStart(i) + segLength(i)) {
                return i;
            }
        }
        return POINTS - 2;
    }

    /** splitmix64，和另外两台机器同一个实现，保证同一个 seed 复现同一条轨迹。 */
    static final class Rng {
        private long state;

        Rng(long seed) {
            this.state = seed;
        }

        long nextLong() {
            long z = (state += -7046029254386353131L);
            z = (z ^ z >>> 30) * -4658895280553007687L;
            z = (z ^ z >>> 27) * -7723592293110705685L;
            return z ^ z >>> 31;
        }

        double next() {
            return (double) (nextLong() >>> 11) * 1.1102230246251565e-16;
        }

        int below(int n) {
            return (int) (next() * n);
        }
    }
}
