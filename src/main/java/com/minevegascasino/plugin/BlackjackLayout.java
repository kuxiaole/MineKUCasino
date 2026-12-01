package com.minevegascasino.plugin;

/**
 * 21 点桌的几何（机器像素坐标，锚点方块最小角起算，正面朝 +Z）。
 *
 * <p>数值如下，采用 {@code BlackjackLayout}：桌子 4x2 格、桌布面 y=13.5、牌面 y=13.8、
 * 牌靴在 (50.5, 15.3, 3.0)。默认最多 5 个座位围成一道弧；这里只放<b>正对玩家那一个座位</b>
 * （默认角度 90° 的那个），牌桌本身够大，视觉上是一个人坐庄家的正对面。</p>
 */
public final class BlackjackLayout {

    /** 桌子 4 列 x 2 行。 */
    public static final int COLUMNS = 4;
    public static final int ROWS = 2;

    /** 桌布高度 / 牌面高度 / 每张牌叠起来的厚度。 */
    public static final double FELT_Y = 13.5;
    public static final double CARD_Y = 13.8;
    public static final double LAYER = 0.06;

    /** 庄家的牌位（前两张固定，之后往右排）。 */
    public static final double[] DEALER_SLOT_X = {28.2, 35.8};
    public static final double DEALER_Z = 9.4;
    public static final double DEALER_FAN_START = 41.2;
    public static final double DEALER_FAN = 3.4;

    /** 牌靴（发牌盒）与筹码盘。 */
    public static final double SHOE_X = 50.5;
    public static final double SHOE_Z = 3.0;
    public static final double SHOE_Y = 15.3;
    public static final double TRAY_X = 32.0;
    public static final double TRAY_Z = 3.4;

    /** 玩家座位：正对庄家，牌从座位基准点往右展开。 */
    public static final double SEAT_X = 32.0;
    public static final double SEAT_Z = 16.7;
    /** 相邻两张牌的水平间距。 */
    public static final double FAN = 3.0;

    private BlackjackLayout() {
    }

    /** 玩家第 index 张牌的牌心。 */
    public static double[] playerCard(int index) {
        return new double[]{SEAT_X + (index - 0.5) * FAN, CARD_Y + LAYER * index, SEAT_Z};
    }

    /** 庄家第 index 张牌的牌心。 */
    public static double[] dealerCard(int index) {
        double x = index < 2
                ? DEALER_SLOT_X[index]
                : DEALER_FAN_START + DEALER_FAN * (index - 2);
        return new double[]{x, CARD_Y + LAYER * index, DEALER_Z};
    }

    public static double[] card(boolean toDealer, int index) {
        return toDealer ? dealerCard(index) : playerCard(index);
    }

    /** 牌靴口（新牌从这里飞出来）。 */
    public static double[] shoe() {
        return new double[]{SHOE_X, SHOE_Y, SHOE_Z};
    }
}
