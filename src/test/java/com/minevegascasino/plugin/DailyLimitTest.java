package com.minevegascasino.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class DailyLimitTest {
    private static final long LIMIT = 100_000L;
    private static final LocalDate TODAY = LocalDate.now();

    @Test
    void aggregatesAllChargesAndOnlyRollbackRestoresReservedQuota(@TempDir Path temp) {
        DailyLimit limit = new DailyLimit(temp.resolve("daily-spend.yml").toFile(), null,
                Logger.getAnonymousLogger());
        UUID id = UUID.randomUUID();

        assertTrue(limit.reserve(id, 60_000, LIMIT, TODAY));
        assertTrue(limit.reserve(id, 40_000, LIMIT, TODAY));
        assertFalse(limit.reserve(id, 1, LIMIT, TODAY));
        assertEquals(LIMIT, limit.spent(id, TODAY));

        limit.rollback(id, 20_000, TODAY); // failed Vault withdrawal / unstarted game
        assertEquals(80_000, limit.spent(id, TODAY));
        assertTrue(limit.reserve(id, 20_000, LIMIT, TODAY));
        assertFalse(limit.reserve(id, 1, LIMIT, TODAY));
    }

    @Test
    void reservationsAreAtomicAcrossConcurrentRegions(@TempDir Path temp) throws Exception {
        DailyLimit limit = new DailyLimit(temp.resolve("daily-spend.yml").toFile(), null,
                Logger.getAnonymousLogger());
        UUID id = UUID.randomUUID();
        int workers = 16;
        int attemptsPerWorker = 10;
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers);
        AtomicInteger accepted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        for (int i = 0; i < workers; i++) {
            pool.execute(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int attempt = 0; attempt < attemptsPerWorker; attempt++) {
                        if (limit.reserve(id, 1_000, LIMIT, TODAY)) accepted.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        ready.await();
        start.countDown();
        done.await();
        pool.shutdown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));

        assertEquals(100, accepted.get());
        assertEquals(LIMIT, limit.spent(id, TODAY));
    }

    @Test
    void persistsTheDayAcrossRestartAndResetsOnServerDateChange(@TempDir Path temp) {
        Path file = temp.resolve("daily-spend.yml");
        UUID id = UUID.randomUUID();
        DailyLimit first = new DailyLimit(file.toFile(), null, Logger.getAnonymousLogger());
        assertTrue(first.reserve(id, 72_345, LIMIT, TODAY));
        first.saveNow();

        DailyLimit restarted = new DailyLimit(file.toFile(), null, Logger.getAnonymousLogger());
        restarted.load(TODAY);
        assertEquals(72_345, restarted.spent(id, TODAY));
        assertTrue(restarted.reserve(id, 27_655, LIMIT, TODAY));
        assertFalse(restarted.reserve(id, 1, LIMIT, TODAY));

        DailyLimit nextDay = new DailyLimit(file.toFile(), null, Logger.getAnonymousLogger());
        nextDay.load(TODAY.plusDays(1));
        assertEquals(0, nextDay.spent(id, TODAY.plusDays(1)));
        assertTrue(nextDay.reserve(id, LIMIT, LIMIT, TODAY.plusDays(1)));
    }
}
