package com.minevegascasino.plugin;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Scheduler boundary for Paper and Folia. Live world state is scheduled on its
 * owning region or entity; asynchronous work must only use immutable snapshots.
 */
public final class Sched {

    private Sched() {
    }

    public interface Handle {
        void cancel();
    }

    public static final Handle NONE = () -> {
    };

    private static volatile boolean folia;
    private static boolean initialized;

    /** Detect the server once, before any scheduler wrapper is used. */
    public static synchronized void initialize() {
        if (initialized) {
            return;
        }
        folia = hasClass("io.papermc.paper.threadedregions.RegionizedServer");
        initialized = true;
    }

    public static boolean folia() {
        return folia;
    }

    public static Handle timerAt(Plugin plugin, Location loc, Runnable body, long delay, long period) {
        long safeDelay = Math.max(1L, delay);
        long safePeriod = Math.max(1L, period);
        if (folia) {
            if (loc == null || loc.getWorld() == null) {
                return timerGlobal(plugin, body, safeDelay, safePeriod);
            }
            return handle(Bukkit.getRegionScheduler().runAtFixedRate(plugin, loc,
                    task -> runGuarded(plugin, body), safeDelay, safePeriod));
        }
        return handle(plugin.getServer().getScheduler()
                .runTaskTimer(plugin, guarded(plugin, body), safeDelay, safePeriod));
    }

    public static Handle timerGlobal(Plugin plugin, Runnable body, long delay, long period) {
        long safeDelay = Math.max(1L, delay);
        long safePeriod = Math.max(1L, period);
        if (folia) {
            return handle(Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin,
                    task -> runGuarded(plugin, body), safeDelay, safePeriod));
        }
        return handle(plugin.getServer().getScheduler()
                .runTaskTimer(plugin, guarded(plugin, body), safeDelay, safePeriod));
    }

    public static Handle laterAt(Plugin plugin, Location loc, Runnable body, long delay) {
        long safeDelay = Math.max(1L, delay);
        if (folia) {
            if (loc == null || loc.getWorld() == null) {
                return later(plugin, body, safeDelay);
            }
            return handle(Bukkit.getRegionScheduler().runDelayed(plugin, loc,
                    task -> runGuarded(plugin, body), safeDelay));
        }
        return handle(plugin.getServer().getScheduler()
                .runTaskLater(plugin, guarded(plugin, body), safeDelay));
    }

    public static Handle later(Plugin plugin, Runnable body, long delay) {
        long safeDelay = Math.max(1L, delay);
        if (folia) {
            return handle(Bukkit.getGlobalRegionScheduler().runDelayed(plugin,
                    task -> runGuarded(plugin, body), safeDelay));
        }
        return handle(plugin.getServer().getScheduler()
                .runTaskLater(plugin, guarded(plugin, body), safeDelay));
    }

    public static Handle run(Plugin plugin, Runnable body) {
        if (folia) {
            return handle(Bukkit.getGlobalRegionScheduler().run(plugin,
                    task -> runGuarded(plugin, body)));
        }
        return handle(plugin.getServer().getScheduler().runTask(plugin, guarded(plugin, body)));
    }

    public static Handle runAt(Plugin plugin, Location loc, Runnable body) {
        if (folia) {
            if (loc == null || loc.getWorld() == null) {
                return run(plugin, body);
            }
            return handle(Bukkit.getRegionScheduler().run(plugin, loc,
                    task -> runGuarded(plugin, body)));
        }
        return handle(plugin.getServer().getScheduler().runTask(plugin, guarded(plugin, body)));
    }

    /** Async callbacks are for file or pure-data work only; never touch Bukkit live state here. */
    public static Handle async(Plugin plugin, Runnable body, long delay, long period) {
        if (folia) {
            Consumer<ScheduledTask> callback = task -> runGuarded(plugin, body);
            if (period <= 0L) {
                if (delay <= 0L) {
                    return handle(Bukkit.getAsyncScheduler().runNow(plugin, callback));
                }
                return handle(Bukkit.getAsyncScheduler().runDelayed(plugin, callback,
                        Math.max(1L, delay) * 50L, TimeUnit.MILLISECONDS));
            }
            return handle(Bukkit.getAsyncScheduler().runAtFixedRate(plugin, callback,
                    Math.max(1L, delay) * 50L, Math.max(1L, period) * 50L, TimeUnit.MILLISECONDS));
        }
        if (period <= 0L) {
            return handle(plugin.getServer().getScheduler()
                    .runTaskAsynchronously(plugin, guarded(plugin, body)));
        }
        return handle(plugin.getServer().getScheduler()
                .runTaskTimerAsynchronously(plugin, guarded(plugin, body), delay, period));
    }

    /** Schedule player inventory, messaging, and other player state on that player's entity thread. */
    public static void player(Plugin plugin, Entity entity, Runnable body) {
        if (entity == null) {
            return;
        }
        if (!folia) {
            if (Bukkit.isPrimaryThread()) {
                runGuarded(plugin, body);
            } else {
                plugin.getServer().getScheduler().runTask(plugin, guarded(plugin, body));
            }
            return;
        }
        try {
            entity.getScheduler().run(plugin, task -> runGuarded(plugin, body), null);
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "[游艺中心] 实体线程调度失败", e);
        }
    }

    public static void playerLater(Plugin plugin, Entity entity, Runnable body, long delay) {
        if (entity == null) {
            return;
        }
        long safeDelay = Math.max(1L, delay);
        if (!folia) {
            plugin.getServer().getScheduler().runTaskLater(plugin, guarded(plugin, body), safeDelay);
            return;
        }
        try {
            entity.getScheduler().runDelayed(plugin, task -> runGuarded(plugin, body), null, safeDelay);
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "[游艺中心] 实体延时调度失败", e);
        }
    }

    public static void broadcast(Plugin plugin, String message) {
        if (!folia) {
            Bukkit.getServer().broadcastMessage(message);
            return;
        }
        // Online-player enumeration is global state on Folia. Always collect it on
        // the global region thread, then send each message on that player's entity thread.
        run(plugin, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player(plugin, player, () -> player.sendMessage(message));
            }
        });
    }

    public static void cancel(Handle handle) {
        if (handle == null || handle == NONE) {
            return;
        }
        try {
            handle.cancel();
        } catch (RuntimeException ignored) {
            // A completed or already-cancelled task needs no further cleanup.
        }
    }

    private static boolean hasClass(String name) {
        try {
            Class.forName(name, false, Sched.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static Runnable guarded(Plugin plugin, Runnable body) {
        return () -> runGuarded(plugin, body);
    }

    private static void runGuarded(Plugin plugin, Runnable body) {
        try {
            body.run();
        } catch (Throwable error) {
            plugin.getLogger().log(Level.SEVERE, "[游艺中心] 定时任务异常", error);
        }
    }

    private static Handle handle(BukkitTask task) {
        return task == null ? NONE : task::cancel;
    }

    private static Handle handle(ScheduledTask task) {
        return task == null ? NONE : task::cancel;
    }
}
