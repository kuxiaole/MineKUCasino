package com.minevegascasino.plugin;

/**
 * 21 点的规则。纯 JDK。
 *
 * <p>按默认规则的部分：6 副牌、庄家 17 点停（软 17 也停）、黑杰克对黑杰克是和局、
 * 爆牌直接输、加倍只能在前两张牌时用。</p>
 *
 * <p>普通胜返还 2 倍，黑杰克返还 2.5 倍，和局返还 1 倍，与默认规则一致。</p>
 */
public final class BlackjackTable {

    /** 牌靴 6 副。 */
    public static final int DECKS = 6;
    /** 牌号 = 花色 * 13 + 点数（0 = A、1..9 = 2..10、10..12 = J/Q/K）。 */
    public static final int CARDS = 52;

    /** 普通赢的派彩倍数（含本金）。 */
    public static final double MULT_WIN = 2.0;
    /** 天生 21 点（两张牌）的派彩倍数（含本金）。 */
    public static final double MULT_NATURAL = 2.5;
    /** 和局退回本金。 */
    public static final double MULT_PUSH = 1.0;

    /** 结果。 */
    public static final int LOSE = 0;
    public static final int PUSH = 1;
    public static final int WIN = 2;
    public static final int NATURAL = 3;

    /** 庄家停牌线。 */
    public static final int DEALER_STAND = 17;

    private BlackjackTable() {
    }

    public static int rank(int card) {
        return Math.floorMod(card, 13);
    }

    public static int suit(int card) {
        return Math.floorMod(card, CARDS) / 13;
    }

    /** 这张牌的点数：A 记 11（超了再按 1 算），J/Q/K 记 10。 */
    public static int points(int card) {
        int r = rank(card);
        if (r == 0) {
            return 11;
        }
        return Math.min(r + 1, 10);
    }

    /**
     * 一手牌的点数：A 先按 11 算，超 21 就逐个降成 1。
     *
     * @return 最接近 21 且不超过的值（爆牌时会大于 21）
     */
    public static int total(int[] cards, int n) {
        int sum = 0;
        int aces = 0;
        for (int i = 0; i < n; i++) {
            int p = points(cards[i]);
            sum += p;
            if (p == 11) {
                aces++;
            }
        }
        while (sum > 21 && aces > 0) {
            sum -= 10;
            aces--;
        }
        return sum;
    }

    /** 手上还有没有当 11 算的 A（软牌）。 */
    public static boolean soft(int[] cards, int n) {
        int sum = 0;
        int aces = 0;
        for (int i = 0; i < n; i++) {
            int p = points(cards[i]);
            sum += p;
            if (p == 11) {
                aces++;
            }
        }
        while (sum > 21 && aces > 0) {
            sum -= 10;
            aces--;
        }
        return aces > 0;
    }

    /** 两张牌就是 21 点。 */
    public static boolean blackjack(int[] cards, int n) {
        return n == 2 && total(cards, n) == 21;
    }

    public static boolean bust(int[] cards, int n) {
        return total(cards, n) > 21;
    }

    /** 庄家还要不要牌：17 点（含软 17）就停。 */
    public static boolean dealerHits(int[] cards, int n) {
        return total(cards, n) < DEALER_STAND;
    }

    /**
     * 比牌。庄家的对子（黑杰克）在 {@code dealerNatural} 里单独传，因为庄家的暗牌在
     * 玩家回合时还没翻开。
     */
    public static int result(int[] player, int pn, int[] dealer, int dn) {
        int p = total(player, pn);
        int d = total(dealer, dn);
        boolean pb = blackjack(player, pn);
        boolean db = blackjack(dealer, dn);
        if (p > 21) {
            return LOSE;
        }
        if (pb && db) {
            return PUSH;
        }
        if (pb) {
            return NATURAL;
        }
        if (db) {
            return LOSE;
        }
        if (d > 21) {
            return WIN;
        }
        if (p > d) {
            return WIN;
        }
        return p == d ? PUSH : LOSE;
    }

    public static double multiplier(int result) {
        return switch (result) {
            case NATURAL -> MULT_NATURAL;
            case WIN -> MULT_WIN;
            case PUSH -> MULT_PUSH;
            default -> 0.0;
        };
    }

    public static long payout(int bet, int result) {
        if (bet <= 0) {
            return 0;
        }
        return Math.round(bet * multiplier(result));
    }

    public static String resultName(int result) {
        return switch (result) {
            case NATURAL -> "黑杰克";
            case WIN -> "赢";
            case PUSH -> "和局";
            default -> "输";
        };
    }

    public static String resultTag(int result) {
        return switch (result) {
            case NATURAL -> "&6";
            case WIN -> "&a";
            case PUSH -> "&e";
            default -> "&c";
        };
    }

    // ------------------------------------------------------------------ 牌面文字

    private static final String[] RANK_NAME = {
            "A", "2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K"
    };
    private static final String[] SUIT_NAME = {"♠", "♥", "♦", "♣"};
    private static final String[] SUIT_TAG = {"&f", "&c", "&c", "&f"};

    /** 例如 {@code ♠A}（带颜色）。 */
    public static String cardName(int card) {
        return SUIT_TAG[suit(card)] + SUIT_NAME[suit(card)] + RANK_NAME[rank(card)];
    }

    /** 一手牌的文字，例如 {@code ♠A ♥7}。 */
    public static String handName(int[] cards, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(cardName(cards[i]));
        }
        return sb.toString();
    }

    /** 点数文字：软牌写成 {@code 17（软）}。 */
    public static String totalName(int[] cards, int n) {
        int t = total(cards, n);
        if (t > 21) {
            return "&c爆牌 " + t;
        }
        return (soft(cards, n) ? "&b" : "&f") + t + (soft(cards, n) ? "&7（软）" : "");
    }

    // ------------------------------------------------------------------ 牌靴

    /**
     * 一副 6 副牌的牌靴。洗牌用 splitmix64，同一个 seed 必然洗出同一副牌 ——
     * 离线仿真和线上跑的是同一套逻辑，可以逐张对账。
     */
    public static final class Shoe {

        private final int[] cards = new int[DECKS * CARDS];
        private final long seed;
        /** 洗牌用的随机源一直推进：重洗时才不会每次都洗出同一副牌。 */
        private final Rng rng;
        private int next;
        /** 调试用：临时顶到牌靴最上面的几张牌。 */
        private int[] forced = new int[0];
        private int forcedNext;

        public Shoe(long seed) {
            this.seed = seed;
            this.rng = new Rng(seed);
            shuffle();
        }

        public long seed() {
            return seed;
        }

        /** 余牌数。 */
        public int left() {
            return cards.length - next;
        }

        /** 不够一次完整回合（最多 2 + 8 张）就重新洗。 */
        public void ensure(int need) {
            if (left() < need) {
                shuffle();
            }
        }

        private void shuffle() {
            for (int d = 0; d < DECKS; d++) {
                for (int c = 0; c < CARDS; c++) {
                    cards[d * CARDS + c] = c;
                }
            }
            for (int i = cards.length - 1; i > 0; i--) {
                int j = rng.below(i + 1);
                int swap = cards[i];
                cards[i] = cards[j];
                cards[j] = swap;
            }
            next = 0;
        }

        public int draw() {
            // 调试指定的牌先发，发完自动回落到正常牌靴
            if (forcedNext < forced.length) {
                return forced[forcedNext++];
            }
            if (next >= cards.length) {
                shuffle();
            }
            return cards[next++];
        }

        /** 调试用：把接下来要发的牌按顺序顶到最上面（不影响洗牌进度）。 */
        public void forceNext(int... first) {
            this.forced = first == null ? new int[0] : first.clone();
            this.forcedNext = 0;
        }
    }

    /** splitmix64，和轮盘 / 弹珠机用同一套。 */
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
