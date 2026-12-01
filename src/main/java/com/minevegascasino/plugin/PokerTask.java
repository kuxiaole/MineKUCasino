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
 * 一局扑克（Casino Hold'em，单人对着庄家）。
 *
 * <p>流程采用 {@code PokerRound}：发玩家两张底牌 → 发庄家两张（盖着）→ 翻三张公共牌 →
 * 轮到玩家决定加注还是弃牌 → 加注就再翻两张公共牌 → 摊牌比大小。</p>
 *
 * <p>钱的口径：开局只扣底注 {@code ante}；加注时再扣 {@code 2 * ante}，一局打满总共
 * {@code 3 * ante}。弃牌只损失底注。派彩规则全在 {@link PokerTable} 里。</p>
 */
public final class PokerTask implements Runnable, GameTask {

    /** 一张牌从牌靴飞到桌面的 tick 数。 */
    private static final int FLY = 4;
    /** 发牌间隔。 */
    private static final int DEAL_GAP = 5;
    /** 翻牌之间、翻完到比牌的停顿。 */
    private static final int REVEAL_HOLD = 8;
    /** 结算画面停留的 tick 数。 */
    private static final int RESULT_HOLD = 60;
    /** 玩家回合最长等待（30 秒）。 */
    public static final int TURN_SECONDS = 30;
    private static final int TURN_TIMEOUT = TURN_SECONDS * 20;

    /**
     * 牌的显示缩放，和 21 点桌一致用 1.0。
     *
     * <p>牌模型 {@code bj_card_*} 实际只有 5.0 x 6.4 像素（不是方块整格 16 像素）；牌横放 90° 后
     * 沿桌面 x 方向占 6.4 像素。公共牌位间距 7.0、庄家 7.6，都放得下；自己两张底牌间距 5.8，
     * 会压住 0.6 像素 —— 这里也采用这个轻微叠放的效果。</p>
     */
    private static final float CARD_SCALE = 1.0f;

    private static final int PHASE_DEAL = 0;
    private static final int PHASE_TURN = 1;
    private static final int PHASE_BOARD = 2;
    private static final int PHASE_SHOWDOWN = 3;
    private static final int PHASE_RESULT = 4;
    private static final int PHASE_DONE = 5;

    /** 单人先坐中间那个座位。 */
    private static final int SEAT = PokerLayout.SEAT_MIDDLE;

    private final MineKUCasinoPlugin plugin;
    private final Machine machine;
    private final UUID playerId;
    private final String playerName;
    private final PokerTable.Shoe shoe;

    /** 底注与真正扣掉的钱。 */
    private final int ante;
    private int charge;
    /** 这一局结算时拿到的积分（界面与结算提示里给玩家看）。 */
    private long pointGain;

    private final int[] player = new int[2];
    private final int[] dealer = new int[2];
    private final int[] board = new int[5];
    /** 桌面上已经翻开的公共牌数（决策前 3 张，加注后 5 张）。 */
    private int boardCount;

    private int playerScore = -1;
    private int dealerScore = -1;
    private int result = 0;

    private int frame;
    private int phase = PHASE_DEAL;
    private int dealDone;
    private int turnDeadline;
    private int showdownAt;
    private int revealDone;
    private int resultUntil;
    private boolean called;
    private boolean settled;
    private boolean done;
    /** 状态机定时任务句柄（Folia 下绑在桌子所在区域）。 */
    private Sched.Handle handle = Sched.NONE;
    /** 庄家那张暗牌翻开没有。 */
    private boolean holeShown;

    private final List<Flight> flights = new ArrayList<>();

    private static final class Flight {
        final int start;
        final int slot;
        final int card;
        final double[] to;

        Flight(int start, int slot, int card, double[] to) {
            this.start = start;
            this.slot = slot;
            this.card = card;
            this.to = to;
        }
    }

    public PokerTask(MineKUCasinoPlugin plugin, Machine machine, Player player, int ante, long seed) {
        this.plugin = plugin;
        this.machine = machine;
        this.playerId = player.getUniqueId();
        this.playerName = player.getName();
        this.ante = Math.max(1, ante);
        this.charge = this.ante;
        this.shoe = new PokerTable.Shoe(seed);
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

    public int[] boardCards() {
        return board;
    }

    public int boardCount() {
        return boardCount;
    }

    public int ante() {
        return ante;
    }

    /** 加注还要再扣多少。 */
    public int callCost() {
        return ante * 2;
    }

    /** 打满这一局总共要押多少。 */
    public int totalStake() {
        return ante * 3;
    }

    public boolean called() {
        return called;
    }

    public int result() {
        return result;
    }

    /** 已经翻开几张庄家牌（0/1/2）。 */
    public int dealerRevealed() {
        if (holeShown || phase == PHASE_RESULT || phase == PHASE_DONE) {
            return 2;
        }
        return phase == PHASE_SHOWDOWN ? 1 : 0;
    }

    public boolean canCall() {
        return phase == PHASE_TURN && !settled;
    }

    public boolean canFold() {
        return phase == PHASE_TURN && !settled;
    }

    public int secondsLeft() {
        return Math.max(0, (turnDeadline - frame) / 20);
    }

    /** 玩家当前能组出的最好牌型（7 张里挑 5 张）。 */
    public int playerScore() {
        if (playerScore >= 0) {
            return playerScore;
        }
        int[] all = new int[2 + boardCount];
        all[0] = player[0];
        all[1] = player[1];
        for (int i = 0; i < boardCount; i++) {
            all[2 + i] = board[i];
        }
        return PokerTable.score(all, all.length);
    }

    @Override
    public UUID playerId() {
        return playerId;
    }

    // ------------------------------------------------------------------ 开局

    public void begin() {
        machine.busy = true;
        plugin.track(this);
        plugin.machines().setLabel(machine, "&6&l德州扑克 &e&l▶ 发牌中");

        // 一局最多发 9 张，不够就重洗
        if (shoe.needsShuffle(9)) {
            shoe.shuffle();
            play(Sound.ITEM_BOOK_PAGE_TURN, 0.4f, 0.9f);
        }
        player[0] = shoe.draw();
        dealer[0] = shoe.draw();
        player[1] = shoe.draw();
        dealer[1] = shoe.draw();
        // 5 张公共牌一次发满，开局只亮前 3 张；转牌/河牌直接翻 board[3]、board[4]。
        // 注意：以前这里只发 3 张，board[3]、board[4] 留在默认值 0（= 黑桃 A），
        // 而结算按 7 张算，等于每局给玩家和庄家各白送两张 A♠，牌型全虚高、派彩失控。
        for (int i = 0; i < 5; i++) {
            board[i] = shoe.draw();
        }
        boardCount = 3;

        int t = 1;
        flights.add(new Flight(t, pkSlotPlayer(0), player[0], PokerLayout.seatCard(SEAT, 0)));
        t += DEAL_GAP;
        // 庄家两张都盖着，摊牌时才翻
        flights.add(new Flight(t, pkSlotDealer(0), -1, PokerLayout.dealerCard(0)));
        t += DEAL_GAP;
        flights.add(new Flight(t, pkSlotPlayer(1), player[1], PokerLayout.seatCard(SEAT, 1)));
        t += DEAL_GAP;
        flights.add(new Flight(t, pkSlotDealer(1), -1, PokerLayout.dealerCard(1)));
        t += DEAL_GAP;
        for (int i = 0; i < 3; i++) {
            flights.add(new Flight(t, pkSlotBoard(i), board[i], PokerLayout.boardCard(i)));
            t += DEAL_GAP;
        }
        dealDone = t + FLY;

        handle = Sched.timerAt(plugin, machine.at(), this, 1L, 1L);
    }

    /** 牌位下标：0..5 座位底牌，6..7 庄家，8..12 公共牌。 */
    static int pkSlotPlayer(int index) {
        return MachineManager.PK_SEAT + SEAT * 2 + index;
    }

    static int pkSlotDealer(int index) {
        return MachineManager.PK_DEALER + Math.max(0, Math.min(1, index));
    }

    static int pkSlotBoard(int index) {
        return MachineManager.PK_BOARD + Math.max(0, Math.min(4, index));
    }

    // ------------------------------------------------------------------ 主循环

    @Override
    public void run() {
        try {
            tick();
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "[赌场] " + machine.name + " 扑克动画异常，按中断处理（退款并解锁）", t);
            try {
                abort();
            } catch (Throwable again) {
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
                    // 发完三张公共牌，直接进决策
                    openTurn();
                }
            }
            case PHASE_TURN -> {
                if (frame > turnDeadline) {
                    Player p = online();
                    if (p != null) {
                        plugin.msg().send(p, "&7超时没操作，自动弃牌。");
                    }
                    fold();
                }
            }
            case PHASE_BOARD -> {
                if (frame >= showdownAt) {
                    startShowdown();
                }
            }
            case PHASE_SHOWDOWN -> {
                if (frame >= revealDone) {
                    if (!holeShown) {
                        holeShown = true;
                        plugin.machines().setPokerCard(machine, pkSlotDealer(0), dealer[0],
                                PokerLayout.dealerCard(0)[0], PokerLayout.dealerCard(0)[1],
                                PokerLayout.dealerCard(0)[2], CARD_SCALE);
                        play(Sound.ITEM_BOOK_PAGE_TURN, 0.6f, 0.95f);
                        revealDone = frame + REVEAL_HOLD;
                    } else if (!settled) {
                        resolve();
                    }
                }
            }
            case PHASE_RESULT -> {
                if (frame >= resultUntil) {
                    finish();
                }
            }
            default -> {
            }
        }
    }

    private void updateFlights() {
        if (flights.isEmpty()) {
            return;
        }
        flights.removeIf(f -> frame > f.start + FLY);
        for (Flight f : flights) {
            double u = clamp((frame - f.start) / (double) FLY);
            double e = u * u * (3.0 - 2.0 * u);
            double[] from = PokerLayout.shoe();
            double x = from[0] + (f.to[0] - from[0]) * e;
            double y = from[1] + (f.to[1] - from[1]) * e + 2.6 * Math.sin(Math.PI * u);
            double z = from[2] + (f.to[2] - from[2]) * e;
            plugin.machines().setPokerCard(machine, f.slot, f.card, x, y, z, CARD_SCALE);
            if (u >= 1.0 && frame == f.start + FLY) {
                play(Sound.BLOCK_WOOL_PLACE, 0.25f, 1.5f);
            }
        }
    }

    // ------------------------------------------------------------------ 玩家行动

    private void openTurn() {
        phase = PHASE_TURN;
        turnDeadline = frame + TURN_TIMEOUT;
        plugin.machines().setLabel(machine, "&6&l德州扑克 &e&l▶ 轮到你了");
        play(Sound.BLOCK_NOTE_BLOCK_PLING, 0.5f, 1.4f);
        Player p = online();
        Sched.player(plugin, p, () -> {
            PokerGui.openTurn(plugin, p, this);
        });
    }

    /** 加注：再押两倍底注，翻完剩下两张公共牌。 */
    public void call() {
        if (!canCall()) {
            return;
        }
        Player p = online();
        if (p == null) {
            fold();
            return;
        }
        if (!plugin.eco().has(p, callCost())) {
            plugin.msg().send(p, "&cKU币不够加注，只能弃牌。");
            return;
        }
        if (!plugin.eco().take(p, callCost())) {
            plugin.msg().send(p, "&c扣款失败，这次没加成。");
            return;
        }
        charge += callCost();
        called = true;
        phase = PHASE_BOARD;
        plugin.machines().setLabel(machine, "&6&l德州扑克 &e&l▶ 开最后两张");

        flights.add(new Flight(frame + 2, pkSlotBoard(3), board[3], PokerLayout.boardCard(3)));
        flights.add(new Flight(frame + 2 + DEAL_GAP, pkSlotBoard(4), board[4], PokerLayout.boardCard(4)));
        boardCount = 5;
        playerScore = -1;   // 公共牌从 3 张变 5 张，缓存作废
        play(Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.5f);

        showdownAt = frame + 2 + DEAL_GAP + FLY + REVEAL_HOLD;
        Player still = online();
        if (still != null) {
            Sched.player(plugin, still, still::closeInventory);
        }
    }

    /** 弃牌：底注归庄家，这局到此为止。 */
    public void fold() {
        if (!canFold()) {
            return;
        }
        settled = true;
        called = false;
        result = PokerTable.FOLD;
        phase = PHASE_RESULT;
        resultUntil = frame + RESULT_HOLD;
        plugin.machines().setLabel(machine, "&6&l德州扑克 &7&l▶ 弃牌");
        settleMoney(0);
        announce();
    }

    private void startShowdown() {
        phase = PHASE_SHOWDOWN;
        plugin.machines().setLabel(machine, "&6&l德州扑克 &e&l▶ 开牌");
        // 先翻庄家第二张，再翻第一张（按默认规则）
        plugin.machines().setPokerCard(machine, pkSlotDealer(1), dealer[1],
                PokerLayout.dealerCard(1)[0], PokerLayout.dealerCard(1)[1],
                PokerLayout.dealerCard(1)[2], CARD_SCALE);
        revealDone = frame + REVEAL_HOLD;
        play(Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.0f);
    }

    // ------------------------------------------------------------------ 结算

    private void resolve() {
        if (settled) {
            return;
        }
        settled = true;

        int[] mine = new int[7];
        int[] his = new int[7];
        java.util.Arrays.fill(mine, -1);   // -1 = 空位，score() 会跳过；绝不能留 0（0 是黑桃 A）
        java.util.Arrays.fill(his, -1);
        mine[0] = player[0];
        mine[1] = player[1];
        his[0] = dealer[0];
        his[1] = dealer[1];
        // 用真实的公共牌张数，别硬编码 5
        for (int i = 0; i < boardCount; i++) {
            mine[2 + i] = board[i];
            his[2 + i] = board[i];
        }
        playerScore = PokerTable.score(mine, 2 + boardCount);
        dealerScore = PokerTable.score(his, 2 + boardCount);
        result = PokerTable.result(playerScore, dealerScore);

        long pay = PokerTable.payout(ante, result, playerScore);
        phase = PHASE_RESULT;
        resultUntil = frame + RESULT_HOLD;

        if (pay > 0) {
            plugin.eco().give(Bukkit.getOfflinePlayer(playerId), pay);
            machine.moneyOut += pay;
        }
        World world = Bukkit.getWorld(machine.worldName);
        if (world != null) {
            world.playSound(machine.center(world),
                    pay > 0 ? Sound.ENTITY_PLAYER_LEVELUP : Sound.BLOCK_NOTE_BLOCK_BELL,
                    0.9f, pay > 0 ? 1.1f : 0.8f);
        }
        plugin.machines().setLabel(machine, "&6&l德州扑克 "
                + PokerTable.resultTag(result) + "&l▶ " + PokerTable.resultName(result));

        settleMoney(pay);
        announce();
    }

    /** 记账：机器累计 + 排行榜 + 流水 + 积分。弃牌也走这里（只记底注）。 */
    private void settleMoney(long pay) {
        machine.spins++;
        machine.moneyIn += charge;
        plugin.rank().add(machine, playerId, playerName, charge);
        plugin.requestSave();
        pointGain = plugin.book(machine, playerId, playerName, charge, (int) pay, note());
    }

    /** 流水备注：牌型、结果，便于事后对账。 */
    private String note() {
        StringBuilder sb = new StringBuilder();
        sb.append(PokerTable.categoryName(playerScore < 0 ? playerScore() : playerScore));
        if (result == PokerTable.FOLD) {
            sb.append(" 弃牌");
        } else {
            sb.append(" 对 ");
            sb.append(PokerTable.categoryName(dealerScore));
            sb.append(' ');
            sb.append(PokerTable.resultName(result));
        }
        if (result == PokerTable.WIN || result == PokerTable.NO_QUALIFY) {
            int bonus = PokerTable.antePays(playerScore < 0 ? playerScore() : playerScore);
            if (bonus > 0) {
                sb.append(" 奖励x").append(bonus);
            }
        }
        return sb.toString();
    }

    /** 结算播报：大牌型全服喊一声，其余只在标题里给玩家看。 */
    private void announce() {
        Player p = online();
        long pay = settledPay();
        String mine = PokerTable.categoryName(playerScore < 0 ? playerScore() : playerScore);

        Sched.player(plugin, p, () -> {
            if (result == PokerTable.FOLD) {
                plugin.msg().send(p, Msg.c("&7这把弃了，底注 &f" + charge + " &7KU币归庄家。"));
                showResult(p, "&8&l弃牌", Msg.c("&7底注 &f" + ante + " &7KU币" + pointSuffix()));
            } else {
                String line = Msg.c("&7你 &f" + mine + " &7对庄家 &f"
                        + PokerTable.categoryName(dealerScore));
                if (pay > 0) {
                    plugin.msg().send(p, Msg.fill(plugin.cfg().msgWin, "line", line,
                            "pay", String.valueOf(pay)));
                    showResult(p, PokerTable.resultTag(result) + "&l" + PokerTable.resultName(result),
                            Msg.c("&f+" + pay + " &fKU币 · &7" + mine + pointSuffix()));
                } else {
                    plugin.msg().send(p, Msg.c(line + " &7· " + PokerTable.resultTag(result)
                            + PokerTable.resultName(result) + "&7，没有回奖。"));
                    showResult(p, "&8&l" + PokerTable.resultName(result),
                            Msg.c(line + pointSuffix()));
                }
            }
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof PokerGui.Holder h
                    && h.task == this) {
                p.closeInventory();
            }
        });

        int score = playerScore < 0 ? playerScore() : playerScore;
        if (result == PokerTable.WIN && PokerTable.category(score) >= PokerTable.FULL_HOUSE) {
            Sched.broadcast(plugin, Msg.c("&8[&6&l扑克&8] &r&e" + playerName
                    + " &f在 &6" + machine.name + " &f拿到 &6" + PokerTable.categoryName(score)
                    + " &f，抱走 &6" + pay + " &fKU币！"));
        }
    }

    /** 结算副标题的尾巴：这一把拿到的积分（不够 1 分就不写，别挂个 +0）。 */
    private String pointSuffix() {
        return pointGain > 0 ? " &8· &7+" + pointGain + " 积分" : "";
    }

    /** 这一局的派彩（未落袋时按牌型重算，给播报用）。 */
    private long settledPay() {
        if (playerScore < 0) {
            return 0;
        }
        return PokerTable.payout(ante, result, playerScore);
    }

    private void finish() {
        if (done) {
            return;
        }
        done = true;
        Sched.cancel(handle);
        plugin.machines().clearPoker(machine);
        machine.busy = false;
        plugin.untrack(this);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.POKER));
    }

    // ------------------------------------------------------------------ 杂项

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
                        Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(2200), Duration.ofMillis(400))));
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
        plugin.machines().clearPoker(machine);
        machine.busy = false;
        plugin.untrack(this);
        plugin.machines().setLabel(machine, plugin.cfg().labelFor(Machine.Kind.POKER));
        if (settled) {
            return;
        }
        boolean refunded = plugin.eco().give(Bukkit.getOfflinePlayer(playerId), charge);
        plugin.getLogger().warning("[扑克中断] " + playerName + " @ " + machine.name
                + " 退还 " + charge + " KU币 -> " + (refunded ? "已退" : "退还失败，需人工补发"));
        Player p = online();
        Sched.player(plugin, p, () -> {
            plugin.msg().send(p, refunded
                    ? "&e机器维护，这一局已取消，押注 &f" + charge + " &eKU币已退回。"
                    : "&c机器维护，这一局已取消，但押注退回失败，请联系管理员。");
        });
    }
}
