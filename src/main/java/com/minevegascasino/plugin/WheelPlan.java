package com.minevegascasino.plugin;

/**
 * 财富轮盘的转动时间轴。
 *
 * <p>整段按固定规则实现 {@code FortuneWheelSpin$Plan}：静止 4 tick →
 * 三次+四次曲线加速 16 tick 到 1.05 扇区/tick → 巡航 (16+jitter) tick →
 * 幂律刹车（2.2~2.7 次方，至少再转 64 扇区）→ 停稳后 12 tick 的 -0.06 扇区回弹。</p>
 *
 * <p>单位：{@code turn} 以「一个扇区」为 1，{@code 1.0} = 22.5°。</p>
 */
public final class WheelPlan {

    public static final int SEGMENTS = 16;
    public static final double DEGREES = 22.5;

    /** 静止、加速、巡航速度。 */
    public static final int START = 4;
    public static final int ACCEL = 16;
    public static final double SPEED = 1.05;

    private static final int CRUISE = 16;
    private static final int JITTER = 6;
    private static final double MIN_BRAKE = 64.0;
    private static final double POWER_MIN = 2.2;
    private static final double POWER_MAX = 2.7;
    private static final double EPSILON = 3.0e-4;

    /** 回弹幅度与时长。 */
    public static final double RECOIL = 0.06;
    public static final int RECOIL_TICKS = 12;
    /** 低于这个速度才开始「咔哒」，否则巡航时每秒 20 声吵死。 */
    public static final double CLICK_SPEED = 0.6;
    /** 落地到揭晓之间的停顿。 */
    public static final int RESULT_DELAY = 8;

    /** 揭晓后按结果等级闪灯的时长：空 / 小奖 / 回本 / 中奖 / 头奖。 */
    private static final int[] CELEBRATION = {24, 30, 32, 56, 110};
    /** 揭晓后多久允许下一把（头奖要多等一会儿看庆祝）。 */
    private static final int[] READY = {0, 0, 0, 10, 40};

    private final int from;
    private final int stop;
    private final long seed;

    private final int cruise;
    private final double power;
    private final double x0;
    private final double tb;
    private final double xb;
    private final double distance;
    private final double brakeTime;
    private final double land;
    private final double finalTurn;
    private final int resultTick;
    private final int endTick;
    private final int kind;

    WheelPlan(int from, int stop, long seed, int kind) {
        this.from = Math.floorMod(from, SEGMENTS);
        this.stop = Math.floorMod(stop, SEGMENTS);
        this.seed = seed;
        this.kind = kind;

        Rng rng = new Rng(seed);
        this.cruise = CRUISE + rng.below(JITTER + 1);
        this.power = POWER_MIN + 0.5 * rng.next();
        this.x0 = restTurn(this.from);
        this.tb = START + ACCEL + this.cruise;
        this.xb = this.x0 + 8.4 + SPEED * this.cruise;
        double aim = restTurn(this.stop);
        double beyond = (aim - (this.xb + MIN_BRAKE)) % SEGMENTS;
        if (beyond < 0) {
            beyond += SEGMENTS;
        }
        this.distance = MIN_BRAKE + beyond;
        this.brakeTime = this.distance * this.power / 1.049685;
        this.land = this.tb + this.brakeTime * (1.0 - StrictMath.pow(EPSILON, 1.0 / this.power));
        this.finalTurn = Math.rint(this.xb + this.distance);
        this.resultTick = (int) Math.ceil(this.land) + RESULT_DELAY;
        this.endTick = this.resultTick + CELEBRATION[kind];
    }

    /** 某一档停下来时盘面的角度（扇区为单位，负数是顺时针）。 */
    public static double restTurn(int segment) {
        return -Math.floorMod(segment, SEGMENTS);
    }

    private static double smooth(double t) {
        double x = Math.max(0.0, Math.min(1.0, t));
        return x * x * (3.0 - 2.0 * x);
    }

    private static double recoil(double dt) {
        if (dt <= 0.0 || dt >= RECOIL_TICKS) {
            return 0.0;
        }
        return -RECOIL * StrictMath.exp(-dt / 2.4) * StrictMath.sin(Math.PI * 2 * dt / 4.6);
    }

    // ---------------------------------------------------------------- 运动

    public double turn(double elapsed) {
        if (elapsed <= START) {
            return x0;
        }
        if (elapsed < START + ACCEL) {
            double x = (elapsed - START) / ACCEL;
            return x0 + 16.8 * (x * x * x - 0.5 * x * x * x * x);
        }
        if (elapsed < tb) {
            return x0 + 8.4 + SPEED * (elapsed - START - ACCEL);
        }
        if (elapsed < land) {
            double u = (elapsed - tb) / brakeTime;
            return xb + distance * (1.0 - StrictMath.pow(1.0 - u, power)) / 0.9997;
        }
        return finalTurn + recoil(elapsed - land);
    }

    public double speed(double elapsed) {
        if (elapsed <= START || elapsed >= land) {
            return 0.0;
        }
        if (elapsed < START + ACCEL) {
            return SPEED * smooth((elapsed - START) / ACCEL);
        }
        if (elapsed < tb) {
            return SPEED;
        }
        return SPEED * StrictMath.pow(1.0 - (elapsed - tb) / brakeTime, power - 1.0);
    }

    public double angle(double elapsed) {
        return turn(elapsed) * DEGREES;
    }

    // ---------------------------------------------------------------- 状态

    public int from() {
        return from;
    }

    public int stop() {
        return stop;
    }

    public long seed() {
        return seed;
    }

    public int kind() {
        return kind;
    }

    public int landTick() {
        return (int) Math.ceil(land);
    }

    public boolean landed(double elapsed) {
        return elapsed >= land;
    }

    public int resultTick() {
        return resultTick;
    }

    public int endTick() {
        return endTick;
    }

    /** 揭晓后多久可以再摇（要等庆祝播完）。 */
    public int readyTick() {
        return resultTick + READY[kind];
    }

    public int celebration() {
        return CELEBRATION[kind];
    }

    public boolean celebrating(double elapsed) {
        double since = elapsed - resultTick;
        return since >= 0 && since < CELEBRATION[kind] && kind >= 3;
    }

    /** 盘面亮度：中奖庆祝时在 1.0 / 0.62 之间闪（默认顶点色做法，这里用实体亮度）。 */
    public boolean flash(double elapsed) {
        return celebrating(elapsed) && (int) Math.floor((elapsed - resultTick) / 4.0) % 2 != 0;
    }

    /**
     * 第 i 颗灯（0..15）在某一刻的亮度档位，返回 0..7：
     * 0..3 流水、4 全亮、5 全暗、6 偶位亮、7 奇位亮。
     *
     * <p>默认算法：转动时每 2 个扇区挪一格 {@code floorMod(i - hop, 4) == 0}；
     * 庆祝时头奖奇偶交替闪，其它等级整排 4 tick 一次。</p>
     */
    public int bulbs(double elapsed) {
        if (elapsed >= 0 && elapsed < land) {
            long hop = (long) Math.floor(turn(elapsed) / 2.0);
            return (int) Math.floorMod(hop, 4L);
        }
        if (celebrating(elapsed)) {
            double since = elapsed - resultTick;
            if (kind == 4) {
                int step = (int) Math.floor(since / 3.0);
                return step % 2 == 0 ? 6 : 7;
            }
            int step = (int) Math.floor(since / 4.0);
            return step % 2 == 0 ? 4 : 5;
        }
        return 4;
    }

    // ---------------------------------------------------------------- 随机

    /** splitmix64，和默认逐位一致：同一个 seed 必然复现同一条时间轴。 */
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
