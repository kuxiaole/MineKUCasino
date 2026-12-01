package com.minevegascasino.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StatsTest {

    @Test
    void byPlayerAggregatesNetAndKeepsTheLatestName(@TempDir Path temp) throws Exception {
        UUID id = UUID.randomUUID();
        File day = temp.resolve("2026-12-01.csv").toFile();
        String first = Ledger.row(LocalDateTime.of(2026, 12, 1, 12, 0),
                "BET", "OldName", id, "老虎机一号", 100_000, 0, 0, null);
        String second = Ledger.row(LocalDateTime.of(2026, 12, 1, 12, 1),
                "BET", "NewName", id, "老虎机一号", 50_000, 600_000, 0, null);
        Files.writeString(day.toPath(), Ledger.HEADER + "\n" + first + "\n" + second + "\n",
                StandardCharsets.UTF_8);

        Map<UUID, Stats.PlayerTotals> totals = Stats.byPlayer(temp.toFile());
        Stats.PlayerTotals total = totals.get(id);
        assertEquals("NewName", total.name());
        assertEquals(150_000L, total.bet());
        assertEquals(600_000L, total.pay());
        assertEquals(450_000L, total.net());
    }

    @Test
    void byPlayerCanExcludeRowsWrittenAfterTheStartupSnapshot(@TempDir Path temp) throws Exception {
        UUID id = UUID.randomUUID();
        File day = temp.resolve("2026-12-01.csv").toFile();
        String before = Ledger.row(LocalDateTime.of(2026, 12, 1, 12, 0),
                "BET", "Player", id, "老虎机一号", 100, 0, 0, null);
        String duringStartup = Ledger.row(LocalDateTime.of(2026, 12, 1, 12, 1),
                "BET", "Player", id, "老虎机一号", 100, 300, 0, null);
        Files.writeString(day.toPath(), Ledger.HEADER + "\n" + before + "\n" + duringStartup + "\n",
                StandardCharsets.UTF_8);

        Stats.PlayerTotals total = Stats.byPlayer(temp.toFile(),
                LocalDateTime.of(2026, 12, 1, 12, 1)).get(id);
        assertEquals(100L, total.bet());
        assertEquals(0L, total.pay());
        assertEquals(-100L, total.net());
    }
}
