package com.minevegascasino.plugin;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 鸭子赛跑一场的动画 + 结算。
 *
 * <p>玩家押一条道；冠军在开跑前随机定死（等概率四选一，赔率靠倍率表控制回收率），
 * 然后 {@link RacePlan} 反复生成赛跑曲线挑最有戏的一条演出来。</p>
 */
public final class DerbyTask implements Runnable, GameTask {

    /** 名字与跑道颜色，和机器上四只鸭子的贴图顺序一致（黄 / 红 / 白 / 黑）。 */
    private static final String[] LANE_NAMES = {
            "&e一号道 · 黄鸭", "&c二号道 · 红鸭", "&f三号道 · 白鸭", "&7四号道 · 黑鸭"
    };

    private final MineKUCasinoPlugin plugin;
    private final Machine machine;
    private final UUID playerId;
    private final String playerName;
    private final int bet;
    private final int lane;
    private final int winner;
    private final RacePlan.Plan plan;
    private final long pay;
    private final boolean second;

    private final RacePlan.Pose[] poses = new RacePlan.Pose[4];
    private final double[] lastZ = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
    private final double[] lastPitch = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
    private final double[] lastLift = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
    private final double[] lastGate = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
    private List<RacePlan.Quack> quacks;
    private int quackIndex = 0;
    private int lastSign = -1;
    private int frame = 0;
    private boolean settled = false;
    private boolean done = false;
    /** 动画定时任务句柄（Folia 下绑在机器所在区域）。 */
    private Sched.Handle handle = Sched.NONE;

    public DerbyTask(MineKUCasinoPlugin plugin, Machine machine, Player player,
                     int bet, int lane, RacePlan.Plan plan) {
        this.plugin = plugin;
        this.machine = machine;
        this.playerId = player.getUniqueId();
        this.playerName = player.getName();
        this.bet = bet;
        this.lane = lane;
        this.winner = plan.winner();
        this.plan = plan;
        this.second = lane != winner && plan.rank(lane) == 1;
        SlotConfig cfg = plugin.cfg();
        int percent = lane == winner ? cfg.derbyChampion : (second ? cfg.derbySecond : 0);
        this.pay = (long) bet * percent / 100L;
        for (int i = 0; i < 4; i++) {
            poses[i] = new RacePlan.Pose();
        }
        this.quacks = plan.quacks();
    }

    /** 本场派彩（播报 / 日志用）。 */
    public long pay() {
        return pay;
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
        plugin.machines().setLabel(machine, "&6&l鸭子赛跑 &e&l▶ 比赛中");
        for (int lane = 0; lane < 4; lane++) {
            plugin.machines().setGate(machine, lane, 0, 0);
        }
        plugin.machines().setDerbySign(machine, 0);
        play(Sound.ENTITY_CHICKEN_AMBIENT, 0.6f, 1.4f);
        runTaskTicker();
    }

    private void runTaskTicker() {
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

        // ---- 四只鸭子 ----
        for (int i = 0; i < 4; i++) {
            RacePlan.Pose p = poses[i];
            plan.pose(i, e, p);
            if (changed(i, p)) {
                plugin.machines().setDuck(machine, i, p.z, p.pitch, p.lift, 1);
                lastZ[i] = p.z;
                lastPitch[i] = p.pitch;
                lastLift[i] = p.lift;
            }
        }

        // ---- 闸门 ----
        double gate = plan.gate(e);
        for (int i = 0; i < 4; i++) {
            if (Anim.moved(gate, lastGate[i], 0.01)) {
                plugin.machines().setGate(machine, i, gate, 1);
                lastGate[i] = gate;
            }
        }

        // ---- 招牌 12 颗灯：待机流水 ----
        int sign = (frame / 4) % 4;
        if (sign != lastSign) {
            lastSign = sign;
            plugin.machines().setDerbySign(machine, sign);
        }

        // ---- 叫声 ----
        while (quackIndex < quacks.size() && quacks.get(quackIndex).tick() <= e) {
            RacePlan.Quack q = quacks.get(quackIndex++);
            if (Math.abs(q.lane() - lane) <= 1) {
                play(Sound.ENTITY_CHICKEN_AMBIENT, q.volume() * 0.5f, q.pitch() * 1.3f);
            }
        }

        if (!settled && e >= plan.resultTick()) {
            settled = true;
            settle();
        }
        if (e >= plan.endTick()) {
            finish();
        }
    }

    private boolean changed(int lane, RacePlan.Pose p) {
        return Anim.moved(p.z, lastZ[lane], 0.02)
                || Anim.moved(p.pitch, lastPitch[lane], 0.005)
                || Anim.moved(p.lift, lastLift[lane], 0.01);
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
        plugin.rank().add(machine, playerId, playerName, bet);
        plugin.requestSave();
        plugin.book(machine, playerId, playerName, bet, pay, null);

        World world = Bukkit.getWorld(machine.worldName);
        if (world != null) {
            world.playSound(machine.center(world),
                    lane == winner ? Sound.ENTITY_PLAYER_LEVELUP : Sound.BLOCK_NOTE_BLOCK_BELL,
                    0.9f, lane == winner ? 0.85f : 1.2f);
        }

        Sched.player(plugin, p, () -> {
            if (lane == winner) {
                plugin.msg().send(p, Msg.fill(cfg.msgWin,
                        "line", Msg.c(LANE_NAMES[lane] + " &e冠军"), "pay", String.valueOf(pay)));
                showResult(p, Msg.c("&6&l你的鸭子赢了"), Msg.c("&f+" + pay + " &fKU币"));
            } else if (second) {
                plugin.msg().send(p, Msg.fill(cfg.msgWin,
                        "line", Msg.c(LANE_NAMES[lane] + " &7亚军"), "pay", String.valueOf(pay)));
                showResult(p, Msg.c("&b&l亚军 &7· 小回一点"), Msg.c("&f+" + pay + " &fKU币"));
            } else {
                plugin.msg().send(p, cfg.msgLose);
                showResult(p, Msg.c("&8&l没选中"), Msg.c("&7冠军是 " + LANE_NAMES[winner]));
            }
        });
    }

    private void finish() {
        if (done) {
            return;
        }
        done = true;
        Sched.cancel(handle);
        machine.busy = false;
        plugin.untrack(this);
        for (int i = 0; i < 4; i++) {
            plugin.machines().setDuck(machine, i, RacePlan.START_Z, 0, 0, 0);
            plugin.machines().setGate(machine, i, 0, 0);
        }
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.DERBY));
    }

    private void showResult(Player p, String main, String sub) {
        // Folia：Title 只能在玩家自己的线程上发；普通核心上这里是就地执行
        Sched.player(plugin, p, () -> {
            try {
                p.showTitle(Title.title(
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(main)),
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(sub)),
                        Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(1800), Duration.ofMillis(400))));
            } catch (Throwable ignored) {
                // 忽略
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
        for (int i = 0; i < 4; i++) {
            plugin.machines().setDuck(machine, i, RacePlan.START_Z, 0, 0, 0);
            plugin.machines().setGate(machine, i, 0, 0);
        }
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.DERBY));
        if (settled) {
            // 这一把已经派过奖了：中断只复位外观，绝不能再退一次注额（等于白送钱）
            plugin.getLogger().info("[中断] " + playerName + " @" + machine.name + " 已结算，跳过退款");
            return;
        }
        boolean refunded = plugin.eco().give(Bukkit.getOfflinePlayer(playerId), bet);
        plugin.getLogger().warning("[赛跑中断] " + playerName + " @ " + machine.name
                + " 退还投入额 " + bet + " KU币 -> " + (refunded ? "已退" : "退还失败，需人工补发"));
        Player p = online();
        Sched.player(plugin, p, () -> {
            plugin.msg().send(p, refunded
                    ? "&e机器维护，这场比赛已取消，投入额 &f" + bet + " &eKU币已退回。"
                    : "&c机器维护，这场比赛已取消，但投入额退回失败，请联系管理员。");
        });
    }
}
