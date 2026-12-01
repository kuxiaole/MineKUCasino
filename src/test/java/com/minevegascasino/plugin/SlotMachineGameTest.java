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
