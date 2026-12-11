package com.minevegascasino.plugin;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.UUID;

/**
 * 轮盘赌桌一转的动画 + 结算。
 *
 * <p>落袋在开转前就定死（{@link RoulettePlan} 把「口袋 → 转子槽位」算好），所以球停下时
 * 压住的那一格就是结算用的那一格，不存在「看着红实际判黑」。</p>
 */
public final class RouletteTask implements Runnable, GameTask {

    private final MineKUCasinoPlugin plugin;
    private final Machine machine;
    private final UUID playerId;
    private final String playerName;
    private final int bet;
    private final int color;
    private final int pocket;
    private final long pay;
    private final RoulettePlan plan;

    private int frame = 0;
    private boolean settled = false;
    /** 上一次发出去的转子角度 / 球状态；停稳后每 tick 重发同一帧没有意义。 */
    private double lastRotor = Double.NaN;
    private final double[] lastBall = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
    private boolean done = false;
    /** 动画定时任务句柄（Folia 下绑在机器所在区域）。 */
    private Sched.Handle handle = Sched.NONE;

    public RouletteTask(MineKUCasinoPlugin plugin, Machine machine, Player player,
                        int bet, int color, int pocket) {
        this.plugin = plugin;
        this.machine = machine;
        this.playerId = player.getUniqueId();
        this.playerName = player.getName();
        this.bet = bet;
        this.color = color;
        this.plan = new RoulettePlan(pocket, machine.rotorAngle);
        this.pocket = plan.pocket();
        this.pay = RouletteTable.payout(bet, color, this.pocket);
    }

    @Override
    public Machine machine() {
        return machine;
    }

    @Override
    public UUID playerId() {
        return playerId;
    }

    public void begin() {
        machine.busy = true;
        plugin.track(this);
        plugin.machines().setLabel(machine, "&6&l色彩转盘 &e&l▶ 开转中");
        play(Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.6f, 1.3f);
        handle = Sched.timerAt(plugin, machine.at(), this, 1L, 1L);
    }

    @Override
    public void run() {
        try {
            tick();
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "[游艺中心] " + machine.name + " 动画异常，按中断处理（退款并解锁）", t);
            try {
                abort();
            } catch (Throwable again) {
                // 兜底：无论如何不能让机器一直锁着，否则这台就永远玩不了了
                machine.busy = false;
                plugin.untrack(this);
                Sched.cancel(handle);
            }
        }
    }

    private void tick() {
        if (done) {
            return;
        }
        frame++;
        double e = frame;

        double rotor = plan.rotor(e);
        // 必须用 Anim.moved：lastRotor 初值是 NaN，写成 Math.abs(...) > eps 会把
        // 「第一次」判成「没变」，转子和球就整局都不动了。
        if (Anim.moved(rotor, lastRotor)) {
            lastRotor = rotor;
            plugin.machines().setRotor(machine, rotor);
        }

        double[] xz = plan.ballXZ(e);
        double by = plan.ballHeight(e);
        double th = plan.ball(e);
        if (Anim.moved(xz[0], lastBall[0]) || Anim.moved(by, lastBall[1])
                || Anim.moved(xz[1], lastBall[2]) || Anim.moved(th, lastBall[3])) {
            lastBall[0] = xz[0];
            lastBall[1] = by;
            lastBall[2] = xz[1];
            lastBall[3] = th;
            plugin.machines().setRouletteBall(machine, xz[0], by, xz[1], th);
        }

        // 球每越过一个槽「哒」一下，越慢越稀
        if (frame % 3 == 0 && !plan.landed(e)) {
            play(Sound.BLOCK_NOTE_BLOCK_HAT, 0.12f, 1.7f);
        }
        if (plan.landed(e) && frame % 3 == 0 && frame < RoulettePlan.DURATION + 10) {
            play(Sound.BLOCK_NOTE_BLOCK_HAT, 0.10f, 1.2f);
        }

        if (!settled && e >= plan.resultTick()) {
            settled = true;
            settle();
        }
        if (e >= plan.endTick()) {
            finish();
        }
    }

    private void settle() {
        machine.rotorAngle = RoulettePlan.norm(plan.rotorTo());   // 别让角度无限累加，float 精度会越转越涩
        if (pay > 0) {
            plugin.eco().give(Bukkit.getOfflinePlayer(playerId), pay);
            machine.moneyOut += pay;
        }
        machine.spins++;
        machine.moneyIn += bet;
        plugin.rank().add(machine, playerId, playerName, bet);
        plugin.requestSave();
        plugin.book(machine, playerId, playerName, bet, pay, null);

        World world = Bukkit.getWorld(machine.worldName);
        if (world != null) {
            world.playSound(machine.center(world),
                    pay > 0 ? Sound.ENTITY_PLAYER_LEVELUP : Sound.BLOCK_NOTE_BLOCK_BELL,
                    0.9f, color == RouletteTable.GREEN ? 0.8f : 1.15f);
        }

        Player p = online();
        Sched.player(plugin, p, () -> {
            SlotConfig cfg = plugin.cfg();
            String landed = RouletteTable.colorName(RouletteTable.color(pocket));
            String tag = RouletteTable.colorTag(RouletteTable.color(pocket));
            String line = Msg.c("&e落在 " + tag + landed + " &7(" + pocket + ")");
            if (pay > 0) {
                plugin.msg().send(p, Msg.fill(cfg.msgWin, "line", line, "pay", String.valueOf(pay)));
                showResult(p, Msg.c("&e&l" + landed + " &f" + pocket),
                        Msg.c("&f+" + pay + " &fKU币"));
            } else {
                plugin.msg().send(p, Msg.c(line + " &7· 你选择的是 &f"
                        + RouletteTable.colorName(color) + "&7，没有返还。"));
                showResult(p, Msg.c("&8&l没　中"), Msg.c("&7落在 " + tag + landed + " &7#" + pocket));
            }
        });

        SlotConfig bcfg = plugin.cfg();
        double rouletteMult = RouletteTable.multiplier(color);
        if (pay > 0 && bcfg.broadcastMin > 0 && rouletteMult >= bcfg.broadcastMin
                && pay >= bcfg.broadcastMinPay) {
            Sched.broadcast(plugin, Msg.c("&8[&6&l轮盘&8] &r&e" + playerName
                    + " &f在 &6" + machine.name + " &f选中 " + RouletteTable.colorTag(color)
                    + RouletteTable.betName(color) + " &f· &6" + WheelGui.fmt(rouletteMult)
                    + " 倍&f，抱走 &6" + pay + " &fKU币！"));
        }
    }

    private void finish() {
        if (done) {
            return;
        }
        done = true;
        Sched.cancel(handle);
        machine.busy = false;
        plugin.untrack(this);
        machine.rotorAngle = RoulettePlan.norm(plan.rotorTo());   // 别让角度无限累加，float 精度会越转越涩
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.ROULETTE));
    }

    private void showResult(Player p, String main, String sub) {
        // Folia：Title 只能在玩家自己的线程上发；普通核心上这里是就地执行
        Sched.player(plugin, p, () -> {
            try {
                p.showTitle(Title.title(
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(main)),
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(sub)),
                        Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(2000), Duration.ofMillis(400))));
            } catch (Throwable ignored) {
                // 不支持 Title 的客户端不影响结算
            }
        });
    }

    private void play(Sound sound, float volume, float pitch) {
        World world = Bukkit.getWorld(machine.worldName);
        if (world != null) {
            world.playSound(machine.center(world), sound, volume, pitch);
        }
    }

    private Player online() {
        return Bukkit.getPlayer(playerId);
    }

    @Override
    public void abort() {
        if (done) {
            return;
        }
        done = true;
        Sched.cancel(handle);
        machine.busy = false;
        plugin.untrack(this);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.ROULETTE));
        if (settled) {
            // 这一把已经派过奖了：中断只复位外观，绝不能再退一次注额（等于白送钱）
            plugin.getLogger().info("[中断] " + playerName + " @" + machine.name + " 已结算，跳过退款");
            return;
        }
        boolean refunded = plugin.eco().give(Bukkit.getOfflinePlayer(playerId), bet);
        plugin.getLogger().warning("[色彩转盘中断] " + playerName + " @ " + machine.name
                + " 退还投入额 " + bet + " KU币 -> " + (refunded ? "已退" : "退还失败，需人工补发"));
        Player p = online();
        Sched.player(plugin, p, () -> {
            plugin.msg().send(p, refunded
                    ? "&e机器维护，这一转已取消，投入额 &f" + bet + " &eKU币已退回。"
                    : "&c机器维护，这一转已取消，但投入额退回失败，请联系管理员。");
        });
    }
}
