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
 * 财富轮盘一转的动画 + 结算。
 *
 * <p>停在第几个扇区在开转前就定死了（{@link WheelTable#roll}），时间轴来自
 * {@link WheelPlan}（加速 / 巡航 / 幂律刹车 / 回弹），这里每 tick 把
 * 「盘面转角 / 清晰度 / 16 颗灯 / 三角旗 / 音效」推到实体上。</p>
 */
public final class WheelTask implements Runnable, GameTask {

    private final MineKUCasinoPlugin plugin;
    private final Machine machine;
    private final UUID playerId;
    private final String playerName;
    private final int bet;
    private final int segment;
    private final int quarters;
    private final long pay;
    private final WheelPlan plan;

    private int lastFace = -1;
    private int lastBulbs = -1;
    /** 上一声「咔哒」落在第几格；用 -inf 而不是 NaN，因为这里靠 != 判断，NaN 会一直是 true。 */
    private double lastWhole = Double.NEGATIVE_INFINITY;
    private double lastPennant = Double.NaN;
    private int frame = 0;
    private boolean settled = false;
    /** 上一次真正发出去的盘面角度 / 清晰度档 —— 静止的庆祝阶段别再每 tick 重发同一帧。 */
    private double lastPlateTurn = Double.NaN;
    private int lastPlateFace = -1;
    private boolean done = false;
    /** 动画定时任务句柄（Folia 下绑在机器所在区域）。 */
    private Sched.Handle handle = Sched.NONE;

    public WheelTask(MineKUCasinoPlugin plugin, Machine machine, Player player,
                     int bet, int segment, long pay) {
        this.plugin = plugin;
        this.machine = machine;
        this.playerId = player.getUniqueId();
        this.playerName = player.getName();
        this.bet = bet;
        this.segment = segment;
        this.quarters = WheelTable.quarters(segment);
        this.pay = pay;
        this.plan = new WheelPlan(machine.wheelStop, segment, System.nanoTime(),
                WheelTable.kindOf(quarters));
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
        plugin.machines().setLabel(machine, "&6&l命运之轮 &e&l▶ 转动中");
        plugin.machines().setPennant(machine, 0, 0);
        play(Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.7f, 1.2f);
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
        double turn = plan.turn(e);
        double speed = plan.speed(e);

        // ---- 盘面：清晰度按速度切档（0 清晰 / 1 中 / 2 强模糊） ----
        int face = speed >= 0.85 ? 2 : (speed >= 0.6 ? 1 : 0);
        // 停盘后的庆祝阶段 turn 已经不动了，每 tick 重发同一帧纯属浪费带宽
        if (Anim.moved(turn, lastPlateTurn) || face != lastPlateFace) {
            lastPlateTurn = turn;
            lastPlateFace = face;
            plugin.machines().setWheelPlate(machine, turn, face, 1);
        }
        lastFace = face;
        machine.busy = true;

        // ---- 16 颗灯：转动时 4 组流水，揭晓后按等级闪 ----
        int bulbs = plan.bulbs(e);
        if (bulbs != lastBulbs) {
            lastBulbs = bulbs;
            plugin.machines().setWheelBulbs(machine, bulbs);
        }

        // ---- 三角旗：被风吹得飘，落地弹一下 ----
        double pennant = pennantAngle(e, speed);
        if (Anim.moved(pennant, lastPennant, 0.4)) {
            lastPennant = pennant;
            plugin.machines().setPennant(machine, pennant, 1);
        }

        // ---- 音效：巡航只有风声，慢下来才开始「咔哒」 ----
        if (frame % 7 == 0 && speed > 0.3) {
            play(Sound.BLOCK_FIRE_EXTINGUISH, 0.16f, 0.55f + 0.5f * (float) Math.min(1.0, speed / 1.05));
        }
        double whole = Math.floor(turn);
        if (whole != lastWhole && speed > 0 && speed < 0.6) {
            lastWhole = whole;
            play(Sound.BLOCK_NOTE_BLOCK_HAT, 0.35f, 1.1f);
        }

        if (!settled && e >= plan.resultTick()) {
            settled = true;
            settle();
        }
        if (e >= plan.endTick()) {
            finish();
        }
    }

    /** 三角旗摆角：转速越高吹得越平，落地后阻尼回弹（近似默认弹簧，省掉 100 行数值积分）。 */
    private double pennantAngle(double e, double speed) {
        if (plan.landed(e)) {
            double since = e - plan.landTick();
            return 7.0 * Math.exp(-since / 4.0) * Math.sin(since * 0.85);
        }
        double wind = 26.0 * Math.min(1.0, speed / 1.05);
        double wobble = 5.0 * Math.sin(e * 0.9) * Math.min(1.0, speed / 0.5);
        return wind + wobble;
    }

    private void settle() {
        SlotConfig cfg = plugin.cfg();
        Player p = online();
        if (pay > 0) {
            plugin.eco().give(Bukkit.getOfflinePlayer(playerId), pay);
            machine.moneyOut += pay;
        }
        machine.spins++;
        machine.moneyIn += bet;
        machine.wheelStop = segment;
        plugin.rank().add(machine, playerId, playerName, bet);
        plugin.requestSave();
        plugin.book(machine, playerId, playerName, bet, pay, null);

        int kind = plan.kind();
        World world = Bukkit.getWorld(machine.worldName);
        if (world != null) {
            Sound win = kind >= WheelTable.WIN ? Sound.ENTITY_PLAYER_LEVELUP : Sound.BLOCK_NOTE_BLOCK_BELL;
            world.playSound(machine.center(world), win, 0.9f, kind == WheelTable.JACKPOT ? 0.8f : 1.15f);
        }

        Sched.player(plugin, p, () -> {
            String mult = WheelTable.multiplierText(segment, cfg.wheelDivisor);
            if (quarters <= 0) {
                plugin.msg().send(p, cfg.msgLose);
                showResult(p, Msg.c("&8&l空　白"), Msg.c("&7这一格没有奖励"));
            } else {
                String line = Msg.c("&e第 &6" + (segment + 1) + " &e格 · &b" + mult);
                plugin.msg().send(p, Msg.fill(cfg.msgWin, "line", line, "pay", String.valueOf(pay)));
                String main = kind == WheelTable.JACKPOT ? "&6&l头　奖" : "&e&l" + mult;
                showResult(p, Msg.c(main), Msg.c("&f+" + pay + " &fKU币"));
            }
        });

        // 达标倍数才播（盘面最高正好 5x，等于阈值时也要播，所以用 >=）
        double wheelMult = quarters / (double) cfg.wheelDivisor;
        if (pay > 0 && cfg.broadcastMin > 0 && wheelMult >= cfg.broadcastMin
                && pay >= cfg.broadcastMinPay) {
            Sched.broadcast(plugin, Msg.c("&8[&6&l命运之轮&8] &r&e" + playerName
                    + " &f在 &6" + machine.name + " &f转出了 &6"
                    + WheelTable.multiplierText(segment, cfg.wheelDivisor)
                    + " &f的大奖，抱走 &6" + pay + " &fKU币！"));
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
        machine.wheelStop = segment;
        machine.wheelTurn = WheelPlan.restTurn(segment);
        plugin.machines().setWheelPlate(machine, machine.wheelTurn, 0, 0);
        plugin.machines().setWheelBulbs(machine, 4);
        plugin.machines().setPennant(machine, 0, 6);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.WHEEL));
    }

    private void showResult(Player p, String main, String sub) {
        // Folia：Title 只能在玩家自己的线程上发；普通核心上这里是就地执行
        Sched.player(plugin, p, () -> {
            try {
                p.showTitle(Title.title(
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(main)),
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(sub)),
                        Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(1600), Duration.ofMillis(400))));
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
        machine.wheelTurn = WheelPlan.restTurn(machine.wheelStop);
        plugin.machines().setWheelPlate(machine, machine.wheelTurn, 0, 0);
        plugin.machines().setWheelBulbs(machine, 4);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.WHEEL));
        if (settled) {
            // 这一把已经派过奖了：中断只复位外观，绝不能再退一次注额（等于白送钱）
            plugin.getLogger().info("[中断] " + playerName + " @" + machine.name + " 已结算，跳过退款");
            return;
        }
        boolean refunded = plugin.eco().give(Bukkit.getOfflinePlayer(playerId), bet);
        plugin.getLogger().warning("[轮盘中断] " + playerName + " @ " + machine.name
                + " 退还投入额 " + bet + " KU币 -> " + (refunded ? "已退" : "退还失败，需人工补发"));
        Player p = online();
        Sched.player(plugin, p, () -> {
            plugin.msg().send(p, refunded
                    ? "&e机器维护，这一转已取消，投入额 &f" + bet + " &eKU币已退回。"
                    : "&c机器维护，这一转已取消，但投入额退回失败，请联系管理员。");
        });
    }
}
