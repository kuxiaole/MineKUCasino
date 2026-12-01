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
 * 一次摇奖的动画 + 结算。
 *
 * <p>结果在开摇前就用 {@link Odds#spin} 定死了，转轴只是把过程演出来 ——
 * 这样动画怎么抖都不会影响概率，也避免「停下那一刻才抽」导致玩家看到结果被改写。</p>
 *
 * <p>时间轴全部走 {@link SpinPlan}（固定的三段积分 + 悬念 + 回弹），
 * 这里只负责每 tick 把「转角 / 拉杆 / 灯 / 音效」推到展示实体上。</p>
 */
public final class SpinTask implements Runnable, GameTask {

    /** 本插件拉杆模型拉到底的摆角（模型自己绕中心转，和默认绕支点不完全是同一套，幅度收窄到不穿模）。 */
    private static final double LEVER_SWING = -38.0;
    /** 灯的三档亮度：0 亮 / 1 中 / 2 暗。 */
    private static final int LAMP_LIT = 0;
    private static final int LAMP_MID = 1;
    private static final int LAMP_DIM = 2;

    private final MineKUCasinoPlugin plugin;
    private final Machine machine;
    private final UUID playerId;
    private final String playerName;
    private final int bet;
    private final int[] result;
    private final SlotMachineGame.Row payoutRow;
    private final int[] faces;
    private final double multiplier;
    private final long pay;
    /** 0 空转 / 2 双星 / 4 三连（对应默认 CELEBRATION 表）。 */
    private final int kind;
    private final SpinPlan plan;

    private final boolean[] stopped = {false, false, false};
    private final int[] lastWhole = new int[3];
    private final double[] lastAngle = {Double.NaN, Double.NaN, Double.NaN};
    private double lastLever = Double.NaN;
    private int lastLamp = -1;
    private int frame = 0;
    private boolean settled = false;
    private boolean done = false;
    /** 动画定时任务句柄（Folia 绑在机器所在区域）。 */
    private Sched.Handle handle = Sched.NONE;

    public SpinTask(MineKUCasinoPlugin plugin, Machine machine, Player player,
                    int bet, SlotMachineGame.Spin spin) {
        this.plugin = plugin;
        this.machine = machine;
        this.playerId = player.getUniqueId();
        this.playerName = player.getName();
        this.bet = bet;
        this.result = spin.symbols();
        this.faces = spin.stops();
        this.payoutRow = spin.row();
        this.multiplier = spin.multiplier();
        this.pay = Math.round(bet * multiplier);
        this.kind = SlotMachineGame.kindOf(multiplier);

        double[] from = new double[3];
        for (int i = 0; i < 3; i++) {
            from[i] = machine.reelTurn[i];
            lastWhole[i] = (int) Math.round(from[i]);
        }
        this.plan = new SpinPlan(from, faces, kind, System.nanoTime());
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
        plugin.machines().setLabel(machine, "&6&lMineKU Casino &e&l▶ 转动中");
        plugin.machines().setLever(machine, 0.0, 3);
        plugin.machines().setLights(machine, LAMP_LIT);
        play(Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.7f, 1.4f);
        handle = Sched.timerAt(plugin, machine.at(), this, 1L, 1L);
    }

    @Override
    public void run() {
        try {
            tick();
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "[赌场] " + machine.name + " 动画异常，按中断处理（退款并解锁）", t);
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

        // ---- 三根轴 ----
        for (int i = 0; i < 3; i++) {
            double turn = plan.turn(i, e);
            applyReel(i, turn);
            if (!stopped[i] && plan.landed(i, e)) {
                stopped[i] = true;
                play(Sound.BLOCK_NOTE_BLOCK_PLING, 0.9f, 0.94f + 0.05f * i);
                lastWhole[i] = (int) Math.round(turn);
            } else if (!stopped[i]) {
                int whole = (int) Math.floor(turn);
                if (whole != lastWhole[i]) {
                    lastWhole[i] = whole;
                    // 默认只在最后 6 格才「咔哒」（巡航时每秒 20 声会糊成噪音）；
                    // 悬念慢爬那根轴全程都响，让玩家听得出它在慢慢挪。
                    if ((plan.tease && i == 2) || turn > plan.finalTurn(i) - 5.0) {
                        play(Sound.BLOCK_STONE_BUTTON_CLICK_ON, 0.3f, 0.9f + 0.12f * i);
                    }
                }
            }
        }

        // ---- 拉杆（默认 8 tick 拉下 / 保持 2 tick / 16 tick 弹回）----
        double lever = leverAngle(plan.lever(e));
        if (Double.isNaN(lastLever) || Math.abs(lever - lastLever) > 0.4) {
            lastLever = lever;
            plugin.machines().setLever(machine, lever, 1);
        }

        // ---- 灯：转动时 4 tick 闪一次，中奖后按结果等级继续闪 ----
        if (frame % 2 == 0) {
            int lamp = levelOf(plan.lamp(e, kind));
            if (lamp != lastLamp) {
                lastLamp = lamp;
                plugin.machines().setLights(machine, lamp);
            }
        }

        // ---- 转轴「呼呼」声，落停前 12 tick 收掉 ----
        int whirrEnd = Math.max(0, plan.allLandedTick() - 12);
        if (frame >= SpinPlan.START[0] + 2 && frame % 7 == 0 && frame < whirrEnd) {
            play(Sound.BLOCK_NOTE_BLOCK_HAT, 0.32f, (frame / 7) % 2 == 0 ? 1.0f : 0.96f);
        }

        if (!settled && frame >= plan.resultTick) {
            settled = true;
            settle();
        }
        if (frame >= plan.endTick) {
            finish();
        }
    }

    /** 把默认角度（-14..95）映射成本插件拉杆的摆角。 */
    private double leverAngle(double original) {
        double t = (original - SpinPlan.LEVER_REST) / (SpinPlan.LEVER_PULLED - SpinPlan.LEVER_REST);
        return t * LEVER_SWING;
    }

    private static int levelOf(double brightness) {
        return brightness >= 0.75 ? LAMP_LIT : brightness >= 0.45 ? LAMP_MID : LAMP_DIM;
    }

    /** 按转角摆一根鼓：整格交给「停位模型」，小数部分交给旋转。 */
    private void applyReel(int index, double turn) {
        long nearest = Math.round(turn);
        int face = (int) Math.floorMod(nearest, (long) Rig.FACES);
        // ItemDisplay 的模型空间被 R180 翻过一次，显示层给 +a 等于模型空间转 -a，
        // 所以这里要取负，贴图才会随转角连续滚动（否则每过一个符号会往回跳两格）。
        double angle = -(turn - nearest) * Rig.DEGREES_PER_FACE;
        double norm = Math.abs(plan.speed(index, frame)) / SpinPlan.SPEED;
        int level = norm < 0.35 ? 0 : norm < 0.62 ? 1 : 2;
        machine.reelTurn[index] = turn;
        if (!Double.isNaN(lastAngle[index]) && Math.abs(angle - lastAngle[index]) < 0.05
                && machine.reelFace[index] == face && machine.reelLevel[index] == level) {
            return;
        }
        lastAngle[index] = angle;
        plugin.machines().setDrum(machine, index, face, level, angle, 1);
    }

    /** 出结果这一刻：发奖 + 报点 + 屏幕大字（机器自己还会继续闪到 endTick）。 */
    private void settle() {
        SlotConfig cfg = plugin.cfg();
        machine.spins++;
        machine.moneyIn += bet;
        plugin.rank().add(machine, playerId, playerName, bet);

        boolean paid = false;
        if (pay > 0) {
            paid = plugin.eco().give(Bukkit.getOfflinePlayer(playerId), pay);
            if (paid) {
                machine.moneyOut += pay;
            } else {
                plugin.getLogger().warning("[发奖失败] " + playerName + " 应得 " + pay
                        + " KU币（机器 " + machine.name + "，注额 " + bet + "，倍率 " + multiplier
                        + "）—— 这笔钱没发出去，需要人工补发");
            }
        }
        plugin.requestSave();

        String line = "";
        if (pay > 0) {
            line = Msg.c("&e" + payoutRow.label() + " &7×" + (int) multiplier);
        }

        // 发消息 / 打 Title / 给玩家放声音都只能在玩家自己的线程上做（Folia）
        Player p = online();
        if (p != null) {
            final String winLine = line;
            Sched.player(plugin, p, () -> {
                if (pay > 0) {
                    String text = Msg.fill(cfg.msgWin, "line", winLine, "pay", String.valueOf(pay));
                    plugin.msg().send(p, text);
                    // 屏幕中央大字：玩家关掉界面盯着机器转，结果要一眼能看清
                    showResult(p, Msg.c("&6&l" + payoutRow.label()),
                            Msg.c("&f×" + (int) multiplier + "  &r&f+&6" + pay + " &fKU币"));
                    p.playSound(machine.center(p.getWorld()),
                            multiplier >= cfg.broadcastMin
                                    ? Sound.UI_TOAST_CHALLENGE_COMPLETE
                                    : Sound.ENTITY_PLAYER_LEVELUP,
                            0.9f, 1.0f);
                } else {
                    plugin.msg().send(p, cfg.msgLose);
                    showResult(p, Msg.c("&8&l空　转"), Msg.c("&7这次没有回奖"));
                    p.playSound(machine.center(p.getWorld()), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.7f);
                }
            });
        }

        // 流水进文件、按天归档；控制台不再按局刷屏
        plugin.book(machine, playerId, playerName, bet, pay,
                names() + " x" + WheelGui.fmt(multiplier) + (paid || pay == 0 ? "" : " 发放失败"));

        if (pay > 0 && cfg.broadcastMin > 0 && multiplier >= cfg.broadcastMin
                && pay >= cfg.broadcastMinPay) {
            String broadcast = Msg.c("&8[&6&lMineKU Casino&8] &r&e" + playerName + " &f在 &6" + machine.name
                    + " &f摇出了 " + line + "&r &f（&6" + WheelGui.fmt(multiplier) + " 倍&f），抱走 &6"
                    + pay + " &fKU币！");
            Sched.broadcast(plugin, broadcast);
        }
    }

    /** 庆祝演完：机器回到待机外观。 */
    private void finish() {
        if (done) {
            return;
        }
        done = true;
        Sched.cancel(handle);
        machine.busy = false;
        plugin.untrack(this);

        plugin.machines().setLabel(machine, plugin.cfg().coloredLabel());
        plugin.machines().setLever(machine, 0.0, 4);
        plugin.machines().setLights(machine, LAMP_LIT);
        // 回弹的小数角归零，下一把从整数停位起步
        for (int i = 0; i < 3; i++) {
            int face = (int) Math.floorMod(Math.round(machine.reelTurn[i]), (long) Rig.FACES);
            machine.reelTurn[i] = face;
            plugin.machines().setDrum(machine, i, face, 0, 0.0, 2);
        }
    }

    /** 屏幕中央打一次结果（Title）。拿不到就静默跳过，聊天栏那条消息始终都在。 */
    private void showResult(Player p, String main, String sub) {
        // Folia：Title 只能在玩家自己的线程上发；普通核心上这里是就地执行
        Sched.player(plugin, p, () -> {
            try {
                p.showTitle(Title.title(
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(main)),
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(sub)),
                        Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(1500), Duration.ofMillis(400))));
            } catch (Throwable ignored) {
                // 客户端 / 服务端不支持 Title 时不影响结算
            }
        });
    }

    private void play(Sound sound, float volume, float pitch) {
        World world = Bukkit.getWorld(machine.worldName);
        if (world != null) {
            world.playSound(machine.center(world), sound, volume, pitch);
        }
    }

    private String names() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            sb.append(i == 0 ? "" : "-").append(SlotMachineGame.symbolName(result[i]));
        }
        return sb.toString();
    }

    private Player online() {
        return Bukkit.getPlayer(playerId);
    }

    /** 插件被卸下 / 关服时兜底：退款，不让玩家的钱凭空消失。 */
    @Override
    public void abort() {
        if (done) {
            return;
        }
        done = true;
        Sched.cancel(handle);
        machine.busy = false;
        plugin.untrack(this);
        plugin.machines().setLabel(machine, plugin.cfg().coloredLabel());
        plugin.machines().setLights(machine, LAMP_LIT);
        plugin.machines().resetReels(machine);
        if (settled) {
            // 这一把已经派过奖了：中断只复位外观，绝不能再退一次注额（等于白送钱）
            plugin.getLogger().info("[中断] " + playerName + " @" + machine.name + " 已结算，跳过退款");
            return;
        }
        boolean refunded = plugin.eco().give(Bukkit.getOfflinePlayer(playerId), bet);
        plugin.getLogger().warning("[摇奖中断] " + playerName + " @ " + machine.name
                + " 退还注额 " + bet + " KU币 -> " + (refunded ? "已退" : "退还失败，需人工补发"));
        Player p = online();
        if (p != null) {
            Sched.player(plugin, p, () -> plugin.msg().send(p, refunded
                    ? "&e机器维护，这一摇已取消，注额 &f" + bet + " &eKU币已退回。"
                    : "&c机器维护，这一摇已取消，但注额退回失败，请联系管理员。"));
        }
    }
}
