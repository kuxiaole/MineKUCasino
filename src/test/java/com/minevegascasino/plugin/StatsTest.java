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
    void typeSummaryAcceptsLegacyAndNeutralDisplayNames() {
        assertEquals(Machine.Kind.WHEEL, Stats.kindOf("财富轮盘"));
        assertEquals(Machine.Kind.WHEEL, Stats.kindOf("幸运转盘"));
        assertEquals(Machine.Kind.WHEEL, Stats.kindOf("命运之轮"));
        assertEquals(Machine.Kind.ROULETTE, Stats.kindOf("轮盘赌桌"));
        assertEquals(Machine.Kind.ROULETTE, Stats.kindOf("色彩转盘"));
        assertEquals(Machine.Kind.SLOT, Stats.kindOf("老虎机"));
        assertEquals(Machine.Kind.SLOT, Stats.kindOf("转轴机"));
        for (Machine.Kind kind : Machine.Kind.values()) {
            assertEquals(kind, Stats.kindOf(MachineManager.kindName(kind)));
        }
    }

    @Test
    void titleHistoryCombinesAllSevenGamesAndMultiplayerPoker(@TempDir Path temp) throws Exception {
        UUID id = UUID.randomUUID();
        StringBuilder csv = new StringBuilder(Ledger.HEADER).append('\n');
        String[] machines = {"老虎机", "财富轮盘", "鸭赛", "弹珠台", "轮盘赌", "21点", "单人扑克", "多人扑克"};
        for (String machine : machines) {
            csv.append(Ledger.row(LocalDateTime.of(2026, 12, 1, 12, 0),
                    "BET", "Player", id, machine, 10_000, 80_000, 0, null)).append('\n');
        }
        csv.append(Ledger.row(LocalDateTime.of(2026, 12, 1, 12, 1),
                "POINT", "Player", id, "", 0, 1_000_000, 10, "积分不算输赢")).append('\n');
        Files.writeString(temp.resolve("2026-12-01.csv"), csv, StandardCharsets.UTF_8);

        Stats.PlayerTotals total = Stats.byPlayer(temp.toFile()).get(id);
        assertEquals(80_000, total.bet());
        assertEquals(640_000, total.pay());
        assertEquals(560_000, total.net());
    }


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
