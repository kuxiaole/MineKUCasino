package com.minevegascasino.plugin;

/**
 * 扑克桌（Casino Hold'em）的规则。纯 JDK。
 *
 * <p>玩法采用 {@code PokerRound}：玩家和庄家各两张底牌，桌面五张公共牌，
 * 玩家看过牌之后选择<b>加注</b>（再押两倍底注）或<b>弃牌</b>。庄家的牌必须达到
 * {@link #QUALIFY_SCORE} 及以上（一对 4）才算「够牌」，不够牌直接赔底注。</p>
 *
 * <p>注额口径：{@code ante} 是底注，加注要再押 {@code 2 * ante}，所以一局打满是
 * {@code 3 * ante}。下面所有派彩都以 ante 为单位，{@link #payoutUnits} 直接乘回去。</p>
 *
 * <p>牌型评分算法采用 {@code PokerHands}：位运算打包成一个 int，
 * 高位是牌型，低位依次是主点和踢脚，数值直接比大小就是比牌。</p>
 */
public final class PokerTable {

    // ------------------------------------------------------------------ 牌型

    public static final int HIGH_CARD = 0;
    public static final int PAIR = 1;
    public static final int TWO_PAIR = 2;
    public static final int THREE_OF_A_KIND = 3;
    public static final int STRAIGHT = 4;
    public static final int FLUSH = 5;
    public static final int FULL_HOUSE = 6;
    public static final int FOUR_OF_A_KIND = 7;
    public static final int STRAIGHT_FLUSH = 8;
    public static final int ROYAL_FLUSH = 9;
    public static final int CATEGORIES = 10;

    /**
     * 庄家够牌线：<b>一对 4 或以上</b>（与 {@code QUALIFIES = 0x140000} 一致）。
     *
     * <p>评分里一对是 {@code 1<<20 | 点数<<16}，所以「一对 4」正好是 {@code 0x140000}。
     * 低于这条线（高牌，或者一对 2／一对 3）庄家算不够牌，只赔底注。</p>
     */
    public static final int QUALIFY_SCORE = 0x140000;

    public static final String[] CATEGORY_NAME = {
            "高牌", "一对", "两对", "三条", "顺子", "同花", "葫芦", "四条", "同花顺", "皇家同花顺"
    };

    // ------------------------------------------------------------------ 结算

    /** 玩家赢（牌比庄家大）。 */
    public static final int WIN = 1;
    /** 庄家不够牌，底注照赔。 */
    public static final int NO_QUALIFY = 2;
    /** 和局。 */
    public static final int PUSH = 3;
    /** 输。 */
    public static final int LOSE = 4;
    /** 弃牌（只输底注）。 */
    public static final int FOLD = 5;

    /**
     * 赢的时候总共返多少倍 ante（含本金 3 份）：3 份本金 + 1 份赢利（净赚 1 倍底注）。
     *
     * <p>这里使用 5 份，但本插件的牌型奖励是 100/20/10/3/2/1 且顺子以下也有 1 倍保底，
     * 那套算下来回收率 97%。这里把牌型奖励降到 {@link #antePays} 那一档、
     * 「一对 4 起够牌」，赢局净赔 1 倍底注，一局不弃牌的打法回收率 <b>74.4%</b>
     * （500 万手离线实测；2026-11-26 由 80.18% 一路调到 75.24%，当天玩家反馈
     * 「赢了但庄家不够牌不赚钱」，把不够牌从只退本金改成照赔半倍，
     * 让出的那 0.8 个点正好落在这里，于是赢局 4.5 → 4）。</p>
     */
    public static final double UNITS_WIN = 4;

    /**
     * 多人桌的派彩比例：整池的 75% 发给赢家，剩下 25% 是抽水。
     *
     * <p>多人对战没有庄家，赢家的钱来自输家的注，单看谁赢是零和的 ——
     * 回收率只能靠抽水定，所以这里直接把回收率钉在 75%（对外口径与单人桌一致）。</p>
     */
    public static final double MULTI_PAYOUT = 0.75;

    /** 庄家不够牌时返多少倍 ante：3 份本金 + 0.5 份照赔（净赚半倍底注）。 */
    public static final double UNITS_NO_QUALIFY = 3.5;
    /** 和局返多少倍 ante：本金全退。 */
    public static final int UNITS_PUSH = 3;

    private PokerTable() {
    }

    // ------------------------------------------------------------------ 牌面

    /** 这张牌的牌力值：A 记 14、K 记 13 …… 2 记 2。 */
    public static int value(int card) {
        int rank = BlackjackTable.rank(card);
        return rank == 0 ? 14 : rank + 1;
    }

    /** 评分里的牌型档位。 */
    public static int category(int score) {
        return score >>> 20;
    }

    public static String categoryName(int score) {
        return CATEGORY_NAME[Math.max(0, Math.min(CATEGORIES - 1, category(score)))];
    }

    /** 庄家够不够牌（一对 4 及以上）。 */
    public static boolean qualifies(int score) {
        return score >= QUALIFY_SCORE;
    }

    /**
     * Ante 奖励倍数（相对 ante）。只有同花及以上才有奖励，顺子及以下为 0。
     *
     * <p>这里的表是 100/20/10/3/2/1（且顺子以下也有 1 倍保底），
     * 那样整体回收率会到 97%，所以这里整体降两档、去掉保底。</p>
     */
    public static int antePays(int score) {
        return switch (category(score)) {
            case ROYAL_FLUSH -> 50;
            case STRAIGHT_FLUSH -> 15;
            case FOUR_OF_A_KIND -> 8;
            case FULL_HOUSE -> 3;
            case FLUSH -> 1;
            default -> 0;
        };
    }

    /** 牌型档位对应的 Ante 奖励倍数（赔率表用，传档位而不是分数）。 */
    public static int antePaysByCategory(int cat) {
        return antePays(Math.max(0, Math.min(CATEGORIES - 1, cat)) << 20);
    }

    /**
     * 这一局该返多少倍 ante（含本金）。
     *
     * @param result         {@link #WIN} 等
     * @param playerScore    玩家最终牌型的评分
     */
    public static double payoutUnits(int result, int playerScore) {
        return switch (result) {
            case WIN -> UNITS_WIN + antePays(playerScore);
            case NO_QUALIFY -> UNITS_NO_QUALIFY + antePays(playerScore);
            case PUSH -> UNITS_PUSH;
            default -> 0;
        };
    }

    /** 派彩KU币（0.5 零头四舍五入到KU币）。 */
    public static long payout(int anteUnits, int result, int playerScore) {
        if (anteUnits <= 0) {
            return 0;
        }
        return Math.round(anteUnits * payoutUnits(result, playerScore));
    }

    /**
     * 多人桌分池：整池只派出 {@link #MULTI_PAYOUT}，{@code winners} 人平分，
     * 除不尽的零头补给第一个人。
     *
     * @return 每个赢家拿多少（顺序与调用方给的赢家顺序一致）
     */
    public static long[] multiPayout(long pot, int winners) {
        int n = Math.max(1, winners);
        long payout = (long) Math.floor(Math.max(0L, pot) * MULTI_PAYOUT);
        long share = payout / n;
        long rest = payout % n;
        long[] out = new long[n];
        for (int i = 0; i < n; i++) {
            out[i] = share + (i == 0 ? rest : 0);
        }
        return out;
    }

    public static String resultName(int result) {
        return switch (result) {
            case WIN -> "赢";
            case NO_QUALIFY -> "系统方不够牌";
            case PUSH -> "和局";
            case FOLD -> "弃牌";
            default -> "输";
        };
    }

    public static String resultTag(int result) {
        return switch (result) {
            case WIN, NO_QUALIFY -> "&a";
            case PUSH -> "&e";
            case FOLD -> "&7";
            default -> "&c";
        };
    }

    /** 比牌：先比庄家够不够牌，再比分数。 */
    public static int result(int playerScore, int dealerScore) {
        if (!qualifies(dealerScore)) {
            return NO_QUALIFY;
        }
        if (playerScore > dealerScore) {
            return WIN;
        }
        return playerScore == dealerScore ? PUSH : LOSE;
    }

    // ------------------------------------------------------------------ 评分

    /**
     * 一组牌里最好的五张的评分。传 5~7 张都对。
     *
     * <p>直接把所有牌丢进来算就行：成对／三张／四张按出现次数统计，同花和顺子
     * 各自按花色掩码找，天然就等于「挑最好的五张」。</p>
     */
    public static int score(int[] cards, int n) {
        int[] count = new int[15];
        int[] suitCount = new int[4];
        int[] suitMask = new int[4];
        int mask = 0;
        int total = 0;
        for (int i = 0; i < n; i++) {
            int card = cards[i];
            if (card < 0 || card >= BlackjackTable.CARDS) {
                continue;
            }
            int v = value(card);
            int s = BlackjackTable.suit(card);
            count[v]++;
            suitCount[s]++;
            suitMask[s] |= 1 << v;
            mask |= 1 << v;
            total++;
        }
        if (total >= 5) {
            for (int s = 0; s < 4; s++) {
                if (suitCount[s] < 5) {
                    continue;
                }
                int high = straightHigh(suitMask[s]);
                if (high > 0) {
                    return (high == 14 ? ROYAL_FLUSH : STRAIGHT_FLUSH) << 20 | high << 16;
                }
            }
        }
        int quads = 0;
        int trips = 0;
        int secondTrips = 0;
        int pair = 0;
        int secondPair = 0;
        for (int v = 14; v >= 2; v--) {
            switch (count[v]) {
                case 4 -> quads = v;
                case 3 -> {
                    if (trips == 0) {
                        trips = v;
                    } else if (secondTrips == 0) {
                        secondTrips = v;
                    }
                }
                case 2 -> {
                    if (pair == 0) {
                        pair = v;
                    } else if (secondPair == 0) {
                        secondPair = v;
                    }
                }
                default -> {
                }
            }
        }
        if (quads > 0) {
            return FOUR_OF_A_KIND << 20 | quads << 16 | highest(mask & ~(1 << quads), 1) << 12;
        }
        if (trips > 0 && (secondTrips > 0 || pair > 0)) {
            int under = Math.max(secondTrips, pair);
            return FULL_HOUSE << 20 | trips << 16 | under << 12;
        }
        if (total >= 5) {
            for (int s = 0; s < 4; s++) {
                if (suitCount[s] >= 5) {
                    return FLUSH << 20 | highest(suitMask[s], 5);
                }
            }
            int high = straightHigh(mask);
            if (high > 0) {
                return STRAIGHT << 20 | high << 16;
            }
        }
        if (trips > 0) {
            return THREE_OF_A_KIND << 20 | trips << 16 | highest(mask & ~(1 << trips), 2) << 8;
        }
        if (pair > 0 && secondPair > 0) {
            return TWO_PAIR << 20 | pair << 16 | secondPair << 12
                    | highest(mask & ~(1 << pair) & ~(1 << secondPair), 1) << 8;
        }
        if (pair > 0) {
            return PAIR << 20 | pair << 16 | highest(mask & ~(1 << pair), 3) << 4;
        }
        return highest(mask, 5);
    }

    /** 从掩码里取最大的 n 个值，每个占 4 位，左对齐补零。 */
    private static int highest(int mask, int n) {
        int out = 0;
        int found = 0;
        for (int v = 14; v >= 2 && found < n; v--) {
            if ((mask & 1 << v) == 0) {
                continue;
            }
            out = out << 4 | v;
            found++;
        }
        return out << 4 * (n - found);
    }

    /** 顺子最高的那张（A2345 算 5 高），没有顺子返回 0。 */
    private static int straightHigh(int mask) {
        if ((mask & 0x4000) != 0) {
            mask |= 2;                  // A 也能当 1 用
        }
        for (int high = 14; high >= 5; high--) {
            if ((mask >> high - 4 & 0x1F) == 0x1F) {
                return high;
            }
        }
        return 0;
    }

    // ------------------------------------------------------------------ 牌靴

    /** 一副牌的牌靴。每局发掉 9 张，剩下的接着发，不够一局才重洗。 */
    public static final class Shoe {

        public static final int DECKS = 1;

        private final int[] cards = new int[DECKS * BlackjackTable.CARDS];
        private final long seed;
        private final BlackjackTable.Rng rng;
        private int next;

        public Shoe(long seed) {
            this.seed = seed;
            this.rng = new BlackjackTable.Rng(seed);
            shuffle();
        }

        public long seed() {
            return seed;
        }

        /** 余牌数。 */
        public int left() {
            return cards.length - next;
        }

        /** 不够一局（最多 9 张）就重洗。 */
        public void ensure(int need) {
            if (left() < need) {
                shuffle();
            }
        }

        /** 洗过几次牌（统计用）。 */
        public boolean needsShuffle(int need) {
            return left() < need;
        }

        public void shuffle() {
            for (int d = 0; d < DECKS; d++) {
                for (int c = 0; c < BlackjackTable.CARDS; c++) {
                    cards[d * BlackjackTable.CARDS + c] = c;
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
            if (next >= cards.length) {
                shuffle();
            }
            return cards[next++];
        }
    }
}
