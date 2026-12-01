package com.minevegascasino.plugin;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 一局 21 点：发牌 → 玩家要牌 / 停牌 / 加倍 → 庄家补牌 → 结算。
 *
 * <p>整个过程是一个 tick 驱动的状态机：牌从牌靴飞到桌面上，落定后打开行动界面；
 * 玩家关掉界面也能看见桌上的牌，右键机器可以再打开，60 秒不操作自动停牌。</p>
 */
public final class BlackjackTask implements Runnable, GameTask {

    /** 一张牌从牌靴飞到桌面的 tick 数。 */
    private static final int FLY = 4;
    /** 发牌间隔、庄家补牌间隔。 */
    private static final int DEAL_GAP = 5;
    private static final int DEALER_GAP = 7;
    /** 庄家翻开暗牌后先停一下。 */
    private static final int REVEAL_HOLD = 7;
    /** 结算画面停留的 tick 数（之后清台）。 */
    private static final int RESULT_HOLD = 45;
    /** 玩家回合最长等待（60 秒）。 */
    private static final int TURN_TIMEOUT = 1200;

    private static final int PHASE_DEAL = 0;
    private static final int PHASE_TURN = 1;
    private static final int PHASE_WAIT = 2;
    private static final int PHASE_DEALER = 3;
    private static final int PHASE_RESULT = 4;
    private static final int PHASE_DONE = 5;

    private final MineKUCasinoPlugin plugin;
    private final Machine machine;
    private final UUID playerId;
    private final String playerName;
    private final BlackjackTable.Shoe shoe;
    /** 调试用：这一手强制天生 21 点。 */
    private final boolean forceNatural;

    private final int[] player = new int[12];
    private final int[] dealer = new int[12];
    private int pn;
    private int dn;

    /** 当前注额（加倍后翻倍）与真正扣掉的钱。 */
    private int bet;
    private int charge;
    private boolean doubled;

    private int frame;
    private int phase = PHASE_DEAL;
    private int dealDone;
    private int turnDeadline;
    private int waitUntil;
    private int dealerStart;
    private int nextDraw;
    private int resultUntil;
    private boolean holeShown;
    private boolean playerBust;
    private boolean settled;
    private boolean done;
    /** 状态机定时任务句柄（Folia 下绑在桌子所在区域）。 */
    private Sched.Handle handle = Sched.NONE;

    /** 正在飞的牌。 */
    private final List<Flight> flights = new ArrayList<>();

    private static final class Flight {
        final int start;
        final int slot;
        final int card;
        final boolean toDealer;
        final int index;

        Flight(int start, int slot, int card, boolean toDealer, int index) {
            this.start = start;
            this.slot = slot;
            this.card = card;
            this.toDealer = toDealer;
            this.index = index;
        }
    }

    public BlackjackTask(MineKUCasinoPlugin plugin, Machine machine, Player player, int bet, long seed) {
        this(plugin, machine, player, bet, seed, false);
    }

    /**
     * @param forceNatural 调试用：这一手务必是天生 21 点
     */
    public BlackjackTask(MineKUCasinoPlugin plugin, Machine machine, Player player, int bet, long seed,
                         boolean forceNatural) {
        this.plugin = plugin;
        this.machine = machine;
        this.playerId = player.getUniqueId();
        this.playerName = player.getName();
        this.bet = bet;
        this.charge = bet;
        this.shoe = new BlackjackTable.Shoe(seed);
        this.forceNatural = forceNatural;
    }

    // ------------------------------------------------------------------ 对外读取（界面用）

    public Machine machine() {
        return machine;
    }

    public int[] playerCards() {
        return player;
    }

    public int[] dealerCards() {
        return dealer;
    }

    public int playerCount() {
        return pn;
    }

    public int dealerCount() {
        return dn;
    }

    public int dealerUpCard() {
        return dn > 0 ? dealer[0] : 0;
    }

    public int bet() {
        return bet;
    }

    public boolean canDouble() {
        return phase == PHASE_TURN && pn == 2 && !doubled && !settled;
    }

    public int secondsLeft() {
        return Math.max(0, (turnDeadline - frame) / 20);
    }

    @Override
    public UUID playerId() {
        return playerId;
    }

    // ------------------------------------------------------------------ 开局

    public void begin() {
        machine.busy = true;
        plugin.track(this);
        plugin.machines().setLabel(machine, "&6&l二十一点 &e&l▶ 发牌中");

        shoe.ensure(24);
        if (forceNatural) {
            // 玩家 A♠ + K♠ = 21，庄家 5♠ + 6♠ = 11 起手（两张牌不可能是黑杰克）
            shoe.forceNext(0, 4, 12, 5);
        }
        pn = 0;
        dn = 0;
        player[pn++] = shoe.draw();
        dealer[dn++] = shoe.draw();
        player[pn++] = shoe.draw();
        dealer[dn++] = shoe.draw();

        int t = 0;
        for (int i = 0; i < 2; i++) {
            flights.add(new Flight(1 + t, MachineManager.BJ_PLAYER + i, player[i], false, i));
            t += DEAL_GAP;
            // 庄家第二张是暗牌，先摆牌背
            flights.add(new Flight(1 + t, MachineManager.BJ_DEALER + i, i == 1 ? -1 : dealer[i], true, i));
            t += DEAL_GAP;
        }
        dealDone = 1 + t + FLY;

        play(Sound.BLOCK_IRON_TRAPDOOR_OPEN, 0.5f, 1.4f);
        handle = Sched.timerAt(plugin, machine.at(), this, 1L, 1L);
    }

    // ------------------------------------------------------------------ 主循环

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
        updateFlights();

        switch (phase) {
            case PHASE_DEAL -> {
                if (frame >= dealDone) {
                    if (BlackjackTable.blackjack(player, pn)) {
                        plugin.machines().setLabel(machine, "&6&l二十一点 &e&l▶ 天生 21 点");
                        startDealer("&6&l二十一点 &e&l▶ 开牌");
                    } else {
                        phase = PHASE_TURN;
                        turnDeadline = frame + TURN_TIMEOUT;
                        plugin.machines().setLabel(machine, "&6&l二十一点 &e&l▶ 你的回合");
                        openTurn();
                    }
                }
            }
            case PHASE_TURN -> {
                if (frame > turnDeadline) {
                    Player p = online();
                    if (p != null) {
                        plugin.msg().send(p, "&7超时了，自动停牌。");
                    }
                    stand();
                }
            }
            case PHASE_WAIT -> {
                if (frame >= waitUntil) {
                    afterAction();
                }
            }
            case PHASE_DEALER -> dealerStep();
            case PHASE_RESULT -> {
                if (frame >= resultUntil) {
                    finish();
                }
            }
            default -> {
            }
        }
    }

    /** 每 tick 把飞行中的牌往前挪一格。 */
    private void updateFlights() {
        if (flights.isEmpty()) {
            return;
        }
        flights.removeIf(f -> frame > f.start + FLY);
        for (Flight f : flights) {
            double u = clamp((frame - f.start) / (double) FLY);
            double e = u * u * (3.0 - 2.0 * u);
            double[] from = BlackjackLayout.shoe();
            double[] to = BlackjackLayout.card(f.toDealer, f.index);
            double x = from[0] + (to[0] - from[0]) * e;
            double y = from[1] + (to[1] - from[1]) * e + 2.4 * Math.sin(Math.PI * u);
            double z = from[2] + (to[2] - from[2]) * e;
            plugin.machines().setBlackjackCard(machine, f.slot, f.card, x, y, z, 1.0f);
            if (u >= 1.0 && frame == f.start + FLY) {
                play(Sound.BLOCK_WOOL_PLACE, 0.25f, 1.5f);
            }
        }
    }

    // ------------------------------------------------------------------ 玩家行动

    /** 要牌。 */
    public void hit() {
        if (phase != PHASE_TURN || done) {
            return;
        }
        Player p = online();
        if (p == null) {
            return;
        }
        if (pn >= 11) {
            stand();
            return;
        }
        int card = shoe.draw();
        player[pn] = card;
        int index = pn;
        pn++;
        if (index < MachineManager.BJ_PER_SIDE) {
            flights.add(new Flight(frame, MachineManager.BJ_PLAYER + index, card, false, index));
        }
        play(Sound.ITEM_BOOK_PAGE_TURN, 0.5f, 1.3f);
        phase = PHASE_WAIT;
        waitUntil = frame + FLY + 2;
        machine.busy = true;
    }

    /** 停牌，交给庄家。 */
    public void stand() {
        if (phase != PHASE_TURN && phase != PHASE_WAIT) {
            return;
        }
        startDealer("&6&l二十一点 &e&l▶ 庄家补牌");
    }

    /** 加倍：注额翻倍，只发一张牌然后停牌。 */
    public void doubleDown() {
        if (!canDouble()) {
            return;
        }
        Player p = online();
        if (p == null) {
            return;
        }
        if (!plugin.eco().has(p, bet)) {
            plugin.msg().send(p, "&cKU币不够加倍。");
            return;
        }
        if (!plugin.eco().take(p, bet)) {
            plugin.msg().send(p, "&c扣款失败，这次没加倍。");
            return;
        }
        charge += bet;
        bet *= 2;
        doubled = true;
        int card = shoe.draw();
        player[pn] = card;
        int index = pn;
        pn++;
        if (index < MachineManager.BJ_PER_SIDE) {
            flights.add(new Flight(frame, MachineManager.BJ_PLAYER + index, card, false, index));
        }
        play(Sound.ENTITY_PLAYER_LEVELUP, 0.5f, 1.6f);
        phase = PHASE_WAIT;
        waitUntil = frame + FLY + 2;
    }

    /** 一张牌落定后：爆了就结算，否则回到玩家回合。 */
    private void afterAction() {
        if (BlackjackTable.bust(player, pn)) {
            plugin.machines().setLabel(machine, "&6&l二十一点 &c&l▶ 爆牌");
            startDealer("&6&l二十一点 &c&l▶ 爆牌");
            return;
        }
        if (doubled) {
            startDealer("&6&l二十一点 &e&l▶ 庄家补牌");
            return;
        }
        phase = PHASE_TURN;
        turnDeadline = frame + TURN_TIMEOUT;
        plugin.machines().setLabel(machine, "&6&l二十一点 &e&l▶ 你的回合");
        openTurn();
    }

    private void startDealer(String label) {
        phase = PHASE_DEALER;
        playerBust = BlackjackTable.bust(player, pn);
        dealerStart = frame + 2;
        nextDraw = dealerStart + REVEAL_HOLD;
        holeShown = false;
        plugin.machines().setLabel(machine, label);
    }

    /** 庄家：先翻暗牌，再补到 17 点。 */
    private void dealerStep() {
        if (!holeShown && frame >= dealerStart) {
            holeShown = true;
            double[] pos = BlackjackLayout.dealerCard(1);
            plugin.machines().setBlackjackCard(machine, MachineManager.BJ_DEALER + 1, dealer[1],
                    pos[0], pos[1], pos[2], 1.0f);
            play(Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.0f);
            return;
        }
        if (!holeShown) {
            return;
        }
        // 玩家已经爆了：庄家只翻牌不再补牌（结果早定了，动画别拖）
        if (playerBust) {
            if (frame >= nextDraw) {
                resolve();
            }
            return;
        }
        if (frame < nextDraw) {
            return;
        }
        if (BlackjackTable.dealerHits(dealer, dn) && dn < 11) {
            int card = shoe.draw();
            dealer[dn] = card;
            int index = dn;
            dn++;
            if (index < MachineManager.BJ_PER_SIDE) {
                flights.add(new Flight(frame, MachineManager.BJ_DEALER + index, card, true, index));
            }
            play(Sound.ITEM_BOOK_PAGE_TURN, 0.5f, 1.1f);
            nextDraw = frame + DEALER_GAP;
            return;
        }
        resolve();
    }

    // ------------------------------------------------------------------ 结算

    private void resolve() {
        if (settled) {
            return;
        }
        settled = true;
        phase = PHASE_RESULT;
        resultUntil = frame + RESULT_HOLD;

        int result = BlackjackTable.result(player, pn, dealer, dn);
        long pay = BlackjackTable.payout(bet, result);
        if (pay > 0) {
            plugin.eco().give(Bukkit.getOfflinePlayer(playerId), pay);
            machine.moneyOut += pay;
        }
        machine.spins++;
        machine.moneyIn += charge;
        plugin.rank().add(machine, playerId, playerName, charge);
        plugin.requestSave();
        plugin.book(machine, playerId, playerName, charge, pay, null);

        int pTotal = BlackjackTable.total(player, pn);
        int dTotal = BlackjackTable.total(dealer, dn);

        World world = Bukkit.getWorld(machine.worldName);
        if (world != null) {
            world.playSound(machine.center(world),
                    pay > 0 ? Sound.ENTITY_PLAYER_LEVELUP : Sound.BLOCK_NOTE_BLOCK_BELL,
                    0.9f, result == BlackjackTable.NATURAL ? 0.7f : 1.1f);
        }
        plugin.machines().setLabel(machine, "&6&l二十一点 "
                + BlackjackTable.resultTag(result) + "&l▶ " + BlackjackTable.resultName(result));

        Player p = online();
        Sched.player(plugin, p, () -> {
            String line = Msg.c("&7你 &f" + pTotal + " &7对庄家 &f" + dTotal);
            if (pay > 0) {
                plugin.msg().send(p, Msg.fill(plugin.cfg().msgWin, "line", line,
                        "pay", String.valueOf(pay)));
                showResult(p, BlackjackTable.resultTag(result) + "&l" + BlackjackTable.resultName(result),
                        Msg.c("&f+" + pay + " &fKU币"));
            } else {
                plugin.msg().send(p, Msg.c(line + " &7· " + BlackjackTable.resultTag(result)
                        + BlackjackTable.resultName(result) + "&7，没有回奖。"));
                showResult(p, "&8&l" + BlackjackTable.resultName(result),
                        Msg.c("&7你 &f" + pTotal + " &7对庄家 &f" + dTotal));
            }
            // 行动界面还开着就关掉，让玩家看桌上的牌
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof BlackjackGui.Holder h
                    && h.task == this) {
                p.closeInventory();
            }
        });

        if (result == BlackjackTable.NATURAL) {
            Sched.broadcast(plugin, Msg.c("&8[&6&l21点&8] &r&e" + playerName
                    + " &f在 &6" + machine.name + " &f拿到 &6黑杰克 &f，抱走 &6" + pay + " &fKU币！"));
        }
    }

    private void finish() {
        if (done) {
            return;
        }
        done = true;
        Sched.cancel(handle);
        plugin.machines().clearBlackjack(machine);
        machine.busy = false;
        plugin.untrack(this);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.BLACKJACK));
    }

    // ------------------------------------------------------------------ 杂项

    private void openTurn() {
        Player p = online();
        if (p == null) {
            return;
        }
        Sched.player(plugin, p, () -> BlackjackGui.openTurn(plugin, p, this));
    }

    private Player online() {
        return Bukkit.getPlayer(playerId);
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

    private static double clamp(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    @Override
    public void abort() {
        if (done) {
            return;
        }
        done = true;
        Sched.cancel(handle);
        plugin.machines().clearBlackjack(machine);
        machine.busy = false;
        plugin.untrack(this);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.BLACKJACK));
        // 已经揭晓过的局不再退款（钱已经按结果派完了），只清台
        if (settled) {
            return;
        }
        boolean refunded = plugin.eco().give(Bukkit.getOfflinePlayer(playerId), charge);
        plugin.getLogger().warning("[21点中断] " + playerName + " @ " + machine.name
                + " 退还 " + charge + " KU币 -> " + (refunded ? "已退" : "退还失败，需人工补发"));
        Player p = online();
        Sched.player(plugin, p, () -> {
            plugin.msg().send(p, refunded
                    ? "&e机器维护，这一局已取消，注额 &f" + charge + " &eKU币已退回。"
                    : "&c机器维护，这一局已取消，但注额退回失败，请联系管理员。");
        });
    }
}
