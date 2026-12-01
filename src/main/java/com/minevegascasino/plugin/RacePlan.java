package com.minevegascasino.plugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 鸭子赛跑的时间轴。
 *
 * <p>整段按固定规则实现 {@code DuckDerbyRace}。核心不是「随机决定谁赢然后补动画」，
 * 而是：先摇出冠军和各道完成时间，再<b>反复生成 48 条跑道曲线并打分</b>，挑最有戏的一条——
 * 落后反超 / 一路领跑 / 照片冲刺三种剧本各占约 1/3，中途还要保证没有谁一个人跑没影。</p>
 *
 * <p>单位：{@code z} 是机器坐标（像素，56.5 出发、6.5 终点），{@code t} 是比赛开始后的 tick。</p>
 */
public final class RacePlan {

    public static final int LANES = 4;
    /** 闸门在 t=6 抬起、10 tick 抬完。 */
    public static final int GATE_START = 6;
    public static final int GATE_TICKS = 10;
    /** 鸣枪。 */
    public static final int GO = 24;
    public static final int RACE = 116;
    public static final int RESULT_DELAY = 14;
    /** 最后一只到线后停多久再返回。 */
    public static final int HOLD = 44;
    public static final int RETURN = 36;
    public static final int GATE_CLOSE = 10;

    public static final double STRIDE_PX = 6.5;
    public static final double PITCH_MAX = 0.3;
    public static final double FULL_PACE_PX = 0.26;

    /** 赛道中线。 */
    public static final double[] LANE_X = {6.0, 18.0, 30.0, 42.0};
    public static final double START_Z = 56.5;
    public static final double FINISH_Z = 6.5;
    public static final double TRAVEL = 46.0;
    public static final double DUCK_Y = 13.0;
    public static final double BED_TOP = 12.5;
    public static final double GATE_Z = 51.5;
    public static final double GATE_Y = 15.5;
    public static final double GATE_SINK = 3.6;

    private static final int SAMPLES = 480;
    private static final int ATTEMPTS = 48;
    private static final double COAST_TICKS = 5.0;

    private RacePlan() {
    }

    private static double smooth(double x) {
        double c = Math.max(0.0, Math.min(1.0, x));
        return c * c * (3.0 - 2.0 * c);
    }

    public static Plan plan(int winner, long seed) {
        if (winner < 0 || winner >= LANES) {
            throw new IllegalArgumentException("lane " + winner);
        }
        Rng rng = new Rng(seed ^ 25214903917L * (winner + 1));
        double dice = rng.next();
        int story = dice < 0.35 ? 0 : (dice < 0.65 ? 1 : 2);
        Plan best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        Rng quackRng = new Rng(rng.nextLong());
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            int[] finish = finishingTimes(winner, rng);
            double[][] table = new double[LANES][];
            for (int lane = 0; lane < LANES; lane++) {
                boolean champion = lane == winner;
                double lo = -0.65;
                double hi = 0.65;
                if (story == 0) {
                    if (champion) {
                        hi = -0.1;
                    } else {
                        lo = -0.25;
                    }
                } else if (story == 1) {
                    if (champion) {
                        lo = 0.1;
                    } else {
                        hi = 0.25;
                    }
                }
                table[lane] = progressTable(rng, lo, hi);
            }
            Plan candidate = new Plan(winner, seed, finish, table, new Rng(quackRng.nextLong()));
            double score = score(candidate, story);
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    /** 冠军队 116 tick 到线，其余按名次拉开 5~ 的差距。 */
    private static int[] finishingTimes(int winner, Rng rng) {
        int[] others = new int[3];
        int n = 0;
        for (int lane = 0; lane < LANES; lane++) {
            if (lane != winner) {
                others[n++] = lane;
            }
        }
        for (int i = others.length - 1; i > 0; i--) {
            int j = rng.below(i + 1);
            int t = others[i];
            others[i] = others[j];
            others[j] = t;
        }
        int[] finish = new int[LANES];
        finish[winner] = RACE;
        int gap = 5 + rng.below(10);
        for (int k = 0; k < others.length; k++) {
            finish[others[k]] = RACE + gap;
            gap += 4 + rng.below(12 + 2 * k);
        }
        return finish;
    }

    /** 一条跑道的累计进度曲线（0..1），斜坡 + 两个正弦 + 一个高斯凸起 = 有节奏的跑法。 */
    private static double[] progressTable(Rng rng, double slopeLo, double slopeHi) {
        double slope = rng.range(slopeLo, slopeHi);
        double f1 = rng.range(0.7, 1.5);
        double f2 = rng.range(1.9, 3.4);
        double a1 = rng.range(0.14, 0.36);
        double a2 = rng.range(0.05, 0.2);
        double p1 = rng.next();
        double p2 = rng.next();
        double bump = rng.range(-0.55, 0.85);
        double centre = rng.range(0.18, 0.82);
        double width = rng.range(0.06, 0.13);
        double[] cumulative = new double[SAMPLES + 1];
        double previous = 0.0;
        for (int i = 0; i <= SAMPLES; i++) {
            double x = (double) i / SAMPLES;
            double z = (x - centre) / width;
            double s = slope * (1.0 - 2.0 * x)
                    + a1 * StrictMath.sin(Math.PI * 2 * (f1 * x + p1))
                    + a2 * StrictMath.sin(Math.PI * 2 * (f2 * x + p2))
                    + bump * StrictMath.exp(-0.5 * z * z);
            s = Math.max(-0.9, Math.min(0.9, s));
            double v = StrictMath.exp(s) * (0.12 + 0.88 * smooth(x / 0.07));
            if (i > 0) {
                cumulative[i] = cumulative[i - 1] + 0.5 * (previous + v);
            }
            previous = v;
        }
        double total = cumulative[SAMPLES];
        for (int i = 0; i <= SAMPLES; i++) {
            cumulative[i] /= total;
        }
        cumulative[SAMPLES] = 1.0;
        return cumulative;
    }

    /** 给这条赛跑打分（越有戏越高），负无穷表示直接淘汰（比如有人跑没影了）。 */
    private static double score(Plan plan, int story) {
        int leader = -1;
        int changes = 0;
        double[] p = new double[LANES];
        int[] midRank = new int[LANES];
        int winnerLedTicks = 0;
        int lateTicks = 0;
        double deepestDeficit = 0.0;
        for (int t = 1; t <= RACE; t++) {
            int lane;
            double top = -1.0;
            double bottom = 2.0;
            int ahead = 0;
            for (lane = 0; lane < LANES; lane++) {
                p[lane] = plan.raceProgress(lane, t);
                if (p[lane] > top) {
                    top = p[lane];
                    ahead = lane;
                }
                bottom = Math.min(bottom, p[lane]);
            }
            if (t < 104.4 && top - bottom > 0.5) {
                return Double.NEGATIVE_INFINITY;
            }
            if (t >= 34.8) {
                lateTicks++;
                if (ahead == plan.winner()) {
                    winnerLedTicks++;
                }
            }
            if (t >= 63.800000000000004 && t <= 106.72) {
                deepestDeficit = Math.max(deepestDeficit, top - p[plan.winner()]);
            }
            if (t < 12) {
                continue;
            }
            if (leader < 0) {
                leader = ahead;
            } else if (ahead != leader && p[ahead] - p[leader] >= 0.012) {
                leader = ahead;
                changes++;
            }
            if (t == 58) {
                for (lane = 0; lane < LANES; lane++) {
                    int r = 0;
                    for (int other = 0; other < LANES; other++) {
                        if (p[other] > p[lane]) {
                            r++;
                        }
                    }
                    midRank[lane] = r;
                }
            }
        }
        double runnerUp = 0.0;
        for (int lane = 0; lane < LANES; lane++) {
            if (lane == plan.winner()) {
                continue;
            }
            runnerUp = Math.max(runnerUp, p[lane]);
        }
        if (runnerUp < 0.8) {
            return Double.NEGATIVE_INFINITY;
        }
        int reshuffled = 0;
        for (int lane = 0; lane < LANES; lane++) {
            if (midRank[lane] != plan.rank(lane)) {
                reshuffled++;
            }
        }
        double score = 2.5 * Math.min(changes, 3) - 2.0 * Math.max(0, changes - 4)
                + 6.0 * runnerUp + 0.4 * reshuffled - (changes < 2 ? 6.0 : 0.0);
        double ledShare = (double) winnerLedTicks / lateTicks;
        if (story == 0) {
            score += deepestDeficit >= 0.03 ? 6.0 : -6.0;
        } else if (story == 1) {
            score += ledShare >= 0.7 ? 6.0 : -8.0 * (0.7 - ledShare);
        } else {
            score += runnerUp >= 0.94 ? 6.0 : -20.0 * (0.94 - runnerUp);
        }
        return score;
    }

    /** 一只鸭子的姿态。 */
    public static final class Pose {
        public double z;
        public double pitch;
        public double lift;

        public void set(double z, double pitch, double lift) {
            this.z = z;
            this.pitch = pitch;
            this.lift = lift;
        }
    }

    /** 一次叫声（第几 tick、哪条道、音量、音高）。 */
    public record Quack(int tick, int lane, float volume, float pitch) {
    }

    public static final class Plan {
        private final int winner;
        private final long seed;
        private final int[] finish;
        private final double[][] table;
        private final double[] coast;
        private final double[] tau;
        private final int[] rank;
        private final List<Quack> quacks;

        private Plan(int winner, long seed, int[] finish, double[][] table, Rng quackRng) {
            this.winner = winner;
            this.seed = seed;
            this.finish = finish;
            this.table = table;
            this.coast = new double[LANES];
            this.tau = new double[LANES];
            this.rank = new int[LANES];
            for (int lane = 0; lane < LANES; lane++) {
                int ahead = 0;
                for (int other = 0; other < LANES; other++) {
                    if (finish[other] < finish[lane]) {
                        ahead++;
                    }
                }
                rank[lane] = ahead;
                double[] t = table[lane];
                double pace = (t[SAMPLES] - t[SAMPLES - 1]) * SAMPLES / finish[lane];
                double cap = 0.05434782608695652;
                coast[lane] = Math.min(cap, pace * COAST_TICKS);
                tau[lane] = coast[lane] / pace;
            }
            quacks = Collections.unmodifiableList(makeQuacks(quackRng));
        }

        public int winner() {
            return winner;
        }

        public long seed() {
            return seed;
        }

        public int rank(int lane) {
            return rank[lane];
        }

        public int finishTick(int lane) {
            return GO + finish[lane];
        }

        public int winnerFinishTick() {
            return GO + finish[winner];
        }

        public int lastFinishTick() {
            int last = 0;
            for (int f : finish) {
                last = Math.max(last, f);
            }
            return GO + last;
        }

        public int resultTick() {
            return winnerFinishTick() + RESULT_DELAY;
        }

        public int returnStartTick() {
            return lastFinishTick() + HOLD;
        }

        public int returnEndTick() {
            return returnStartTick() + RETURN;
        }

        public int endTick() {
            return returnEndTick() + GATE_CLOSE;
        }

        public List<Quack> quacks() {
            return quacks;
        }

        /** 比赛开始后的进度（0..1，冲线后还会滑行一点点）。 */
        public double raceProgress(int lane, double t) {
            if (t <= 0) {
                return 0.0;
            }
            int total = finish[lane];
            if (t < total) {
                double position = t / total * SAMPLES;
                int i = Math.min(SAMPLES - 1, (int) position);
                double f = position - i;
                return table[lane][i] + (table[lane][i + 1] - table[lane][i]) * f;
            }
            return 1.0 + coast[lane] * (1.0 - StrictMath.exp(-(t - total) / tau[lane]));
        }

        /** 返回起点时进度会被压回 0（36 tick 缓动）。 */
        public double progress(int lane, double elapsed) {
            int back = returnStartTick();
            if (elapsed < back) {
                return raceProgress(lane, elapsed - GO);
            }
            double resting = raceProgress(lane, back - GO);
            return resting * (1.0 - smooth((elapsed - back) / 36.0));
        }

        public double pace(int lane, double elapsed) {
            double h = 0.5;
            return (progress(lane, elapsed + h) - progress(lane, elapsed - h)) / (2.0 * h);
        }

        /** 闸门开合：0 = 挡着，1 = 沉下去放行。 */
        public double gate(double elapsed) {
            double up = Math.max(0.0, Math.min(1.0, (elapsed - GATE_START) / GATE_TICKS));
            double down = Math.max(0.0, Math.min(1.0, (elapsed - returnEndTick()) / (double) GATE_CLOSE));
            return (1.0 - (1.0 - up) * (1.0 - up)) * (1.0 - down * down);
        }

        /** 在 {@code out} 里算出这只鸭子这一 tick 的位置与摆动。 */
        public void pose(int lane, double elapsed, Pose out) {
            double p = progress(lane, elapsed);
            out.z = START_Z - p * TRAVEL;
            out.pitch = 0.0;
            out.lift = 0.0;
            int back = returnStartTick();
            int eager = 10;
            if (elapsed < eager) {
                return;
            }
            if (elapsed < GO) {
                double k = smooth((elapsed - eager) / (GO - eager));
                double wave = StrictMath.sin(elapsed * 1.1 + lane * 1.9);
                out.pitch = 0.07 * k * wave;
                out.lift = 0.12 * k * Math.abs(wave);
                return;
            }
            if (elapsed < back) {
                double pace = Math.abs(this.pace(lane, elapsed)) * TRAVEL;
                double amplitude = PITCH_MAX * smooth(pace / FULL_PACE_PX);
                double phase = p * TRAVEL * 0.966643893412244 + lane * 1.3;
                out.pitch = amplitude * StrictMath.sin(phase);
                if (lane == winner && elapsed >= finishTick(lane)) {
                    celebrate(elapsed - finishTick(lane), elapsed, back, out);
                }
            }
        }

        private void celebrate(double since, double elapsed, int back, Pose out) {
            double in = smooth(since / 6.0);
            double fadeOut = 1.0 - smooth((elapsed - (back - 14)) / 10.0);
            out.pitch += 0.24 * in * fadeOut;
            if (since < 33.0) {
                out.lift += 2.0 * Math.abs(StrictMath.sin(Math.PI * since / 11.0))
                        * (1.0 - smooth((since - 22.0) / 11.0));
            }
        }

        private List<Quack> makeQuacks(Rng rng) {
            double[] voice = {1.14, 0.97, 1.26, 0.8};
            List<Quack> important = new ArrayList<>();
            List<Quack> others = new ArrayList<>();
            for (int lane = 0; lane < LANES; lane++) {
                if (rank[lane] == 0) {
                    important.add(new Quack(finishTick(lane), lane, 1.0f, voice(rng, voice[lane] * 1.05)));
                }
                if (rank[lane] == 1) {
                    important.add(new Quack(finishTick(lane), lane, 0.75f, voice(rng, voice[lane])));
                }
            }
            int[] order = shuffled(rng);
            for (int k = 0; k < 3; k++) {
                important.add(new Quack(10 + k * 3 + rng.below(3), order[k], 0.8f,
                        voice(rng, voice[order[k]])));
            }
            for (int lane = 0; lane < LANES; lane++) {
                double near = 0.0;
                for (double t = GO + rng.range(10.0, 30.0); t < GO + finish[lane] - 8;
                     t += rng.range(24.0, 42.0) * (1.0 - 0.35 * near)) {
                    others.add(new Quack((int) t, lane, (float) rng.range(0.62, 0.85), voice(rng, voice[lane])));
                    near = progressAt(lane, t - GO);
                }
            }
            List<Quack> kept = new ArrayList<>();
            List<List<Quack>> groups = List.of(important, others);
            for (List<Quack> list : groups) {
                for (Quack q : list) {
                    boolean crowded = false;
                    for (Quack other : kept) {
                        crowded |= Math.abs(other.tick() - q.tick()) < 3;
                    }
                    if (!crowded) {
                        kept.add(q);
                    }
                }
            }
            kept.sort((a, b) -> Integer.compare(a.tick(), b.tick()));
            return kept;
        }

        private double progressAt(int lane, double t) {
            return Math.min(1.0, raceProgress(lane, t));
        }

        private static float voice(Rng rng, double base) {
            return (float) (base * rng.range(0.96, 1.04));
        }

        private static int[] shuffled(Rng rng) {
            int[] a = {0, 1, 2, 3};
            for (int i = 3; i > 0; i--) {
                int j = rng.below(i + 1);
                int t = a[i];
                a[i] = a[j];
                a[j] = t;
            }
            return a;
        }
    }

    /** splitmix64，与默认逐位一致。 */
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

        double range(double lo, double hi) {
            return lo + (hi - lo) * next();
        }

        int below(int n) {
            return (int) (next() * n);
        }
    }
}
