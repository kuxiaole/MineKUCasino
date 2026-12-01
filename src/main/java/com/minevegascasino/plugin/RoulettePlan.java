package com.minevegascasino.plugin;

/**
 * 轮盘赌桌的角度时间轴。纯数学。
 *
 * <p>几何：桌子 2x2 格，转盘圆心在锚点方块最小角起算的 (16, 16) px，球在半径
 * {@code 8 + 2.1·track} px 的轨道上。37 个槽每个占 {@code 2π/37}，槽 k 的中心角是
 * {@code (k+0.5)·2π/37}（从 +X 转向 +Z 为正）。</p>
 *
 * <p><b>落袋与显示必须同一个槽</b>：开转前就把「口袋 → 槽位」定死（{@link RouletteTable#slotOf}），
 * 转子最终角取 {@code 槽角 − 球停角}，于是球停下时正好压在目标槽上。</p>
 */
public final class RoulettePlan {

    public static final int POCKETS = 37;
    public static final double ANGLE = Math.PI * 2.0 / POCKETS;

    /** 球的固定停止角：正上方（-π/2，从 +X 起算）。 */
    public static final double STOP_ANGLE = -Math.PI / 2.0;

    /** 整段时长（tick）。 */
    public static final int DURATION = 150;
    /** 球绕的圈数、转子绕的圈数。 */
    static final int BALL_REVS = 4;
    static final int ROTOR_REVS = 3;
    /** 揭晓后停多久收球（球不用收，转子留着继续摆着）。 */
    public static final int RESULT_DELAY = 8;
    public static final int HOLD = 26;

    private final int pocket;
    private final int color;
    private final int slot;

    private final double rotorFrom;
    private final double rotorTo;
    private final double ballFrom;

    private final int resultTick;
    private final int endTick;

    /**
     * @param pocket   这次落在哪个口袋
     * @param rotorFrom 当前转子角（弧度），让每一把都从上一次的停位接着转
     */
    public RoulettePlan(int pocket, double rotorFrom) {
        this.pocket = Math.floorMod(pocket, POCKETS);
        this.color = RouletteTable.color(this.pocket);
        this.slot = RouletteTable.slotOf(this.pocket);

        double slotAngle = (this.slot + 0.5) * ANGLE;
        this.rotorFrom = rotorFrom;

        // rotationY(+θ) 把角度 φ 变成 φ−θ，所以要让槽角转到 STOP_ANGLE：
        double target = slotAngle - STOP_ANGLE;
        double delta = (target - rotorFrom) % (Math.PI * 2.0);
        if (delta < 0) {
            delta += Math.PI * 2.0;
        }
        delta += Math.PI * 2.0 * ROTOR_REVS;
        this.rotorTo = rotorFrom + delta;

        this.ballFrom = STOP_ANGLE + Math.PI * 2.0 * BALL_REVS;
        this.resultTick = DURATION + RESULT_DELAY;
        this.endTick = resultTick + HOLD;
    }

    public int pocket() {
        return pocket;
    }

    public int color() {
        return color;
    }

    public int slot() {
        return slot;
    }

    public int resultTick() {
        return resultTick;
    }

    public int endTick() {
        return endTick;
    }

    public double rotorFrom() {
        return rotorFrom;
    }

    public double rotorTo() {
        return rotorTo;
    }

    /** 转子角：先快后慢（三次 ease-out）。 */
    public double rotor(double elapsed) {
        double u = clamp(elapsed / DURATION);
        double e = 1.0 - Math.pow(1.0 - u, 3.0);
        return rotorFrom + (rotorTo - rotorFrom) * e;
    }

    /** 球角：与转子反向，指数减速，最后一小段贴住不动。 */
    public double ball(double elapsed) {
        double u = clamp(elapsed / DURATION);
        double e = 1.0 - Math.pow(1.0 - u, 2.6);
        return ballFrom - (ballFrom - STOP_ANGLE) * e;
    }

    /** 球在轨道上的进深：1 = 外轨，0 = 落进凹槽。 */
    public double track(double elapsed) {
        double u = clamp((elapsed / DURATION - 0.55) / 0.30);
        return 1.0 - u * u * (3.0 - 2.0 * u);
    }

    /** 球心高度（px）：落轨时往下沉一点。 */
    public double ballHeight(double elapsed) {
        double track = track(elapsed);
        double ripple = Math.pow(Math.sin(Math.PI * clamp(elapsed / DURATION)), 2.0);
        return 12.85 + 0.55 * track + 0.22 * (1.0 - track) * ripple;
    }

    public double ballRadius(double elapsed) {
        return 8.0 + 2.1 * track(elapsed);
    }

    /** 球心 (x, z)（锚点方块最小角起算的 px）。 */
    public double[] ballXZ(double elapsed) {
        double th = ball(elapsed);
        double r = ballRadius(elapsed);
        return new double[]{16.0 + r * Math.cos(th), 16.0 + r * Math.sin(th)};
    }

    public boolean landed(double elapsed) {
        return elapsed >= DURATION;
    }

    /** 把角度归一到一个圈内（0 ≤ a &lt; 2π）。 */
    public static double norm(double a) {
        double t = a % (Math.PI * 2.0);
        return t < 0 ? t + Math.PI * 2.0 : t;
    }

    private static double clamp(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }
}
