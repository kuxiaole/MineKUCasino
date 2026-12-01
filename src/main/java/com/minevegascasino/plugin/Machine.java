package com.minevegascasino.plugin;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 一台赌场机器：老虎机 / 财富轮盘 / 鸭子赛跑 / 弹珠机 / 轮盘赌桌 / 21 点桌。
 *
 * <p>落盘字段：类型 + 位置 + 朝向 + 累计流水（用于事后核对实际回收率）。
 * 实体 UUID 只是运行时句柄 —— 每次启用都会重新生成，所以不落盘。</p>
 */
public final class Machine {

    /** 机器类型。 */
    public enum Kind {
        /** 三轴老虎机（1x3 格，正面朝玩家）。 */
        SLOT,
        /** 财富轮盘（3x3 格）。 */
        WHEEL,
        /** 鸭子赛跑（3x4 格）。 */
        DERBY,
        /** 弹珠机（3x3 格）。 */
        PLINKO,
        /** 轮盘赌桌（2x2 格）。 */
        ROULETTE,
        /** 21 点桌（4x2 格）。 */
        BLACKJACK,
        /** 扑克桌（4x3 格，三个座位）。 */
        POKER;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Kind of(String raw) {
            if (raw == null) {
                return SLOT;
            }
            for (Kind k : values()) {
                if (k.name().equalsIgnoreCase(raw)) {
                    return k;
                }
            }
            return SLOT;
        }

        /** 占地宽度（格）。 */
        public int columns() {
            if (this == SLOT) {
                return 1;
            }
            if (this == BLACKJACK || this == POKER) {
                return 4;
            }
            return this == ROULETTE ? 2 : 3;
        }

        /** 占地进深（格），正面朝 +Z 时。 */
        public int rows() {
            switch (this) {
                case DERBY:
                    return 4;
                case BLACKJACK:
                    return 2;      // 4x2 桌；以前落到 default 的 3，占地报的是 4x3
                case POKER:
                    return 3;
                case ROULETTE:
                    return 2;
                default:
                    return 3;
            }
        }

        /** 锚点方块在机体里的列下标（0 起）。 */
        public int anchorColumn() {
            return this == SLOT ? 0 : 1;
        }

        /** 锚点方块在机体里的行下标（0 起，从最靠前算）。 */
        public int anchorRow() {
            switch (this) {
                case WHEEL:
                case PLINKO:
                    return 1;
                case DERBY:
                    return 3;
                case POKER:
                    return 1;          // 4x3，锚点是中间那一排的第 2 格（part 5）
                default:
                    return 0;
            }
        }

        /** 外壳块数。 */
        public int partCount() {
            return columns() * rows();
        }
    }

    public final Kind kind;
    public final String name;
    public final String worldName;
    public final int bx;
    public final int by;
    public final int bz;
    public final float yaw;

    /** 累计摇奖次数、投入、派出（KU币）。 */
    public long spins;
    public double moneyIn;
    public double moneyOut;

    // ---- 运行时实体句柄，不落盘 ----
    /** 外壳（老虎机 3 块 / 轮盘 9 块 / 鸭子 12 块）。 */
    public final List<UUID> parts = new ArrayList<>();
    /** 会动的部件（盘面、旗、灯、鸭子、闸门、招牌、球、口袋框）。 */
    public final List<UUID> extras = new ArrayList<>();
    /** 三根转轴鼓（只有老虎机用）。 */
    public final UUID[] reelIds = new UUID[3];
    public UUID leverId;
    public UUID lightsId;
    public UUID labelId;
    public UUID hitId;

    /** 转轴当前转角（单位：一个符号 = 1.0）与显示状态，跨摇奖保留，避免开摇时跳帧。 */
    public final double[] reelTurn = new double[3];
    public final int[] reelFace = {-1, -1, -1};
    public final int[] reelLevel = {-1, -1, -1};
    /** 灯罩当前亮度档（0 亮 / 1 中 / 2 暗），-1 = 还没摆过。 */
    public int lightsLevel = -1;

    /** 轮盘停在第几个扇区（跨局保留，第二次开转从这里起步）。 */
    public int wheelStop;
    /** 轮盘盘面当前档位与转角（缓存，避免每 tick 重复下发同样的变换）。 */
    public int wheelFace = -1;
    public double wheelTurn = Double.NaN;
    /** 弹珠机当前高亮的口袋（-1 = 没有）。 */
    public int plinkoRim = -1;
    /** 轮盘转子当前角度（弧度），跨局延续，避免每次开转都从 0 跳一下。 */
    public double rotorAngle;
    /** 21 点桌上 16 个牌位当前摆的是哪张牌（-2 = 还没摆过，-1 = 牌背）。 */
    public final int[] bjCard = new int[16];
    /**
     * 扑克桌上 13 个牌位当前摆的是哪张牌（-2 = 还没摆过，-1 = 牌背）。
     *
     * <p>0..5 三个座位各两张底牌，6..7 庄家，8..12 公共牌。三个人都上桌时刚好用满。</p>
     */
    public final int[] pkCard = new int[13];

    /** 同一台机器同时只允许一个人玩：部件是共享实体，抢着转会互相打架。 */
    public boolean busy;

    public Machine(Kind kind, String name, String worldName, int bx, int by, int bz, float yaw) {
        this.kind = kind;
        this.name = name;
        this.worldName = worldName;
        this.bx = bx;
        this.by = by;
        this.bz = bz;
        this.yaw = yaw;
        // 牌位初始是「还没摆过」，不能留 int 的默认 0 —— 0 是黑桃 A，
        // 重载后实体还在、状态没了的时候会被误当成「已经摆了黑桃 A」，漏掉一次换贴图。
        Arrays.fill(bjCard, -2);
        Arrays.fill(pkCard, -2);
    }

    public Location center(World world) {
        return new Location(world, bx + 0.5, by + 0.5, bz + 0.5, yaw, 0f);
    }

    /** 锚点方块底面中心 —— 所有展示实体都站在这里。 */
    public Location base(World world) {
        return new Location(world, bx + 0.5, by, bz + 0.5);
    }

    /**
     * 给调度器定位用的锚点（世界没加载时 {@code null}）。
     *
     * <p>Folia 的区域调度器必须拿着坐标才能知道往哪条线程排期，
     * 所以动画任务一律绑在机器脚下这个点上。</p>
     */
    public Location at() {
        World world = org.bukkit.Bukkit.getWorld(worldName);
        return world == null ? null : base(world);
    }

    /** 实际回收率（流水口径，和理论值对照用）。 */
    public double actualRtp() {
        return moneyIn <= 0 ? 0.0 : moneyOut / moneyIn;
    }

    public String tag() {
        return MachineManager.TAG_PREFIX + name;
    }

    /**
     * 交互判定框的水平尺寸（Interaction 的底面是正方形，x/z 同宽）。
     *
     * <p>取值 = 机器实际占地最长边 + 0.3 米。这个数不能凭感觉放大：判定框比模型大出来的每一厘米，
     * 玩家都能在四米开外隔空点到（实体交互距离本身就有 3 米）。所以贴着模型给，
     * 「站得够近」交给 {@link MachineManager#tooFarToUse} 单独判。</p>
     */
    public float hitWidth() {
        return switch (kind) {
            case SLOT -> 1.7f;              // 模型 1.53 x 0.97
            case ROULETTE -> 2.4f;          // 2 x 2
            case DERBY, BLACKJACK, POKER -> 4.3f;  // 3x4 / 4x2 / 4x3，长边 4 米
            default -> 3.3f;                // WHEEL / PLINKO：3 x 3
        };
    }

    /**
     * 判定框高度。统一 2.8 米、从锚点方块底面往上长。
     *
     * <p>玩家眼睛在 1.62 米。原来轮盘桌判定框只有 1.4 米高（0.3~1.7 米），
     * 平视时射线正好从框顶掠过 → 必须低头瞄桌面对准了才有反应，
     * 这就是「右键机器不弹，得站到特定位置」的根因。</p>
     */
    public float hitHeight() {
        return 2.8f;
    }

    /** 判定框中心离锚点底面的高度（取高度一半，让框从地面长起来）。 */
    public double hitOffsetY() {
        return hitHeight() / 2.0;
    }

    /**
     * 机器几何中心相对锚点格中心的本地偏移（格）。判定框和头顶悬浮字都要对准它：
     * 判定框偏了远端右键不到；悬浮字偏了，偶数格宽的机器（轮盘赌 2x2、21 点 4x2、扑克 4x3、
     * 鸭子 3x4）字就整体歪半格。锚点永远在边格，所以宽/深是偶数时这里必须给 ±0.5 的补正。
     */
    public float hitCentreX() {
        return switch (kind) {
            case ROULETTE, BLACKJACK, POKER -> 0.5f;
            default -> 0f;
        };
    }

    /** 同 {@link #hitCentreX()}，本地 +z 是机器正面方向。 */
    public float hitCentreZ() {
        return switch (kind) {
            case ROULETTE, BLACKJACK -> 0.5f;
            case DERBY -> -1.5f;        // 3 列 x 4 行，z 从 -3 到 0
            default -> 0f;
        };
    }
}
