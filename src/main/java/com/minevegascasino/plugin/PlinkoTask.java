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
 * 弹珠机一球的下落动画 + 结算。
 *
 * <p>球的落点开转前就定死（{@link PlinkoPlan} 的 path），这里每 tick 只把位置推给实
 * 体。钉子与口袋的几何按默认规则，所以看上去就是「球在钉阵里一路弹下去」。</p>
 */
public final class PlinkoTask implements Runnable, GameTask {

    private final MineKUCasinoPlugin plugin;
    private final Machine machine;
    private final UUID playerId;
    private final String playerName;
    private final int bet;
    private final int pocket;
    private final long pay;
    private final PlinkoPlan plan;

    private int frame = 0;
    private int lastSeg = -1;
    private boolean settled = false;
    /** 上一次发出去的球位置；落袋后球不动了，就不再每 tick 重发。 */
    private double lastBallX = Double.NaN;
    private double lastBallY = Double.NaN;
    private boolean done = false;
    /** 动画定时任务句柄（Folia 下绑在机器所在区域）。 */
    private Sched.Handle handle = Sched.NONE;

    public PlinkoTask(MineKUCasinoPlugin plugin, Machine machine, Player player, int bet, long seed) {
        this(plugin, machine, player, bet, seed, -1);
    }

    /**
     * @param forcePocket 调试用：指定落袋下标，{@code < 0} 表示按 seed 随机
     */
    public PlinkoTask(MineKUCasinoPlugin plugin, Machine machine, Player player, int bet, long seed,
                      int forcePocket) {
        this.plugin = plugin;
        this.machine = machine;
        this.playerId = player.getUniqueId();
        this.playerName = player.getName();
        this.bet = bet;
        this.plan = new PlinkoPlan(seed, forcePocket);
        this.pocket = plan.pocket();
        this.pay = PlinkoTable.payout(bet, pocket);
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
        plugin.machines().setLabel(machine, "&6&l弹珠台 &e&l▶ 落球中");
        plugin.machines().setPlinkoBall(machine, PlinkoPlan.CENTRE_X, PlinkoPlan.CHUTE_Y, 1.0f);
        play(Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.6f, 1.4f);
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

        double[] p = plan.at(e);
        // NaN 初值必须走 Anim.moved，否则第一帧被判成「没变」，球整段一动不动
        if (Anim.moved(p[0], lastBallX) || Anim.moved(p[1], lastBallY)) {
            lastBallX = p[0];
            lastBallY = p[1];
            plugin.machines().setPlinkoBall(machine, p[0], p[1], 1.0f);
        }

        int seg = plan.segment(e);
        if (seg != lastSeg) {
            lastSeg = seg;
            if (seg <= PlinkoPlan.ROWS) {
                play(Sound.BLOCK_NOTE_BLOCK_PLING, 0.32f, 1.55f + 0.05f * seg);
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

    private void settle() {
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

        int kind = PlinkoTable.kindOf(pocket);
        World world = Bukkit.getWorld(machine.worldName);
        if (world != null) {
            world.playSound(machine.center(world),
                    kind >= PlinkoTable.BIG ? Sound.ENTITY_PLAYER_LEVELUP : Sound.BLOCK_NOTE_BLOCK_BELL,
                    0.9f, kind == PlinkoTable.JACKPOT ? 0.8f : 1.2f);
        }
        plugin.machines().setPlinkoRim(machine, pocket, kind >= PlinkoTable.WIN);

        Sched.player(plugin, p, () -> {
            SlotConfig cfg = plugin.cfg();
            String mult = PlinkoTable.multiplierText(pocket) + "x";
            String line = Msg.c("&e第 &6" + (pocket + 1) + " &e格 · &b" + mult);
            plugin.msg().send(p, Msg.fill(cfg.msgWin, "line", line, "pay", String.valueOf(pay)));
            String main = kind == PlinkoTable.JACKPOT ? "&6&l大　奖"
                    : (kind == PlinkoTable.BIG ? "&e&l" + mult : "&f" + mult);
            showResult(p, Msg.c(main), Msg.c("&f+" + pay + " &fKU币"));
        });

        SlotConfig bcfg = plugin.cfg();
        if (pay > 0 && bcfg.broadcastMin > 0 && PlinkoTable.multiplier(pocket) >= bcfg.broadcastMin
                && pay >= bcfg.broadcastMinPay) {
            Sched.broadcast(plugin, Msg.c("&8[&6&l弹珠台&8] &r&e" + playerName
                    + " &f在 &6" + machine.name + " &f落进了 &6" + PlinkoTable.multiplierText(pocket)
                    + "x &f口袋，抱走 &6" + pay + " &fKU币！"));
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
        plugin.machines().setPlinkoBall(machine, PlinkoPlan.CENTRE_X, PlinkoPlan.CHUTE_Y, 0.0f);
        plugin.machines().setPlinkoRim(machine, -1, false);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.PLINKO));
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
        plugin.machines().setPlinkoBall(machine, PlinkoPlan.CENTRE_X, PlinkoPlan.CHUTE_Y, 0.0f);
        plugin.machines().setPlinkoRim(machine, -1, false);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.PLINKO));
        if (settled) {
            // 这一把已经派过奖了：中断只复位外观，绝不能再退一次注额（等于白送钱）
            plugin.getLogger().info("[中断] " + playerName + " @" + machine.name + " 已结算，跳过退款");
            return;
        }
        boolean refunded = plugin.eco().give(Bukkit.getOfflinePlayer(playerId), bet);
        plugin.getLogger().warning("[弹珠台中断] " + playerName + " @ " + machine.name
                + " 退还投入额 " + bet + " KU币 -> " + (refunded ? "已退" : "退还失败，需人工补发"));
        Player p = online();
        Sched.player(plugin, p, () -> {
            plugin.msg().send(p, refunded
                    ? "&e机器维护，这一球已取消，投入额 &f" + bet + " &eKU币已退回。"
                    : "&c机器维护，这一球已取消，但投入额退回失败，请联系管理员。");
        });
    }
}
