package com.minevegascasino.plugin;

import java.util.Random;

/** Configured three-reel strips and ordered payout table. */
public final class SlotMachineGame {

    public static final int SEVEN = 0;
    public static final int DIAMOND = 1;
    public static final int BAR = 2;
    public static final int BELL = 3;
    public static final int LEMON = 4;
    public static final int CHERRY = 5;
    public static final int SYMBOLS = 6;
    public static final int FACES = 8;

    private static final int[][] STRIPS = {
            {SEVEN, CHERRY, BELL, LEMON, BAR, CHERRY, DIAMOND, LEMON},
            {SEVEN, LEMON, DIAMOND, CHERRY, BELL, LEMON, BAR, CHERRY},
            {SEVEN, CHERRY, BAR, LEMON, DIAMOND, CHERRY, BELL, LEMON}
    };

    public static final Row[] PAYTABLE = {
            new Row(SEVEN, SEVEN, SEVEN, 100, "777"),
            new Row(DIAMOND, DIAMOND, DIAMOND, 30, "钻石三连"),
            new Row(BAR, BAR, BAR, 15, "BAR 三连"),
            new Row(BELL, BELL, BELL, 10, "铃铛三连"),
            new Row(LEMON, LEMON, LEMON, 6, "柠檬三连"),
            new Row(CHERRY, CHERRY, CHERRY, 4, "樱桃三连"),
            new Row(CHERRY, CHERRY, -1, 3, "双樱桃"),
            new Row(CHERRY, -1, -1, 2, "单樱桃")
    };

    private static final String[] NAMES = {"7", "钻石", "BAR", "铃铛", "柠檬", "樱桃"};
    private static final Weights WEIGHTS = calculateWeights();
    private static final double OUTCOMES = FACES * FACES * FACES;

    private SlotMachineGame() {
    }

    public static String symbolName(int symbol) {
        return NAMES[Math.floorMod(symbol, SYMBOLS)];
    }

    public static int symbolAt(int reel, int stop) {
        return STRIPS[Math.floorMod(reel, 3)][Math.floorMod(stop, FACES)];
    }

    public static Spin spin(Random random) {
        return spin(random, 1.0);
    }

    public static Spin spin(Random random, double jackpotChance) {
        return spin(random, jackpotChance, 1.0);
    }

    /** Retain each winning line independently; rejected wins become real losing stops. */
    public static Spin spin(Random random, double jackpotChance, double prizeChance) {
        int[] stops = {random.nextInt(FACES), random.nextInt(FACES), random.nextInt(FACES)};
        Spin spin = at(stops);
        if (spin.multiplier() == 0) return spin;
        double chance = clampChance(spin.row().multiplier == 100 ? jackpotChance : prizeChance);
        if (chance == 1.0 || random.nextDouble() < chance) return spin;

        // Only choose first-reel stops that lose, so rejected wins cannot create another prize.
        int[] losingStops = new int[FACES];
        int count = 0;
        for (int stop = 0; stop < FACES; stop++) {
            if (evaluate(symbolAt(0, stop), symbolAt(1, stops[1]), symbolAt(2, stops[2])).multiplier == 0) {
                losingStops[count++] = stop;
            }
        }
        stops[0] = losingStops[random.nextInt(count)];
        return at(stops);
    }

    /** Create a deterministic triple for the administrator's one-shot test command. */
    public static Spin forcedTriple(int symbol) {
        for (int a = 0; a < FACES; a++) {
            for (int b = 0; b < FACES; b++) {
                for (int c = 0; c < FACES; c++) {
                    if (symbolAt(0, a) == symbol && symbolAt(1, b) == symbol
                            && symbolAt(2, c) == symbol) {
                        return at(new int[]{a, b, c});
                    }
                }
            }
        }
        throw new IllegalArgumentException("Unknown slot symbol: " + symbol);
    }

    public static Spin at(int[] stops) {
        if (stops.length != 3) {
            throw new IllegalArgumentException("A slot result needs three stops");
        }
        int[] safeStops = new int[3];
        int[] symbols = new int[3];
        for (int reel = 0; reel < 3; reel++) {
            safeStops[reel] = Math.floorMod(stops[reel], FACES);
            symbols[reel] = symbolAt(reel, safeStops[reel]);
        }
        Row row = evaluate(symbols[0], symbols[1], symbols[2]);
        return new Spin(safeStops, symbols, row);
    }

    public static Row evaluate(int a, int b, int c) {
        for (Row row : PAYTABLE) {
            if (row.fits(a, b, c)) {
                return row;
            }
        }
        return Row.LOSS;
    }

    public static double returnRate() {
        return returnRate(1.0);
    }

    public static double returnRate(double jackpotChance) {
        return returnRate(jackpotChance, 1.0);
    }

    public static double returnRate(double jackpotChance, double prizeChance) {
        return (WEIGHTS.jackpotPayout * clampChance(jackpotChance)
                + WEIGHTS.otherPayout * clampChance(prizeChance)) / OUTCOMES;
    }

    public static double hitRate() {
        return hitRate(1.0);
    }

    public static double hitRate(double jackpotChance) {
        return hitRate(jackpotChance, 1.0);
    }

    public static double hitRate(double jackpotChance, double prizeChance) {
        return (WEIGHTS.jackpotHits * clampChance(jackpotChance)
                + WEIGHTS.otherHits * clampChance(prizeChance)) / OUTCOMES;
    }

    public static double tripleRate() {
        return tripleRate(1.0);
    }

    public static double tripleRate(double jackpotChance) {
        return tripleRate(jackpotChance, 1.0);
    }

    public static double tripleRate(double jackpotChance, double prizeChance) {
        return (WEIGHTS.jackpotTriples * clampChance(jackpotChance)
                + WEIGHTS.otherTriples * clampChance(prizeChance)) / OUTCOMES;
    }

    /** Probability of one exclusive payout line, after ordered matching and retention. */
    public static double probability(Row row, double jackpotChance, double prizeChance) {
        if (row.multiplier() == 0) return 1.0 - hitRate(jackpotChance, prizeChance);
        for (int i = 0; i < PAYTABLE.length; i++) {
            if (PAYTABLE[i].equals(row)) {
                double retention = row.multiplier() == 100 ? jackpotChance : prizeChance;
                return WEIGHTS.rowHits[i] * clampChance(retention) / OUTCOMES;
            }
        }
        return 0.0;
    }

    /** Enumerate the fixed strip/paytable once, rather than on every GUI or odds request. */
    private static Weights calculateWeights() {
        int jackpotPayout = 0, otherPayout = 0, jackpotHits = 0, otherHits = 0;
        int jackpotTriples = 0, otherTriples = 0;
        int[] rowHits = new int[PAYTABLE.length];
        for (int a = 0; a < FACES; a++) {
            for (int b = 0; b < FACES; b++) {
                for (int c = 0; c < FACES; c++) {
                    int x = symbolAt(0, a);
                    int y = symbolAt(1, b);
                    int z = symbolAt(2, c);
                    Row row = evaluate(x, y, z);
                    int multiplier = row.multiplier;
                    for (int i = 0; i < PAYTABLE.length; i++) {
                        if (PAYTABLE[i].equals(row)) { rowHits[i]++; break; }
                    }
                    if (multiplier == 100) {
                        jackpotPayout += multiplier;
                        jackpotHits++;
                    } else if (multiplier > 0) {
                        otherPayout += multiplier;
                        otherHits++;
                    }
                    if (x == y && x == z) {
                        if (x == SEVEN) jackpotTriples++;
                        else otherTriples++;
                    }
                }
            }
        }
        return new Weights(jackpotPayout, otherPayout, jackpotHits, otherHits,
                jackpotTriples, otherTriples, rowHits);
    }

    private record Weights(int jackpotPayout, int otherPayout, int jackpotHits, int otherHits,
                           int jackpotTriples, int otherTriples, int[] rowHits) {}

    private static double clampChance(double chance) {
        return Double.isNaN(chance) || Double.isInfinite(chance)
                ? 1.0 : Math.max(0.0, Math.min(1.0, chance));
    }

    public static double tripleMultiplier(int symbol) {
        return evaluate(symbol, symbol, symbol).multiplier;
    }

    public static int kindOf(double multiplier) {
        if (multiplier >= 100) return 4;
        if (multiplier >= 15) return 3;
        if (multiplier >= 2) return 2;
        if (multiplier == 1) return 1;
        return 0;
    }

    public record Row(int a, int b, int c, int multiplier, String label) {
        private static final Row LOSS = new Row(-1, -1, -1, 0, "空转");

        boolean fits(int x, int y, int z) {
            return (a < 0 || a == x) && (b < 0 || b == y) && (c < 0 || c == z);
        }

        public static Row loss() {
            return LOSS;
        }

        public String pattern() {
            return patternPart(a) + " · " + patternPart(b) + " · " + patternPart(c);
        }

        private static String patternPart(int symbol) {
            return symbol < 0 ? "任意" : symbolName(symbol);
        }
    }

    public record Spin(int[] stops, int[] symbols, Row row) {
        public Spin {
            stops = stops.clone();
            symbols = symbols.clone();
        }

        @Override
        public int[] stops() {
            return stops.clone();
        }

        @Override
        public int[] symbols() {
            return symbols.clone();
        }

        public double multiplier() {
            return row.multiplier;
        }
    }
}
