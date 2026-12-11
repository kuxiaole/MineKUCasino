package com.minevegascasino.plugin;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OddsDisclosureTest {
    private static final double EPS = 1e-12;

    @Test
    void slotRowsAreExclusiveAndAgreeWithEveryOneOfThe512Stops() {
        Map<SlotMachineGame.Row, Integer> counts = new HashMap<>();
        for (int a = 0; a < 8; a++) {
            for (int b = 0; b < 8; b++) {
                for (int c = 0; c < 8; c++) {
                    counts.merge(SlotMachineGame.at(new int[]{a, b, c}).row(), 1, Integer::sum);
                }
            }
        }
        assertEquals(8, counts.get(SlotMachineGame.PAYTABLE[5]));
        assertEquals(24, counts.get(SlotMachineGame.PAYTABLE[6]));
        assertEquals(96, counts.get(SlotMachineGame.PAYTABLE[7]));
        for (double jackpot : new double[]{0, 1.0 / 3, 1}) {
            for (double other : new double[]{0, 0.75, 1}) {
                SlotConfig cfg = new SlotConfig();
                cfg.slotJackpotChance = jackpot;
                cfg.slotPrizeChance = other;
                OddsDisclosure.Page page = OddsDisclosure.page(Machine.Kind.SLOT, cfg, 10_000);
                for (int i = 0; i < SlotMachineGame.PAYTABLE.length; i++) {
                    SlotMachineGame.Row row = SlotMachineGame.PAYTABLE[i];
                    double expected = counts.get(row) / 512.0 * (i == 0 ? jackpot : other);
                    assertEquals(expected, page.outcomes().get(i).probability(), EPS);
                }
                assertEquals(1, sum(page), EPS);
                assertEquals(SlotMachineGame.returnRate(jackpot, other),
                        OddsDisclosure.returnRate(page.outcomes(), 10_000), EPS);
            }
        }
    }

    @Test
    void weightedWheelDisclosureUsesCurrentDivisorAndRealRoundedSettlement() {
        SlotConfig cfg = new SlotConfig();
        for (int divisor : new int[]{4, 8, 100}) {
            cfg.wheelDivisor = divisor;
            for (int bet : new int[]{1, 10, 50, 10_000}) {
                OddsDisclosure.Page page = OddsDisclosure.page(Machine.Kind.WHEEL, cfg, bet);
                assertEquals(16, page.outcomes().size());
                assertEquals(1, sum(page), EPS);
                double expected = 0;
                for (int s = 0; s < WheelTable.SEGMENTS; s++) {
                    long actual = WheelTable.payout(bet, s, divisor);
                    assertEquals(actual, page.outcomes().get(s).payout());
                    expected += WheelTable.weight(s) / 64.0 * actual / bet;
                }
                assertEquals(expected, OddsDisclosure.returnRate(page.outcomes(), bet), EPS);
            }
        }
        cfg.wheelDivisor = 4;
        assertEquals(0.9765625, OddsDisclosure.returnRate(
                OddsDisclosure.page(Machine.Kind.WHEEL, cfg, 100).outcomes(), 100), EPS);
    }

    @Test
    void plinkoDisclosureEnumeratesAll256PathsAndIncludesHalfUnitRounding() {
        int[] counts = new int[9];
        for (int path = 0; path < 256; path++) counts[Integer.bitCount(path)]++;
        for (int bet : new int[]{10, 50, 100, 10_000}) {
            OddsDisclosure.Page page = OddsDisclosure.page(Machine.Kind.PLINKO, new SlotConfig(), bet);
            assertEquals(1, sum(page), EPS);
            for (int k = 0; k < 9; k++) {
                assertEquals(counts[k] / 256.0, page.outcomes().get(k).probability(), EPS);
                assertEquals(PlinkoTable.payout(bet, k), page.outcomes().get(k).payout());
            }
        }
        assertEquals(0.98828125, OddsDisclosure.returnRate(
                OddsDisclosure.page(Machine.Kind.PLINKO, new SlotConfig(), 10).outcomes(), 10), EPS);
        assertEquals(0.974609375, OddsDisclosure.returnRate(
                OddsDisclosure.page(Machine.Kind.PLINKO, new SlotConfig(), 100).outcomes(), 100), EPS);
    }

    @Test
    void derbyDisclosureTracksConfiguredPercentagesIncludingTruncation() {
        SlotConfig cfg = new SlotConfig();
        OddsDisclosure.Page defaults = OddsDisclosure.page(Machine.Kind.DERBY, cfg, 10);
        assertEquals(1, sum(defaults), EPS);
        assertEquals(1, OddsDisclosure.returnRate(defaults.outcomes(), 10), EPS);
        cfg.derbyChampion = 257;
        cfg.derbySecond = 83;
        OddsDisclosure.Page page = OddsDisclosure.page(Machine.Kind.DERBY, cfg, 7);
        assertEquals(17, page.outcomes().get(0).payout());
        assertEquals(5, page.outcomes().get(1).payout());
        assertEquals(22.0 / 28, OddsDisclosure.returnRate(page.outcomes(), 7), EPS);
    }

    @Test
    void rouletteOptionsAreSeparatedAndMatchEveryPossiblePocket() {
        OddsDisclosure.Page page = OddsDisclosure.page(Machine.Kind.ROULETTE, new SlotConfig(), 50);
        assertTrue(page.outcomes().isEmpty()); // Three choices must not be summed as one paid distribution.
        assertEquals(3, page.cards().size());
        for (int color = 0; color < 3; color++) {
            int selectedColor = color;
            double expected = java.util.stream.IntStream.range(0, 37)
                    .mapToLong(p -> RouletteTable.payout(50, selectedColor, p)).sum() / (37.0 * 50);
            assertEquals(36.0 / 37, expected, EPS);
            assertTrue(page.cards().get(color).lines().contains(
                    "理论返还率 " + OddsDisclosure.percent(expected)));
        }
    }

    @Test
    void cardsDoNotInventAUniversalWinRateAndUseTheActualPoolShare() {
        for (Machine.Kind kind : new Machine.Kind[]{Machine.Kind.BLACKJACK, Machine.Kind.POKER}) {
            OddsDisclosure.Page page = OddsDisclosure.page(kind, new SlotConfig(), 50);
            assertTrue(page.outcomes().isEmpty());
            assertFalse(page.cards().isEmpty());
            assertTrue(page.rules().stream().anyMatch(s -> s.contains("无统一固定")));
        }
        OddsDisclosure.Page poker = OddsDisclosure.page(Machine.Kind.POKER, new SlotConfig(), 50);
        assertTrue(poker.cards().getFirst().lines().stream().anyMatch(s ->
                s.contains(OddsDisclosure.percent(PokerTable.MULTI_PAYOUT))));
        assertEquals(150, java.util.Arrays.stream(PokerTable.multiPayout(201, 2)).sum());
    }

    private static double sum(OddsDisclosure.Page page) {
        return page.outcomes().stream().mapToDouble(OddsDisclosure.Outcome::probability).sum();
    }
}
