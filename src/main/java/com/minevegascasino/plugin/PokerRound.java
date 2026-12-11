package com.minevegascasino.plugin;

import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 一局多人德州扑克（2~3 人，玩家互相比牌）。
 *
 * <p>流程：全桌扣一份底注 → 每人两张暗牌（桌上扣着，只有本人在界面里看得到）→
 * 翻三张公共牌 → 按座位顺序轮流决定「跟注 / 弃牌」→ 再翻两张 → 摊牌。</p>
 *
 * <p>钱的口径：底注只扣一次，跟注再扣一份；池子 = 全桌实际投入之和，
 * 派出 {@link PokerTable#MULTI_PAYOUT}（75%），其余是抽水。输的人是全损，
 * 赢家按牌型分池，平手均分（余数给座位靠前的）。</p>
 */
public final class PokerRound implements Runnable, GameTask {

    /** 每人行动的最长等待（秒）。 */
    public static final int TURN_SECONDS = 30;
    private static final int TURN_TIMEOUT = TURN_SECONDS * 20;

    private static final int FLY = 4;
    private static final int DEAL_GAP = 5;
    private static final int REVEAL_HOLD = 12;
    private static final int RESULT_HOLD = 80;
    /** 和 21 点 / 单人德州一样，牌模型按 1:1 摆。 */
    private static final float CARD_SCALE = 1.0f;

    private static final int PHASE_DEAL = 0;
    private static final int PHASE_TURN = 1;
    private static final int PHASE_BOARD = 2;
    private static final int PHASE_SHOWDOWN = 3;
    private static final int PHASE_RESULT = 4;

    /** 入座信息：玩家人 + 他坐的座位号（0..2）。 */
    public record Sit(Player player, int seat) {
    }

    /** 一个参战的人。 */
    public static final class Seat {
        final int index;
        final UUID id;
        final String name;
        final int[] hole = new int[2];
        int paid;
        boolean folded;
        boolean acted;
        int score = -1;
        long pay;
        /** 这一局结算时拿到的积分。 */
        long gain;

        Seat(int index, Player p) {
            this.index = index;
            this.id = p.getUniqueId();
            this.name = p.getName();
        }

        public UUID id() {
            return id;
        }

        public String name() {
            return name;
        }

        public int index() {
            return index;
        }

        public int paid() {
            return paid;
        }

        public boolean folded() {
            return folded;
        }

        Player online() {
            return Bukkit.getPlayer(id);
        }
    }

    /** 决策界面的 Holder。 */
    public static final class Holder implements InventoryHolder {
        public final PokerRound round;
        public final UUID owner;
        private Inventory inv;

        Holder(PokerRound round, UUID owner) {
            this.round = round;
            this.owner = owner;
        }

        void bind(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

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

    private final MineKUCasinoPlugin plugin;
    private final Machine machine;
    private final int ante;
    private final PokerTable.Shoe shoe;
    private final List<Seat> seats;

    private final int[] board = new int[5];
    private int boardCount;

    private final List<Flight> flights = new ArrayList<>();

    private int frame;
    private int phase = PHASE_DEAL;
    private int dealDone;
    private int turnIdx = -1;
    private int turnDeadline;
    private int showdownAt;
    private int revealDone;
    private int resultUntil;
    private Seat current;
    private boolean settled;
    private boolean done;
    /** 状态机定时任务句柄（Folia 下绑在桌子所在区域）。 */
    private Sched.Handle handle = Sched.NONE;

    private PokerRound(MineKUCasinoPlugin plugin, Machine machine, int ante, List<Sit> sitters, long seed) {
        this.plugin = plugin;
        this.machine = machine;
        this.ante = Math.max(1, ante);
        this.shoe = new PokerTable.Shoe(seed);
        List<Seat> list = new ArrayList<>(sitters.size());
        for (Sit s : sitters) {
            list.add(new Seat(s.seat(), s.player()));
        }
        list.sort(Comparator.comparingInt(Seat::index));
        this.seats = list;
    }

    // ------------------------------------------------------------------ 开局

    /**
     * 扣全桌底注并发牌。
     *
     * <p>任何一个扣款失败就整桌取消：已经扣掉的原路退回，一个都不留。</p>
     *
     * @return 真的开起来了返回 true
     */
    public static boolean start(MineKUCasinoPlugin plugin, Machine machine, int ante, List<Sit> sitters) {
        if (machine.busy || sitters.size() < 2) {
            return false;
        }
        int unit = Math.max(1, ante);
        LocalDate chargeDay = LocalDate.now();
        List<Player> charged = new ArrayList<>(sitters.size());
        for (Sit s : sitters) {
            Player p = s.player();
            if (!plugin.takeGameFunds(p, unit, "加入本局", chargeDay)) {
                for (Player back : charged) {
                    if (plugin.eco().give(back, unit)) {
                        plugin.releaseDailySpend(back.getUniqueId(), unit, chargeDay);
                    }
                }
                tell(plugin, p, "&c基础投入 &f" + unit + " &c扣款失败，这桌取消了。");
                return false;
            }
            charged.add(p);
        }
        PokerRound round = new PokerRound(plugin, machine, unit, sitters, System.nanoTime());
        machine.busy = true;
        for (Seat seat : round.seats) {
            seat.paid = unit;
        }
        round.begin();
        return true;
    }

    private void begin() {
        plugin.track(this);
        plugin.machines().setLabel(machine, "&6&l扑克对战 &e&l▶ 发牌中");

        int need = seats.size() * 2 + 5;
        if (shoe.needsShuffle(need)) {
            shoe.shuffle();
            play(Sound.ITEM_BOOK_PAGE_TURN, 0.4f, 0.9f);
        }

        int t = 1;
        // 每人两张暗牌：桌面只放牌背，牌面在各自的界面里
        for (Seat seat : seats) {
            for (int i = 0; i < 2; i++) {
                seat.hole[i] = shoe.draw();
                flights.add(new Flight(t, seatSlot(seat.index, i), -1,
                        PokerLayout.seatCard(seat.index, i)));
                t += DEAL_GAP;
            }
        }
        for (int i = 0; i < 5; i++) {
            board[i] = shoe.draw();
        }
        boardCount = 3;
        for (int i = 0; i < 3; i++) {
            flights.add(new Flight(t, boardSlot(i), board[i], PokerLayout.boardCard(i)));
            t += DEAL_GAP;
        }
        dealDone = t + FLY;

        for (Seat seat : seats) {
            Player p = seat.online();
            if (p != null) {
                tell(plugin, p, "&6&l扑克对战 &7开局，基础投入 &f" + ante
                        + " &7，同桌 &f" + seats.size() + " &7人，你坐 " + (seat.index + 1)
                        + " 号位（" + PokerLobby.seatName(seat.index) + "）。");
            }
        }

        handle = Sched.timerAt(plugin, machine.at(), this, 1L, 1L);
    }

    static int seatSlot(int seat, int index) {
        return MachineManager.PK_SEAT + Math.max(0, Math.min(PokerLayout.SEATS - 1, seat)) * 2
                + Math.max(0, Math.min(1, index));
    }

    static int boardSlot(int index) {
        return MachineManager.PK_BOARD + Math.max(0, Math.min(4, index));
    }

    // ------------------------------------------------------------------ 主循环

    @Override
    public void run() {
        try {
            tick();
        } catch (Throwable t) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "[游艺中心] " + machine.name + " 多人扑克异常，按中断处理（退款并解锁）", t);
            try {
                abort();
            } catch (Throwable again) {
                done = true;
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
                    phase = PHASE_TURN;
                    advance();
                }
            }
            case PHASE_TURN -> {
                if (onlineAlive() == 0) {
                    // 全员掉线：桌面上没人能继续，按中断退款，不留一笔谁也拿不到的池子
                    plugin.getLogger().warning("[多人扑克] " + machine.name + " 全员离线，按中断退款");
                    abort();
                    return;
                }
                if (current != null && current.online() == null) {
                    plugin.machines().setLabel(machine, "&6&l扑克对战 &7&l▶ " + current.name + " 掉线");
                    foldSeat(current, true);
                } else if (frame > turnDeadline && current != null) {
                    Player late = current.online();
                    if (late != null) {
                        tell(plugin, late, "&7超时没操作，自动弃牌。");
                    }
                    foldSeat(current, true);
                }
            }
            case PHASE_BOARD -> {
                if (frame >= showdownAt) {
                    startShowdown();
                }
            }
            case PHASE_SHOWDOWN -> {
                if (frame >= revealDone) {
                    resolve();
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

    // ------------------------------------------------------------------ 行动轮

    private void advance() {
        while (true) {
            turnIdx++;
            if (turnIdx >= seats.size()) {
                endBidding();
                return;
            }
            Seat seat = seats.get(turnIdx);
            if (seat.folded) {
                continue;
            }
            if (aliveCount() <= 1) {
                endBidding();
                return;
            }
            openTurnFor(seat);
            return;
        }
    }

    private void openTurnFor(Seat seat) {
        current = seat;
        turnDeadline = frame + TURN_TIMEOUT;
        plugin.machines().setLabel(machine, "&6&l扑克对战 &e&l▶ 等 " + seat.name);
        play(Sound.BLOCK_NOTE_BLOCK_PLING, 0.4f, 1.4f);

        Player p = seat.online();
        if (p == null) {
            foldSeat(seat, true);
            return;
        }
        Sched.player(plugin, p, () -> openTurn(plugin, p, this, seat));

        for (Seat other : seats) {
            if (other == seat || other.folded) {
                continue;
            }
            Player op = other.online();
            if (op != null) {
                tell(plugin, op, "&7轮到 &f" + seat.name + " &7决定，等他一下。");
            }
        }
    }

    /** 跟注：再押一份底注，继续留在池里。 */
    public void call(UUID id) {
        Seat seat = acting(id);
        if (seat == null) {
            return;
        }
        Player p = seat.online();
        if (p == null) {
            foldSeat(seat, true);
            return;
        }
        if (!plugin.takeGameFunds(p, ante, "跟进")) {
            tell(plugin, p, "&c本次无法跟进，只能弃牌。");
            foldSeat(seat, true);
            return;
        }
        seat.paid += ante;
        seat.acted = true;
        closeTurnGui(seat);
        tell(plugin, p, "&a你跟进 &f" + ante + " &aKU币，现在池里 &f" + pot() + " &aKU币。");
        play(Sound.ENTITY_PLAYER_LEVELUP, 0.4f, 1.6f);
        advance();
    }

    /** 弃牌：已投的钱留在池里，退出这一把。 */
    public void fold(UUID id) {
        Seat seat = acting(id);
        if (seat == null) {
            return;
        }
        foldSeat(seat, false);
    }

    private void foldSeat(Seat seat, boolean auto) {
        if (seat == null || seat.folded) {
            return;
        }
        boolean wasCurrent = current == seat;
        seat.folded = true;
        seat.acted = true;
        closeTurnGui(seat);
        Player p = seat.online();
        Sched.player(plugin, p, () -> {
            plugin.msg().send(p, "&7你弃牌了，这局投进去的 &f" + seat.paid + " &7KU币留在池里。");
        });
        if (!wasCurrent) {
            return;
        }
        current = null;
        advance();
    }

    private Seat acting(UUID id) {
        if (phase != PHASE_TURN || current == null || settled) {
            return null;
        }
        return current.id.equals(id) ? current : null;
    }

    private int aliveCount() {
        int n = 0;
        for (Seat s : seats) {
            if (!s.folded) {
                n++;
            }
        }
        return n;
    }

    /** 还没弃牌、且人还在线的数量。全员离线时这局没法继续。 */
    private int onlineAlive() {
        int n = 0;
        for (Seat s : seats) {
            if (!s.folded && s.online() != null) {
                n++;
            }
        }
        return n;
    }

    private List<Seat> alive() {
        List<Seat> out = new ArrayList<>(seats.size());
        for (Seat s : seats) {
            if (!s.folded) {
                out.add(s);
            }
        }
        return out;
    }

    private long pot() {
        long sum = 0;
        for (Seat s : seats) {
            sum += s.paid;
        }
        return sum;
    }

    /** 所有人决定完了：还有人比就发最后两张，只剩一个就直接揭晓。 */
    private void endBidding() {
        current = null;
        if (settled) {
            return;
        }
        if (aliveCount() <= 1) {
            phase = PHASE_SHOWDOWN;
            plugin.machines().setLabel(machine, "&6&l扑克对战 &e&l▶ 收池");
            startShowdown();
            return;
        }
        phase = PHASE_BOARD;
        plugin.machines().setLabel(machine, "&6&l扑克对战 &e&l▶ 转牌 · 河牌");
        flights.add(new Flight(frame + 2, boardSlot(3), board[3], PokerLayout.boardCard(3)));
        flights.add(new Flight(frame + 2 + DEAL_GAP, boardSlot(4), board[4], PokerLayout.boardCard(4)));
        boardCount = 5;
        showdownAt = frame + 2 + DEAL_GAP + FLY + REVEAL_HOLD;
        play(Sound.ENTITY_PLAYER_LEVELUP, 0.5f, 1.5f);
    }

    private void startShowdown() {
        phase = PHASE_SHOWDOWN;
        plugin.machines().setLabel(machine, "&6&l扑克对战 &e&l▶ 摊牌");
        for (Seat seat : alive()) {
            for (int i = 0; i < 2; i++) {
                double[] at = PokerLayout.seatCard(seat.index, i);
                plugin.machines().setPokerCard(machine, seatSlot(seat.index, i), seat.hole[i],
                        at[0], at[1], at[2], CARD_SCALE);
            }
        }
        play(Sound.ITEM_BOOK_PAGE_TURN, 0.7f, 1.0f);
        revealDone = frame + REVEAL_HOLD;
    }

    // ------------------------------------------------------------------ 结算

    private void resolve() {
        if (settled) {
            return;
        }
        settled = true;

        List<Seat> alive = alive();
        int[] seven = new int[7];
        for (Seat seat : alive) {
            seven[0] = seat.hole[0];
            seven[1] = seat.hole[1];
            for (int i = 0; i < 5; i++) {
                seven[2 + i] = board[i];
            }
            seat.score = PokerTable.score(seven, 7);
        }

        long pool = pot();
        int best = -1;
        for (Seat seat : alive) {
            if (seat.score > best) {
                best = seat.score;
            }
        }
        List<Seat> winners = new ArrayList<>(alive.size());
        for (Seat seat : alive) {
            if (seat.score == best) {
                winners.add(seat);
            }
        }
        if (winners.isEmpty() && !seats.isEmpty()) {
            winners.add(seats.get(0));
        }

        long[] shares = PokerTable.multiPayout(pool, Math.max(1, winners.size()));
        long payout = 0;
        for (long v : shares) {
            payout += v;
        }
        for (int i = 0; i < winners.size(); i++) {
            Seat seat = winners.get(i);
            seat.pay = shares[i];
            plugin.eco().give(Bukkit.getOfflinePlayer(seat.id), shares[i]);
        }

        phase = PHASE_RESULT;
        resultUntil = frame + RESULT_HOLD;
        machine.spins++;
        machine.moneyIn += pool;
        machine.moneyOut += payout;

        for (Seat seat : seats) {
            plugin.rank().add(machine, seat.id, seat.name, seat.paid);
            seat.gain = plugin.book(machine, seat.id, seat.name, seat.paid, seat.pay,
                    note(seat, winners));
        }
        plugin.requestSave();

        String top = winners.isEmpty() ? "无" : winners.get(0).name;
        plugin.machines().setLabel(machine, "&6&l扑克对战 &e&l▶ " + top + " 赢 &f" + payout);
        announce(winners, pool, payout);
    }

    private String note(Seat seat, List<Seat> winners) {
        if (seat.folded) {
            return "多人 弃牌";
        }
        String hand = PokerTable.categoryName(seat.score);
        if (winners.contains(seat)) {
            return "多人 " + hand + " 赢" + (winners.size() > 1 ? "（平分）" : "");
        }
        return "多人 " + hand + " 输给 " + winners.get(0).name;
    }

    private void announce(List<Seat> winners, long pool, long payout) {
        String winnerNames = winners.isEmpty() ? "没人" : winners.get(0).name;
        for (Seat seat : seats) {
            Player p = seat.online();
            if (p == null) {
                continue;
            }
            Sched.player(plugin, p, () -> {
                boolean won = winners.contains(seat);
                String mine = seat.folded ? "弃牌" : PokerTable.categoryName(seat.score);
                String line = seat.folded
                        ? "&7你弃牌，投进去 &f" + seat.paid + " &7KU币留在池里"
                        : "&7你 &f" + mine + "&7" + (won ? "，赢下 &f" + seat.pay : "，没赢");
                plugin.msg().send(p, line + " &8（池 " + pool + " / 派出 " + payout + "）");
                showResult(p, won ? "&6&l赢下 &f" + seat.pay : "&8&l" + mine,
                        Msg.c("&7池 " + pool + " &8· &7派 " + payout
                                + (winners.size() > 1 ? " &8· &7" + winners.size() + " 人平分" : "")
                                + (seat.gain > 0 ? " &8· &7+" + seat.gain + " 积分" : "")));
                closeGuiFor(p);
            });
        }

        if (!winners.isEmpty()) {
            Seat top = winners.get(0);
            if (!top.folded && PokerTable.category(top.score) >= PokerTable.FULL_HOUSE) {
                Sched.broadcast(plugin, Msg.c("&8[&6&l扑克&8] &r&e" + top.name
                        + " &f在 &6" + machine.name + " &f用 &6"
                        + PokerTable.categoryName(top.score) + " &f赢下 &6" + payout + " &fKU币！"));
            }
            for (Seat seat : seats) {
                Player p = seat.online();
                if (p != null) {
                    tell(plugin, p, "&8（" + winnerNames + " 赢，池 " + pool + " KU币）");
                }
            }
        }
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

    // ------------------------------------------------------------------ 查询 / 界面

    public Machine machine() {
        return machine;
    }

    public int ante() {
        return ante;
    }

    public int[] boardCards() {
        return board;
    }

    public int boardCount() {
        return boardCount;
    }

    public List<Seat> seats() {
        return seats;
    }

    public boolean has(UUID id) {
        for (Seat s : seats) {
            if (s.id.equals(id)) {
                return true;
            }
        }
        return false;
    }

    public Seat seatOf(UUID id) {
        for (Seat s : seats) {
            if (s.id.equals(id)) {
                return s;
            }
        }
        return null;
    }

    public boolean canAct(UUID id) {
        return acting(id) != null;
    }

    /** 牌发完了没有（没发完之前底牌还是空值，不能给玩家看界面）。 */
    public boolean dealt() {
        return frame >= dealDone;
    }

    /** 这一把是不是已经结算完、在等清台。 */
    public boolean over() {
        return phase == PHASE_RESULT || done;
    }

    /** 自己 + 公共牌能组出的最好牌型（决策阶段只有三张公共牌）。 */
    public int scoreOf(Seat seat) {
        int[] seven = new int[2 + boardCount];
        seven[0] = seat.hole[0];
        seven[1] = seat.hole[1];
        int n = 2;
        for (int i = 0; i < boardCount; i++) {
            seven[2 + i] = board[i];
            n++;
        }
        return PokerTable.score(seven, n);
    }

    public long potNow() {
        return pot();
    }

    @Override
    public UUID playerId() {
        return seats.isEmpty() ? null : seats.get(0).id;
    }

    // ------------------------------------------------------------------ 界面

    static void openTurn(MineKUCasinoPlugin plugin, Player player, PokerRound round, Seat seat) {
        Holder holder = new Holder(round, seat.id);
        Inventory inv = Bukkit.createInventory(holder, 27,
                Msg.c("&8你的牌 · " + round.machine().name));
        holder.bind(inv);

        ItemStack filler = WheelGui.item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < 27; i++) {
            inv.setItem(i, filler);
        }

        long pot = round.potNow();
        long after = pot + round.ante();
        List<String> mine = new ArrayList<>();
        mine.add("&7你的底牌：" + BlackjackTable.handName(seat.hole, 2));
        mine.add("&7现在能成的牌型：&e" + PokerTable.categoryName(round.scoreOf(seat)));
        mine.add("");
        mine.add("&7公共牌：" + boardLine(round));
        mine.add("");
        mine.add("&7池子：&e" + pot + " &7KU币");
        mine.add("&7跟进后池子：&e" + after + " &7KU币");
        mine.add("&7赢家能拿：&e" + (long) Math.floor(after * PokerTable.MULTI_PAYOUT));
        inv.setItem(4, WheelGui.item(Material.PAPER, "&6&l你的牌", mine));

        boolean afford = plugin.eco().has(player, round.ante());
        boolean act = round.canAct(seat.id);
        List<String> callLore = new ArrayList<>();
        callLore.add("&7追加 &e" + round.ante() + " &7KU币，继续比牌");
        callLore.add("&7你这一把已投：&f" + seat.paid);
        callLore.add("");
        if (!act) {
            callLore.add("&8还没轮到你");
        } else {
            callLore.add(afford ? "&7跟进后这一把总共投 &e" + (seat.paid + round.ante())
                    : "&cKU币不够，只能弃牌");
        }
        inv.setItem(11, WheelGui.item(act && afford ? Material.LIME_CONCRETE : Material.GRAY_CONCRETE,
                act && afford ? "&a&l跟进" : "&8跟进", callLore));

        inv.setItem(13, WheelGui.item(act ? Material.RED_CONCRETE : Material.GRAY_CONCRETE,
                act ? "&c&l弃牌" : "&8弃牌", List.of(
                        "&7不要这把了",
                        "&7已经投的 &e" + seat.paid + " &7KU币留下，不退回")));

        List<String> table = new ArrayList<>();
        for (Seat s : round.seats()) {
            String tag = s.folded ? "&8弃牌" : (s == seat ? "&a你" : "&7在局");
            table.add("&7" + (s.index() + 1) + " 号位 &f" + s.name() + " &8· " + tag
                    + (s.paid() > 0 ? " &8· 已投 &7" + s.paid() : ""));
        }
        inv.setItem(15, WheelGui.item(Material.PLAYER_HEAD, "&7桌上的情况", table));

        inv.setItem(8, WheelGui.item(Material.BARRIER, "&7收起界面", List.of(
                "&7牌还在桌上，右键桌子可以再打开",
                "&730 秒不操作会自动弃牌")));
        inv.setItem(26, WheelGui.item(Material.CLOCK, "&7限时 &f" + TURN_SECONDS + " &7秒",
                List.of("&7点跟进 / 弃牌继续", "&8超时按弃牌处理")));

        player.openInventory(inv);
    }

    static String boardLine(PokerRound round) {
        StringBuilder sb = new StringBuilder();
        int n = round.boardCount();
        for (int i = 0; i < 5; i++) {
            if (i > 0) {
                sb.append(" &8");
            }
            sb.append(i < n ? BlackjackTable.cardName(round.boardCards()[i]) : "&8■");
        }
        return sb.toString();
    }

    static void click(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                      Inventory top, Holder holder) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        PokerRound round = holder.round;
        int slot = event.getRawSlot();
        if (!round.has(player.getUniqueId())) {
            plugin.msg().send(player, "&e这一把没有你。");
            player.closeInventory();
            return;
        }
        if (slot == 8) {
            player.closeInventory();
            return;
        }
        if (slot == 11) {
            if (!round.canAct(player.getUniqueId())) {
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.8f);
                return;
            }
            player.closeInventory();
            round.call(player.getUniqueId());
            return;
        }
        if (slot == 13) {
            if (!round.canAct(player.getUniqueId())) {
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.8f);
                return;
            }
            player.closeInventory();
            round.fold(player.getUniqueId());
        }
    }

    private void closeTurnGui(Seat seat) {
        Player p = seat.online();
        if (p == null) {
            return;
        }
        closeGuiAsync(p);
    }

    private void closeGuiFor(Player p) {
        if (p.getOpenInventory().getTopInventory().getHolder() instanceof Holder h
                && h.round == this) {
            p.closeInventory();
        }
    }

    // ------------------------------------------------------------------ 杂项

    /** 给玩家发一句话：Folia 下必须回到玩家自己的线程。 */
    static void tell(MineKUCasinoPlugin plugin, Player p, String text) {
        Sched.player(plugin, p, () -> plugin.msg().send(p, text));
    }

    /** 在玩家自己的线程上关掉这一桌的行动界面。 */
    private void closeGuiAsync(Player p) {
        Sched.player(plugin, p, () -> closeGuiFor(p));
    }

    private void showResult(Player p, String main, String sub) {
        // Folia：Title 只能在玩家自己的线程上发；普通核心上这里是就地执行
        Sched.player(plugin, p, () -> {
            try {
                p.showTitle(Title.title(
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(main)),
                        LegacyComponentSerializer.legacySection().deserialize(Msg.c(sub)),
                        Title.Times.times(Duration.ofMillis(150), Duration.ofMillis(2400),
                                Duration.ofMillis(400))));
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
        for (Seat seat : seats) {
            if (seat.paid <= 0) {
                continue;
            }
            boolean back = plugin.eco().give(Bukkit.getOfflinePlayer(seat.id), seat.paid);
            plugin.getLogger().warning("[多人扑克中断] " + seat.name + " @ " + machine.name
                    + " 退还 " + seat.paid + " KU币 -> " + (back ? "已退" : "退还失败，需人工补发"));
            Player p = seat.online();
            if (p != null) {
                boolean refunded = back;
                Sched.player(plugin, p, () -> {
                    plugin.msg().send(p, refunded
                            ? "&e机器维护，这一局已取消，参与 &f" + seat.paid + " &eKU币已退回。"
                            : "&c机器维护，这一局已取消，但参与退回失败，请联系管理员。");
                    closeGuiFor(p);
                });
            }
        }
    }
}
