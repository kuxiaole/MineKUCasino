package com.minevegascasino.plugin;

/**
 * 扑克桌的几何（机器像素坐标，锚点方块最小角起算，正面朝 +Z）。
 *
 * <p>数值如下，采用 {@code PokerLayout}：桌子 4x3 格、桌面 64 x 40 像素、
 * 桌布面 y=13.5、牌面 y=13.8。默认有 3 个座位，这里先把几何按 3 个座位摆好，
 * 单人模式只用正中间那个（{@link #SEAT_MIDDLE}），另外两个留给之后的多桌玩法。</p>
 */
public final class PokerLayout {

    /** 桌子 4 列 x 3 行。 */
    public static final int COLUMNS = 4;
    public static final int ROWS = 3;
    /** 座位数（默认 3 个）。 */
    public static final int SEATS = 3;
    /** 单人模式坐中间那个位置。 */
    public static final int SEAT_MIDDLE = 1;

    /** 桌布高度 / 牌面高度 / 每张牌叠起来的厚度。 */
    public static final double FELT_Y = 13.5;
    public static final double CARD_Y = 13.8;
    public static final double LAYER = 0.06;

    /** 三个座位的横向中心。 */
    public static final double[] SEAT_X = {17.0, 32.0, 47.0};
    /** 玩家底牌里两张牌各自相对座位中心的横向偏移。 */
    public static final double SEAT_CARD_DX = 2.9;
    /** 玩家底牌的前后位置（靠玩家这一侧）。 */
    public static final double SEAT_CARD_Z = 24.8;

    /** 五张公共牌的位置（桌子正中那一条）。 */
    public static final double[] BOARD_X = {18.0, 25.0, 32.0, 39.0, 46.0};
    public static final double BOARD_Z = 16.8;

    /** 庄家两张底牌的位置（靠庄家那一侧）。 */
    public static final double[] DEALER_SLOT_X = {28.2, 35.8};
    public static final double DEALER_Z = 9.4;

    /** 桌面进深（像素）。 */
    public static final double DEPTH = 40.0;

    /** 牌面朝向：所有牌横放 90°（按默认规则）。 */
    public static final double CARD_YAW = -Math.PI / 2.0;

    /** 发牌盒位置：桌面靠庄家那一侧的中间。 */
    public static final double SHOE_X = 32.0;
    public static final double SHOE_Y = 15.3;
    public static final double SHOE_Z = 3.4;

    private PokerLayout() {
    }

    /** 某个座位第 index 张底牌的牌心（index 0 左 / 1 右）。 */
    public static double[] seatCard(int seat, int index) {
        int s = clampSeat(seat);
        double x = SEAT_X[s] + (index == 0 ? -SEAT_CARD_DX : SEAT_CARD_DX);
        return new double[]{x, CARD_Y + LAYER * index, SEAT_CARD_Z};
    }

    /** 庄家第 index 张底牌（0 = 暗牌，1 = 明牌）。 */
    public static double[] dealerCard(int index) {
        double x = DEALER_SLOT_X[Math.max(0, Math.min(1, index))];
        return new double[]{x, CARD_Y + LAYER * index, DEALER_Z};
    }

    /** 第 index 张公共牌。 */
    public static double[] boardCard(int index) {
        int b = Math.max(0, Math.min(BOARD_X.length - 1, index));
        return new double[]{BOARD_X[b], CARD_Y + LAYER * index, BOARD_Z};
    }

    /** 发牌盒口（新牌从这里飞出来）。 */
    public static double[] shoe() {
        return new double[]{SHOE_X, SHOE_Y, SHOE_Z};
    }

    static int clampSeat(int seat) {
        return Math.max(0, Math.min(SEATS - 1, seat));
    }
}
