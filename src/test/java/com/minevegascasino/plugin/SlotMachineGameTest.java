package com.minevegascasino.plugin;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class SlotMachineGameTest {

    @Test
    void configuredStripsAndPayoutLinesArePreserved() {
        assertEquals(SlotMachineGame.SEVEN, SlotMachineGame.symbolAt(0, 0));
        assertEquals(SlotMachineGame.CHERRY, SlotMachineGame.symbolAt(0, 1));
        assertEquals(SlotMachineGame.DIAMOND, SlotMachineGame.symbolAt(1, 2));
        assertEquals(SlotMachineGame.LEMON, SlotMachineGame.symbolAt(2, 7));

        assertEquals(100, SlotMachineGame.evaluate(0, 0, 0).multiplier());
        assertEquals(30, SlotMachineGame.evaluate(1, 1, 1).multiplier());
        assertEquals(15, SlotMachineGame.evaluate(2, 2, 2).multiplier());
        assertEquals(10, SlotMachineGame.evaluate(3, 3, 3).multiplier());
        assertEquals(6, SlotMachineGame.evaluate(4, 4, 4).multiplier());
        assertEquals(4, SlotMachineGame.evaluate(5, 5, 5).multiplier());
        assertEquals(3, SlotMachineGame.evaluate(5, 5, 1).multiplier());
        assertEquals(2, SlotMachineGame.evaluate(5, 1, 1).multiplier());
        assertEquals(0, SlotMachineGame.evaluate(1, 1, 5).multiplier());
    }

    @Test
    void exactEnumeratedRatesMatchTheConfiguredOutcomes() {
        assertEquals(499.0 / 512.0, SlotMachineGame.returnRate(), 1e-12);
        assertEquals(140.0 / 512.0, SlotMachineGame.hitRate(), 1e-12);
        assertEquals(20.0 / 512.0, SlotMachineGame.tripleRate(), 1e-12);
    }

    @Test
    void jackpotChanceScalesOnlyThe777Outcome() {
        double chance = 1.0 / 3.0;
        assertEquals((399.0 + 100.0 * chance) / 512.0,
                SlotMachineGame.returnRate(chance), 1e-12);
        assertEquals((139.0 + chance) / 512.0,
                SlotMachineGame.hitRate(chance), 1e-12);
        assertEquals((19.0 + chance) / 512.0,
                SlotMachineGame.tripleRate(chance), 1e-12);
    }

    @Test
    void ordinaryPrizesAreReducedByOneQuarterWhile777KeepsItsOwnChance() {
        double jackpot = 1.0 / 3.0;
        assertEquals((399.0 * 0.75 + 100.0 * jackpot) / 512.0,
                SlotMachineGame.returnRate(jackpot, 0.75), 1e-12);
        assertEquals((139.0 * 0.75 + jackpot) / 512.0,
                SlotMachineGame.hitRate(jackpot, 0.75), 1e-12);
        assertEquals((19.0 * 0.75 + jackpot) / 512.0,
                SlotMachineGame.tripleRate(jackpot, 0.75), 1e-12);
        assertEquals(100.0 / 512.0, SlotMachineGame.returnRate(1.0, 0.0), 1e-12);
        assertEquals(1.0 / 512.0, SlotMachineGame.hitRate(1.0, 0.0), 1e-12);
        assertEquals(1.0 / 512.0, SlotMachineGame.tripleRate(1.0, 0.0), 1e-12);
    }

    @Test
    void precomputedRatesMatchFullEnumerationAcrossChanceInputs() {
        double[] inputs = {-1.0, 0.0, 0.125, 1.0 / 3.0, 0.75, 1.0, 2.0,
                Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
        for (double jackpotInput : inputs) {
            for (double prizeInput : inputs) {
                double jackpot = clamped(jackpotInput), prize = clamped(prizeInput);
                double payout = 0, hits = 0, triples = 0;
                for (int a = 0; a < 8; a++) {
                    for (int b = 0; b < 8; b++) {
                        for (int c = 0; c < 8; c++) {
                            var spin = SlotMachineGame.at(new int[]{a, b, c});
                            double chance = spin.multiplier() == 100 ? jackpot : prize;
                            payout += spin.multiplier() * chance;
                            if (spin.multiplier() > 0) hits += chance;
                            int[] symbols = spin.symbols();
                            if (symbols[0] == symbols[1] && symbols[1] == symbols[2]) triples += chance;
                        }
                    }
                }
                assertEquals(payout / 512.0, SlotMachineGame.returnRate(jackpotInput, prizeInput), 1e-12);
                assertEquals(hits / 512.0, SlotMachineGame.hitRate(jackpotInput, prizeInput), 1e-12);
                assertEquals(triples / 512.0, SlotMachineGame.tripleRate(jackpotInput, prizeInput), 1e-12);
            }
        }
    }

    private static double clamped(double chance) {
        return Double.isFinite(chance) ? Math.max(0.0, Math.min(1.0, chance)) : 1.0;
    }

    @Test
    void everyPaylineRetainsItsOwnWeightAndRejectedWinsDisplayRealLosses() {
        int[] originalCounts = new int[SlotMachineGame.PAYTABLE.length];
        int[] retainedCounts = new int[SlotMachineGame.PAYTABLE.length];
        for (int a = 0; a < SlotMachineGame.FACES; a++) {
            for (int b = 0; b < SlotMachineGame.FACES; b++) {
                for (int c = 0; c < SlotMachineGame.FACES; c++) {
                    SlotMachineGame.Spin original = SlotMachineGame.at(new int[]{a, b, c});
                    int row = -1;
                    for (int i = 0; i < originalCounts.length; i++) {
                        if (original.row().equals(SlotMachineGame.PAYTABLE[i])) {
                            row = i;
                            originalCounts[i]++;
                            break;
                        }
                    }
                    for (int gate = 0; gate < 4; gate++) {
                        // Test every possible fallback first-reel choice, not just one RNG seed.
                        for (int fallback = 0; fallback < SlotMachineGame.FACES; fallback++) {
                            Random random = new FixedSpinRandom(a, b, c, (gate + 0.5) / 4.0, fallback);
                            SlotMachineGame.Spin actual = SlotMachineGame.spin(random, 0.5, 0.75);
                            boolean retained = row >= 0 && gate < (row == 0 ? 2 : 3);
                            assertEquals(retained ? original.row() : SlotMachineGame.Row.loss(), actual.row());
                            assertEquals(SlotMachineGame.at(actual.stops()).row(), actual.row());
                            if (retained && fallback == 0) retainedCounts[row]++;
                        }
                    }
                }
            }
        }
        for (int i = 0; i < originalCounts.length; i++) {
            assertEquals(originalCounts[i] * (i == 0 ? 2 : 3), retainedCounts[i],
                    SlotMachineGame.PAYTABLE[i].label());
        }
    }

    private static final class FixedSpinRandom extends Random {
        private final int[] stops;
        private final double gate;
        private final int fallback;
        private int index;

        FixedSpinRandom(int a, int b, int c, double gate, int fallback) {
            this.stops = new int[]{a, b, c};
            this.gate = gate;
            this.fallback = fallback;
        }

        @Override
        public int nextInt(int bound) {
            return index < stops.length ? stops[index++] : Math.floorMod(fallback, bound);
        }

        @Override
        public double nextDouble() {
            return gate;
        }
    }

    @Test
    void reducedJackpotNeverProduces777WhenTheChanceIsZero() {
        for (int i = 0; i < 200; i++) {
            int[] symbols = SlotMachineGame.spin(new Random(i), 0.0).symbols();
            assertFalse(symbols[0] == SlotMachineGame.SEVEN
                    && symbols[1] == SlotMachineGame.SEVEN
                    && symbols[2] == SlotMachineGame.SEVEN);
        }
    }

    @Test
    void debugTripleUsesARealStopOnEachReel() {
        for (int symbol = 0; symbol < SlotMachineGame.SYMBOLS; symbol++) {
            SlotMachineGame.Spin spin = SlotMachineGame.forcedTriple(symbol);
            int[] stops = spin.stops();
            assertEquals(symbol, SlotMachineGame.symbolAt(0, stops[0]));
            assertEquals(symbol, SlotMachineGame.symbolAt(1, stops[1]));
            assertEquals(symbol, SlotMachineGame.symbolAt(2, stops[2]));
            assertNotNull(spin.row());
        }
    }
}
