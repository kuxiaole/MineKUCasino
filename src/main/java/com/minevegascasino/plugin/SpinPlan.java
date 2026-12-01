package com.minevegascasino.plugin;

/**
 * 一次摇奖的时间轴 —— 按固定规则实现 {@code SlotMachineSpin.Plan}。
 *
 * <p>默认不是「一条缓出曲线转到底」，而是三轴各自分三段积分：</p>
 * <pre>
 *   START {6,8,10}   起转先后错开，三根轴不是同时动
 *   加速 6 tick      0 → 0.85 格/tick
 *   匀速 CRUISE      16/30/44 tick（带随机抖动）
 *   减速             用 2·距离/速度 反推时长，末速正好为 0
 * </pre>
 * <p>另外三件事是手感的关键：</p>
 * <ul>
 *   <li><b>tease</b>：前两轴同号时，第三轴改成「减速 → 0.2 格/tick 爬 20 tick → 再刹」，
 *       玩家会以为要中大奖 —— 这是默认最抓人的一段。</li>
 *   <li><b>recoil</b>：停稳后有一个 -0.1 格、12 tick 衰减的正弦回弹，鼓不是硬停。</li>
 *   <li><b>GAP 8</b>：后一根轴的落点至少比前一根晚 8 tick，保证「唰、唰、唰」依次停。</li>
 * </ul>
 * <p>所有时间单位都是 tick；转角单位是「一个符号 = 1.0」。</p>
 */
final class SpinPlan {

    /** 三根轴的起转 tick。 */
    static final int[] START = {6, 8, 10};
    /** 三根轴的匀速段时长（实际会加 0~4 tick 抖动）。 */
    private static final int[] CRUISE = {16, 30, 44};
    /** 后一根轴至少要晚这么多 tick 才落。 */
    private static final int GAP = 8;

    /** 全部停稳后再等多少 tick 出结果。 */
    static final int RESULT_DELAY = 10;
    /** 出结果后的庆祝时长（按 NONE / PUSH / WIN / BIG / JACKPOT）。 */
    static final int[] CELEBRATION = {24, 30, 44, 60, 96};

    /** 拉杆：8 tick 拉下（smoothstep）、保持 2 tick、16 tick 弹回（cubic ease out）。 */
    private static final int LEVER_DOWN = 8;
    private static final int LEVER_HOLD = 2;
    private static final int LEVER_BACK = 16;
    /** 默认角度：静止 -14°，拉到底 +95°。 */
    static final double LEVER_REST = -14.0;
    static final double LEVER_PULLED = 95.0;

    /** 巡航速度（格/tick）。 */
    static final double SPEED = 0.85;

    private final Reel[] reels = new Reel[3];
    /** 前两轴同号 → 第三轴慢爬。 */
    final boolean tease;
    final int resultTick;
    final int endTick;

    /**
     * @param fromTurns 三根轴开摇时的转角（会被取整到最近的停位）
     * @param stops     三根轴的落点（0..7）
     * @param kind      0 空转 / 1 小奖 / 2 双星 / 3 大奖 / 4 三连
     */
    SpinPlan(double[] fromTurns, int[] stops, int kind, long seed) {
        this.tease = stops[0] == stops[1];
        Rng rng = new Rng(seed);
        double previousLand = -1.0E9;
        for (int k = 0; k < 3; k++) {
            int from = Math.floorMod((int) Math.round(fromTurns[k]), Rig.FACES);
            int cruise = CRUISE[k] + rng.below(5);
            boolean slow = tease && k == 2;
            Reel r = build(k, from, Math.floorMod(stops[k], Rig.FACES), cruise, slow);
            while (r.land < previousLand + GAP) {
                r = build(k, from, Math.floorMod(stops[k], Rig.FACES), ++cruise, slow);
            }
            reels[k] = r;
            previousLand = r.land;
        }
        this.resultTick = (int) Math.ceil(reels[2].land) + RESULT_DELAY;
        this.endTick = resultTick + CELEBRATION[Math.max(0, Math.min(CELEBRATION.length - 1, kind))];
    }

    private static Reel build(int k, int from, int stop, int cruise, boolean tease) {
        Reel r = new Reel(START[k], from);
        // 加速段：6 tick 从 0 拉到 0.85
        r.add(6.0, 0.14166666666666666);
        // 匀速段
        r.add(cruise, 0.0);
        if (!tease) {
            // 刹停：最短 3.4 格，再补到落点；时长取 2·距离/初速，末速正好 0
            double shortest = 3.4;
            double distance = shortest + align(r.turn + shortest, stop);
            double duration = 2.0 * distance / SPEED;
            r.add(duration, -SPEED / duration);
        } else {
            // 悬念：先减到 0.2 格/tick，爬 20 tick，再刹到底
            double fixed = 2.55;
            double perSpeed = 26.0;
            double shortest = fixed + 0.2 * perSpeed;
            double distance = shortest + align(r.turn + shortest, stop);
            double w = (distance - fixed) / perSpeed;
            r.add(6.0, (w - SPEED) / 6.0);
            r.add(20.0, 0.0);
            r.add(6.0, -w / 6.0);
        }
        r.finish();
        return r;
    }

    /** 落点对齐：当前转角还差多少格才到 stop（0..7，只会往前补）。 */
    private static double align(double x, int face) {
        double m = (face - x) % 8.0;
        return m < 0.0 ? m + 8.0 : m;
    }

    // ------------------------------------------------------------------ 对外

    /** 某轴在 elapsed tick 时的转角（含停稳后的回弹）。 */
    double turn(int reel, double elapsed) {
        return reels[reel].turnAt(elapsed);
    }

    /** 某轴在 elapsed tick 时的瞬时速度（格/tick），停转后为 0。 */
    double speed(int reel, double elapsed) {
        return reels[reel].speedAt(elapsed);
    }

    int landTick(int reel) {
        return (int) Math.ceil(reels[reel].land);
    }

    /** 这根轴最终停在第几格（整数，含已经转过的圈数）。 */
    double finalTurn(int reel) {
        return reels[reel].finalTurn;
    }

    boolean landed(int reel, double elapsed) {
        return elapsed >= reels[reel].land;
    }

    /** 全部落地的 tick。 */
    int allLandedTick() {
        return landTick(2);
    }

    /** 拉杆角度（默认坐标系：-14 静止 → 95 拉到底）。 */
    double lever(double elapsed) {
        if (elapsed <= 0) {
            return LEVER_REST;
        }
        if (elapsed < LEVER_DOWN) {
            double x = elapsed / LEVER_DOWN;
            // smoothstep：起步轻、中段快、到位缓
            return LEVER_REST + (LEVER_PULLED - LEVER_REST) * x * x * (3.0 - 2.0 * x);
        }
        if (elapsed < LEVER_DOWN + LEVER_HOLD) {
            return LEVER_PULLED;
        }
        double x = (elapsed - LEVER_DOWN - LEVER_HOLD) / LEVER_BACK;
        if (x >= 1.0) {
            return LEVER_REST;
        }
        double y = 1.0 - (1.0 - x) * (1.0 - x) * (1.0 - x);
        return LEVER_PULLED + (LEVER_REST - LEVER_PULLED) * y;
    }

    private boolean spinning(double elapsed) {
        return elapsed >= 0 && elapsed < reels[2].land;
    }

    private boolean celebrating(double elapsed, int kind) {
        double s = elapsed - resultTick;
        return s >= 0 && s < CELEBRATION[Math.max(0, Math.min(CELEBRATION.length - 1, kind))]
                && kind >= 2;
    }

    /** 灯罩整体亮度 0.3~1.0（灯罩）。 */
    double lamp(double elapsed, int kind) {
        if (spinning(elapsed)) {
            return ((int) Math.floor(elapsed / 4.0)) % 2 == 0 ? 1.0 : 0.4;
        }
        if (celebrating(elapsed, kind)) {
            int period = kind >= 4 ? 2 : 4;
            return ((int) Math.floor((elapsed - resultTick) / period)) % 2 == 0 ? 1.0 : 0.3;
        }
        return 1.0;
    }

    /** 15 颗灯珠的单颗亮度（灯珠，相位按灯泡序号错开 → 流水灯）。 */
    double bulb(int index, double elapsed, int kind) {
        if (spinning(elapsed)) {
            return ((int) Math.floor(elapsed / 2.0) + index) % 3 == 0 ? 1.0 : 0.22;
        }
        if (celebrating(elapsed, kind)) {
            int step = (int) Math.floor((elapsed - resultTick) / (kind >= 4 ? 3.0 : 4.0));
            if (kind >= 4) {
                return (step + index) % 2 == 0 ? 1.0 : 0.22;
            }
            return step % 2 == 0 ? 1.0 : 0.22;
        }
        return 1.0;
    }

    // ------------------------------------------------------------------ 内部

    /** 停稳后的回弹：-0.1 格、12 tick 内衰减的正弦。 */
    private static double recoil(double dt) {
        if (dt <= 0 || dt >= 12.0) {
            return 0.0;
        }
        return -0.1 * StrictMath.exp(-dt / 2.2) * StrictMath.sin(Math.PI * 2 * dt / 4.5);
    }

    /** 一根轴的分段匀加速运动（每段加速度恒定，可精确积分）。 */
    private static final class Reel {
        final double[] t0 = new double[8];
        final double[] turn0 = new double[8];
        final double[] v0 = new double[8];
        final double[] acc = new double[8];
        int count;
        double land;
        double finalTurn;
        private double t;
        private double turn;
        private double v;

        Reel(double start, double from) {
            this.t = start;
            this.turn = from;
            this.t0[0] = start;
            this.turn0[0] = from;
        }

        void add(double duration, double a) {
            t0[count] = t;
            turn0[count] = turn;
            v0[count] = v;
            acc[count] = a;
            count++;
            turn += v * duration + 0.5 * a * duration * duration;
            v += a * duration;
            t += duration;
        }

        void finish() {
            land = t;
            finalTurn = Math.rint(turn);
        }

        double turnAt(double e) {
            if (e <= t0[0]) {
                return turn0[0];
            }
            if (e >= land) {
                return finalTurn + recoil(e - land);
            }
            int i = count - 1;
            while (i > 0 && e < t0[i]) {
                i--;
            }
            double dt = e - t0[i];
            return turn0[i] + v0[i] * dt + 0.5 * acc[i] * dt * dt;
        }

        double speedAt(double e) {
            if (e <= t0[0] || e >= land) {
                return 0.0;
            }
            int i = count - 1;
            while (i > 0 && e < t0[i]) {
                i--;
            }
            return v0[i] + acc[i] * (e - t0[i]);
        }
    }

    /** 只用来给匀速段抖几 tick，不影响概率。 */
    private static final class Rng {
        private long state;

        Rng(long seed) {
            this.state = seed;
        }

        long nextLong() {
            long z = state += -7046029254386353131L;
            z = (z ^ z >>> 30) * -4658895280553007687L;
            z = (z ^ z >>> 27) * -7723592293110705685L;
            return z ^ z >>> 31;
        }

        double next() {
            return (nextLong() >>> 11) * 1.110223E-16;
        }

        int below(int n) {
            return (int) (next() * n);
        }
    }
}
