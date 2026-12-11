package com.minevegascasino.plugin;

import org.junit.jupiter.api.Test;

import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class AccountLevelGateTest {
    private final UUID id = UUID.randomUUID();

    @Test
    void accountsBelowThreeAreRejectedAndToldTheirActualLevel() {
        for (int level = 0; level < 3; level++) {
            int current = level;
            var gate = new AccountLevelGate(uuid -> OptionalInt.of(current), null);
            var decision = gate.check(id);
            assertFalse(decision.allowed());
            assertEquals(level, decision.level());
            assertTrue(decision.denialMessage().contains("3 级"));
            assertTrue(decision.denialMessage().contains("&f" + level + " 级"));
            assertTrue(decision.denialMessage().contains("/account"));
        }
    }

    @Test
    void threeAndHigherAreEligible() {
        for (int level = 3; level <= 7; level++) {
            int current = level;
            assertTrue(new AccountLevelGate(uuid -> OptionalInt.of(current), null).check(id).allowed());
        }
    }

    @Test
    void unavailableOrInvalidAccountIsRejected() {
        var gate = new AccountLevelGate(uuid -> OptionalInt.empty(), null);
        assertFalse(gate.check(id).allowed());
        assertEquals(-1, gate.check(id).level());
        assertTrue(gate.check(id).denialMessage().contains("尚未就绪"));
        assertFalse(new AccountLevelGate(uuid -> OptionalInt.of(-3), null).check(id).allowed());
    }

    @Test
    void usesStorageUuidAndReadsCurrentProviderStateOnEveryCheck() {
        AtomicInteger level = new AtomicInteger(2);
        AtomicReference<UUID> queried = new AtomicReference<>();
        var gate = new AccountLevelGate(uuid -> {
            queried.set(uuid);
            return OptionalInt.of(level.get());
        }, null);
        assertFalse(gate.check(id).allowed());
        assertEquals(id, queried.get());
        level.set(3);
        assertTrue(gate.check(id).allowed());
        level.set(2);
        assertFalse(gate.check(id).allowed());
    }

    @Test
    void recoversWhenTheAccountServiceBecomesReadyWithoutRestart() {
        AtomicReference<OptionalInt> profile = new AtomicReference<>(OptionalInt.empty());
        var gate = new AccountLevelGate(uuid -> profile.get(), null);
        assertFalse(gate.check(id).allowed());
        profile.set(OptionalInt.of(3));
        assertTrue(gate.check(id).allowed());
        profile.set(OptionalInt.empty());
        assertFalse(gate.check(id).allowed());
    }

    @Test
    void apiFailuresDenyAccessAndWarningsAreRateLimited() {
        AtomicInteger warnings = new AtomicInteger();
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { warnings.incrementAndGet(); }
            @Override public void flush() {}
            @Override public void close() {}
        });
        var gate = new AccountLevelGate(uuid -> { throw new IllegalStateException("offline"); }, logger);
        for (int i = 0; i < 20; i++) assertFalse(gate.check(id).allowed());
        assertEquals(1, warnings.get());
        var incompatible = new AccountLevelGate(uuid -> { throw new NoClassDefFoundError("api"); }, null);
        assertFalse(incompatible.check(id).allowed());
    }

    @Test
    void allSevenDisclosuresRemainAvailableAndExplainTheRequirement() {
        for (Machine.Kind kind : Machine.Kind.values()) {
            var page = OddsDisclosure.page(kind, new SlotConfig(), 100);
            assertTrue(page.rules().stream().anyMatch(line -> line.contains("账号等级达到 3 级")));
            assertFalse(page.title().isBlank());
        }
    }
}
