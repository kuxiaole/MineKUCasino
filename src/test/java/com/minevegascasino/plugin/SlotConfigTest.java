package com.minevegascasino.plugin;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SlotConfigTest {
    @Test
    void oldConfigurationsApplyTheNewPrizeDefaultAndPreserveJackpotSettings() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("slot.jackpot-chance", 0.2);
        SlotConfig config = new SlotConfig();
        config.load(yaml, Logger.getAnonymousLogger());
        assertEquals(0.75, config.slotPrizeChance);
        assertEquals(0.2, config.slotJackpotChance);
    }

    @Test
    void invalidPrizeChanceFallsBackAndExplicitValuesAreRespected() {
        for (double chance : new double[]{-0.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY, 0.0, 0.5, 1.0}) {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("slot.prize-chance", chance);
            SlotConfig config = new SlotConfig();
            config.load(yaml, Logger.getAnonymousLogger());
            double expected = Double.isFinite(chance) && chance >= 0.0 && chance <= 1.0 ? chance : 0.75;
            assertEquals(expected, config.slotPrizeChance);
        }
    }

    @Test
    void dailySpendLimitDefaultsAndRejectsNonPositiveValues() {
        YamlConfiguration oldConfig = new YamlConfiguration();
        SlotConfig defaults = new SlotConfig();
        defaults.load(oldConfig, Logger.getAnonymousLogger());
        assertEquals(100_000L, defaults.dailySpendLimit);

        for (long invalid : new long[]{0L, -1L}) {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("limits.daily-spend", invalid);
            SlotConfig config = new SlotConfig();
            config.load(yaml, Logger.getAnonymousLogger());
            assertEquals(100_000L, config.dailySpendLimit);
        }

        YamlConfiguration configured = new YamlConfiguration();
        configured.set("limits.daily-spend", 250_000L);
        SlotConfig config = new SlotConfig();
        config.load(configured, Logger.getAnonymousLogger());
        assertEquals(250_000L, config.dailySpendLimit);
    }
}
