package com.minevegascasino.plugin;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WordingTest {
    @Test
    void migrationOnlyChangesDisplayStringsAndIsIdempotent() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("machine.label", "&6赌场 · 老虎老虎机 · 下注 {bet}");
        yaml.set("machine.label-poker", "德州扑克");
        yaml.set("titles.god-name", "§6§l赌神");
        yaml.set("titles.gambler-name", "§c§l赌徒");
        yaml.set("titles.god-threshold", 500_000L);
        yaml.set("titles.gambler-loss-threshold", 100_000L);
        yaml.set("titles.god", 128);
        yaml.set("slot.jackpot-chance", 0.2);
        yaml.set("bet.tiers", List.of(10, 10000));
        yaml.set("custom.unrelated", "下注 {player}");
        yaml.set("msg.win", "&a中奖 {player} {pay} KU币");
        assertTrue(Wording.migrate(yaml));
        assertEquals("&6游艺中心 · 老虎转轴机 · 投入 {bet}", yaml.getString("machine.label"));
        assertEquals("扑克对战", yaml.getString("machine.label-poker"));
        assertEquals("§6§l游艺之星", yaml.getString("titles.god-name"));
        assertEquals("§c§l历练者", yaml.getString("titles.gambler-name"));
        assertEquals("&a命中 {player} {pay} KU币", yaml.getString("msg.win"));
        assertEquals(128, yaml.getInt("titles.god"));
        assertEquals(500_000L, yaml.getLong("titles.god-threshold"));
        assertEquals(100_000L, yaml.getLong("titles.gambler-loss-threshold"));
        assertEquals(0.2, yaml.getDouble("slot.jackpot-chance"));
        assertEquals(List.of(10, 10000), yaml.getIntegerList("bet.tiers"));
        assertEquals("下注 {player}", yaml.getString("custom.unrelated"));
        assertFalse(Wording.migrate(yaml));
    }

    @Test
    void missingDisplayValuesAndNeutralCustomNamesArePreserved() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("titles.god-name", "§b星辰");
        yaml.set("msg.win", "{player} +{pay} KU币");
        assertFalse(Wording.migrate(yaml));
        assertEquals("§b星辰", yaml.getString("titles.god-name"));
        assertFalse(yaml.isSet("machine.label"));
        assertNull(Wording.neutral(null));
    }
}
