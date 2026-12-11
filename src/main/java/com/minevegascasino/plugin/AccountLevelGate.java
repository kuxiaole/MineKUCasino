package com.minevegascasino.plugin;

import org.bukkit.Bukkit;

import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Read the account plugin's immutable cache only; never block a Folia region on account I/O. */
final class AccountLevelGate {
    static final int REQUIRED_LEVEL = 3;

    record Decision(int level) {
        boolean allowed() {
            return level >= REQUIRED_LEVEL;
        }

        String denialMessage() {
            if (level < 0) {
                return "&eKUAccount 账号服务或资料尚未就绪，暂时无法参与；请稍后重试，"
                        + "使用 &f/account &e查看账号状态。";
            }
            return "&e账号等级达到 &a" + REQUIRED_LEVEL + " 级 &e后才能参与，你当前为 &f"
                    + level + " 级&e。使用 &f/account &e查看账号。";
        }
    }

    private final Function<UUID, OptionalInt> levels;
    private final Logger logger;
    private final AtomicLong nextWarning = new AtomicLong();

    AccountLevelGate(Logger logger) {
        this(id -> Api.cachedLevel(id), logger);
    }

    AccountLevelGate(Function<UUID, OptionalInt> levels, Logger logger) {
        this.levels = levels;
        this.logger = logger;
    }

    Decision check(UUID storageUuid) {
        try {
            return new Decision(levels.apply(storageUuid).orElse(-1));
        } catch (RuntimeException | LinkageError error) {
            long now = System.currentTimeMillis();
            long next = nextWarning.get();
            if (logger != null && now >= next && nextWarning.compareAndSet(next, now + 30_000L)) {
                logger.log(Level.WARNING, "[账号等级] KUAccount API 暂不可用，已暂停受理新投入", error);
            }
            return new Decision(-1);
        }
    }

    /** Keep optional API linkage isolated so help, refunds and disclosure work without KUAccount. */
    private static final class Api {
        static OptionalInt cachedLevel(UUID storageUuid) {
            if (!Bukkit.getPluginManager().isPluginEnabled("KUAccount")) return OptionalInt.empty();
            var service = Bukkit.getServicesManager().load(net.kuaccount.api.KUAccountService.class);
            if (service == null) return OptionalInt.empty();
            var profile = service.cachedProfile(storageUuid);
            return profile.isPresent() ? OptionalInt.of(profile.get().level()) : OptionalInt.empty();
        }
    }
}
