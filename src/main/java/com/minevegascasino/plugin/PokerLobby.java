package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 扑克桌的「等桌大厅」：谁坐哪个位子、底注多少、什么时候开局。
 *
 * <p>入座<b>不扣钱</b>：钱只在房主点开局、点数够两个人时一次性扣全桌底注。
 * 这样等人期间有人下线、退出、服务器重载，都不用涉及退款。</p>
 *
 * <p>三个座位与 {@link PokerLayout} 的几何一一对应：1 号左侧、2 号中间、3 号右侧。</p>
 */
public final class PokerLobby {

    public static final int SEATS = PokerLayout.SEATS;
    private static final String[] SEAT_NAME = {"左侧", "中间", "右侧"};

    /** 界面 5 排（45 格）：一排一件事，别把座位、注额、按钮堆在一行里。 */
    private static final int SIZE = 45;
    /** 座位卡在第 2 排的 11 / 13 / 15 格，居中对称，中间各隔一格。 */
    private static final int[] SEAT_SLOT = {11, 13, 15};
    /** 第 2 排整排铺黑玻璃板，亮色座位卡才压得住。 */
    private static final int BAND_FROM = 9;
    private static final int BAND_TO = 17;
    /** 桌位示意（第 2 排最右）。 */
    private static final int GUIDE_SLOT = 17;
    /** 第 3 排：底注五档 20..24，和上面的座位卡同一条中轴。 */
    private static final int BET_SLOT = 20;
    private static final int BET_MAX = 5;
    /** 第 4 排：单人 / 赔率，两个次要入口左右分开。 */
    private static final int SOLO_SLOT = 29;
    private static final int ODDS_SLOT = 33;
    /** 第 5 排：开局居中最下方，像表单的确认键。 */
    private static final int START_SLOT = 40;
    private static final int CLOSE_SLOT = 8;

    /** 大厅界面的 Holder。 */
    public static final class Holder implements InventoryHolder {
        public final Machine machine;
        private Inventory inv;

        Holder(Machine machine) {
            this.machine = machine;
        }

        void bind(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final Machine machine;
    private final UUID[] seats = new UUID[SEATS];
    private final String[] names = new String[SEATS];
    private int ante;

    PokerLobby(Machine machine, int ante) {
        this.machine = machine;
        this.ante = Math.max(1, ante);
    }

    public static String seatName(int seat) {
        return SEAT_NAME[Math.max(0, Math.min(SEATS - 1, seat))];
    }

    public Machine machine() {
        return machine;
    }

    public int ante() {
        return ante;
    }

    public void ante(int value) {
        this.ante = Math.max(1, value);
    }

    public UUID seat(int index) {
        return index < 0 || index >= SEATS ? null : seats[index];
    }

    public String name(int index) {
        return index < 0 || index >= SEATS ? null : names[index];
    }

    public int count() {
        int n = 0;
        for (UUID u : seats) {
            if (u != null) {
                n++;
            }
        }
        return n;
    }

    public int seatOf(UUID id) {
        for (int i = 0; i < SEATS; i++) {
            if (id.equals(seats[i])) {
                return i;
            }
        }
        return -1;
    }

    public boolean has(UUID id) {
        return seatOf(id) >= 0;
    }

    /** 房主 = 座位序号最小的那个人（先坐下的那个）。 */
    public UUID host() {
        for (UUID u : seats) {
            if (u != null) {
                return u;
            }
        }
        return null;
    }

    public boolean isHost(UUID id) {
        UUID h = host();
        return h != null && h.equals(id);
    }

    /** 占一个空位，返回座位号；满座返回 -1。已经坐着就返回原座位。 */
    public int sit(Player player) {
        int already = seatOf(player.getUniqueId());
        if (already >= 0) {
            return already;
        }
        for (int i = 0; i < SEATS; i++) {
            if (seats[i] == null) {
                seats[i] = player.getUniqueId();
                names[i] = player.getName();
                return i;
            }
        }
        return -1;
    }

    public boolean leave(UUID id) {
        int i = seatOf(id);
        if (i < 0) {
            return false;
        }
        seats[i] = null;
        names[i] = null;
        return true;
    }

    /** 开局后清空座位（人都进牌局了）。 */
    public void clear() {
        for (int i = 0; i < SEATS; i++) {
            seats[i] = null;
            names[i] = null;
        }
    }

    /** 按座位顺序取出还在桌上的在线玩家。 */
    public List<Player> onlinePlayers() {
        List<Player> out = new ArrayList<>(SEATS);
        for (UUID u : seats) {
            if (u == null) {
                continue;
            }
            Player p = Bukkit.getPlayer(u);
            if (p != null) {
                out.add(p);
            }
        }
        return out;
    }

    /** 掉线的人从座位上清掉，避免座位被永久占着。 */
    public void prune() {
        for (int i = 0; i < SEATS; i++) {
            if (seats[i] != null && Bukkit.getPlayer(seats[i]) == null) {
                seats[i] = null;
                names[i] = null;
            }
        }
    }

    // ------------------------------------------------------------------ 界面

    public static void open(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        PokerLobby lobby = plugin.lobby(machine);
        lobby.prune();

        Holder holder = new Holder(machine);
        Inventory inv = Bukkit.createInventory(holder, SIZE, Msg.c("&8扑克对战 &8· &f" + machine.name));
        holder.bind(inv);

        ItemStack filler = WheelGui.item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < SIZE; i++) {
            inv.setItem(i, filler);
        }
        // 座位带铺深色底：灰玻璃板上再放灰玻璃板，座位等于隐身
        ItemStack band = WheelGui.item(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        for (int i = BAND_FROM; i <= BAND_TO; i++) {
            inv.setItem(i, band);
        }

        int mine = lobby.seatOf(player.getUniqueId());
        SlotConfig cfg = plugin.cfg();

        OddsGui.addEntry(inv);

        long pot = (long) lobby.ante() * 2 * Math.max(2, lobby.count());
        Points pts = plugin.points();
        long myPoints = pts == null ? 0L : pts.get(player.getUniqueId());
        List<String> info = new ArrayList<>();
        info.add("&7基础投入 &e" + WheelGui.fmt(lobby.ante()) + " &7KU币 &8· &7入座免费");
        info.add("&7已入座 &f" + lobby.count() + " &7/ &f" + SEATS
                + " &8· &7你 &f" + (mine < 0 ? "还没入座" : seatName(mine) + " " + (mine + 1) + " 号位"));
        info.add("");
        info.add("&7当前人数均跟进一次，公共池 &e" + WheelGui.fmt(pot));
        info.add("&7公共池返还比例 &e" + OddsDisclosure.percent(PokerTable.MULTI_PAYOUT));
        info.add("&7胜者合计获得 &e" + WheelGui.fmt((long) (pot * PokerTable.MULTI_PAYOUT)));
        info.add("");
        info.add("&7我的积分 &e" + Points.fmt(myPoints) + " &8· &7每局按投入 &f"
                + cfg.pointsPer + "&7:&f1 &7计 &8（&f/slot points &8兑换）");
        info.add("&8本机累计 " + machine.spins + " 局 &8· &7投入 " + WheelGui.fmt(machine.moneyIn)
                + " &8· &7派出 " + WheelGui.fmt(machine.moneyOut));
        inv.setItem(4, WheelGui.item(Material.SUNFLOWER, "&6&l扑克对战 &8· &7多人桌", info));

        RankGui.addEntry(plugin, inv, machine);
        inv.setItem(CLOSE_SLOT, WheelGui.item(Material.BARRIER, "&c关闭", List.of()));

        for (int i = 0; i < SEATS; i++) {
            inv.setItem(SEAT_SLOT[i], seatCard(lobby, player, i));
        }
        inv.setItem(GUIDE_SLOT, WheelGui.item(Material.OAK_STAIRS, "&7桌位示意", List.of(
                "&7左侧 &8· &f1 号位",
                "&7中间 &8· &f2 号位",
                "&7右侧 &8· &f3 号位")));

        List<Integer> tiers = cfg.tiers;
        for (int i = 0; i < tiers.size() && i < BET_MAX; i++) {
            int tier = tiers.get(i);
            List<String> extra = new ArrayList<>(1);
            if (lobby.count() > 1) {
                extra.add("&8桌上已经有人，投入额锁定");
            } else if (lobby.host() != null && !lobby.isHost(player.getUniqueId())) {
                extra.add("&8基础投入由房主定");
            }
            inv.setItem(BET_SLOT + i, WheelGui.betButton(tier == lobby.ante(), i, tier, extra));
        }

        UUID host = lobby.host();
        boolean hostMe = host != null && host.equals(player.getUniqueId());
        boolean canStart = hostMe && lobby.count() >= 2 && !machine.busy;
        List<String> startLore = new ArrayList<>(2);
        if (!hostMe) {
            startLore.add(host == null ? "&7先坐下再开局" : "&7只有房主（" + lobby.name(lobby.seatOf(host)) + "）能开局");
        } else if (lobby.count() < 2) {
            startLore.add("&7还差 &f" + (2 - lobby.count()) + " &7个人");
        } else {
            startLore.add("&7人齐了，点这个开打");
        }
        startLore.add("&7开局时一次性扣全桌基础投入 &e" + WheelGui.fmt(lobby.ante()));
        inv.setItem(START_SLOT, WheelGui.item(
                canStart ? Material.EMERALD_BLOCK : Material.GRAY_CONCRETE,
                canStart ? "&a&l开局发牌" : "&8&l开局发牌", startLore));

        inv.setItem(SOLO_SLOT, WheelGui.item(Material.GOLD_INGOT, "&6单人挑战系统方", List.of(
                "&7不想等人，就自己跟系统方打",
                "&7规则和返还倍率在下一页")));

        inv.setItem(ODDS_SLOT, WheelGui.item(Material.PAPER, "&e规则与概率", List.of(
                "&7查看多人对战和单人挑战的消耗、规则与结算比例")));

        player.openInventory(inv);
    }

    /** 一张座位卡：空位 / 自己 / 房主 / 普通玩家 四种形态，颜色和材质都拉开。 */
    private static ItemStack seatCard(PokerLobby lobby, Player viewer, int i) {
        String head = (i + 1) + " 号位 &8· &7" + seatName(i);
        String where = "&8桌面" + seatName(i) + "的那把椅子";
        UUID id = lobby.seat(i);
        if (id == null) {
            return WheelGui.item(Material.WHITE_CONCRETE, "&f&l" + head,
                    List.of("&7空着，可以坐", "", "&e▶ 点一下坐这里", where));
        }
        if (id.equals(viewer.getUniqueId())) {
            ItemStack stack = WheelGui.item(Material.LIME_CONCRETE, "&a&l" + head,
                    List.of("&a▶ 你就坐在这", "&7再点一下起身", where));
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.setEnchantmentGlintOverride(Boolean.TRUE);
                stack.setItemMeta(meta);
            }
            return stack;
        }
        boolean isHost = lobby.isHost(id);
        List<String> lore = new ArrayList<>(3);
        lore.add("&f" + lobby.name(i));
        lore.add(isHost ? "&6★ 房主，由他开局" : "&7已入座，等开局");
        lore.add(where);
        return WheelGui.item(isHost ? Material.ORANGE_CONCRETE : Material.LIGHT_BLUE_CONCRETE,
                (isHost ? "&6&l" : "&b&l") + head, lore);
    }

    // ------------------------------------------------------------------ 点击

    public static void click(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                             Inventory top, Holder holder) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        Machine machine = holder.machine;
        PokerLobby lobby = plugin.lobby(machine);
        int slot = event.getRawSlot();

        if (slot == 0 || slot == ODDS_SLOT) {
            Sched.player(plugin, player, () -> OddsGui.open(plugin, player, machine.kind, machine, false));
            return;
        }
        if (slot == CLOSE_SLOT) {
            player.closeInventory();
            return;
        }

        if (slot == RankGui.ENTRY_SLOT) {
            RankGui.open(plugin, player, machine);
            return;
        }

        int picked = -1;
        for (int i = 0; i < SEAT_SLOT.length; i++) {
            if (slot == SEAT_SLOT[i]) {
                picked = i;
                break;
            }
        }
        if (picked >= 0) {
            int seat = picked;
            if (machine.busy) {
                plugin.msg().send(player, "&e这张桌子正在打牌，等这一把结束。");
                return;
            }
            if (lobby.seatOf(player.getUniqueId()) == seat) {
                lobby.leave(player.getUniqueId());
                plugin.msg().send(player, "&7你离开了 " + (seat + 1) + " 号位。");
            } else if (lobby.seat(seat) != null) {
                plugin.msg().send(player, "&e这个位子有人了，选别的。");
                return;
            } else {
                if (!player.hasPermission("minevegascasino.use")) {
                    plugin.msg().send(player, "&c你没有使用游艺中心机器的权限。");
                    return;
                }
                if (!plugin.canParticipate(player)) return;
                int got = lobby.sit(player);
                if (got < 0) {
                    plugin.msg().send(player, "&e桌子满了。");
                    return;
                }
                plugin.msg().send(player, "&a你坐在 " + (got + 1) + " 号位（" + seatName(got) + "）。");
            }
            open(plugin, player, machine);
            return;
        }

        if (slot >= BET_SLOT && slot < BET_SLOT + BET_MAX) {
            int index = slot - BET_SLOT;
            List<Integer> tiers = plugin.cfg().tiers;
            if (index >= tiers.size()) {
                return;
            }
            if (lobby.host() != null && !lobby.isHost(player.getUniqueId())) {
                plugin.msg().send(player, "&e基础投入由房主定。");
                return;
            }
            if (lobby.count() > 1) {
                plugin.msg().send(player, "&e已经有人入座，基础投入锁定了。");
                return;
            }
            lobby.ante(tiers.get(index));
            plugin.setBet(player, lobby.ante());
            open(plugin, player, machine);
            return;
        }

        if (slot == START_SLOT) {
            start(plugin, player, machine);
            return;
        }

        if (slot == SOLO_SLOT) {
            player.closeInventory();
            PokerGui.open(plugin, player, machine);
        }
    }

    // ------------------------------------------------------------------ 开局

    private static void start(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        PokerLobby lobby = plugin.lobby(machine);
        if (!plugin.cfg().ready()) {
            plugin.msg().send(player, "&c机器配置有问题，暂时不能玩。");
            return;
        }
        if (machine.busy) {
            plugin.msg().send(player, "&e桌子还在打牌。");
            return;
        }
        if (!lobby.isHost(player.getUniqueId())) {
            plugin.msg().send(player, "&e只有房主能开局。");
            return;
        }
        lobby.prune();
        List<Player> players = lobby.onlinePlayers();
        if (players.size() < 2) {
            plugin.msg().send(player, "&e至少两个人才能开多人局，一个人可以点「单人挑战系统方」。");
            return;
        }
        World world = Bukkit.getWorld(machine.worldName);
        for (Player p : players) {
            if (!plugin.canParticipate(p)) {
                plugin.msg().send(player, "&e桌上有玩家的账号等级未达 3 级或资料尚未就绪，暂时不能开局。");
                return;
            }
            if (!p.hasPermission("minevegascasino.use")) {
                plugin.msg().send(player, "&e" + p.getName() + " 没有游艺中心权限，先让他起身。");
                return;
            }
            if (world == null || !p.getWorld().equals(world)
                    || p.getLocation().distanceSquared(machine.center(world)) > 64.0) {
                plugin.msg().send(player, "&e" + p.getName() + " 不在桌边，先让他回来。");
                plugin.msg().send(p, "&e你离 " + machine.name + " 太远了，先回来再开局。");
                return;
            }
            if (!plugin.eco().has(p, lobby.ante())) {
                plugin.msg().send(player, "&e" + p.getName() + " 的KU币不够 " + lobby.ante() + "，先让他起身。");
                plugin.msg().send(p, "&c你的KU币不够这一桌的基础投入 &f" + lobby.ante() + "&c。");
                return;
            }
            if (plugin.isSpinning(p)) {
                plugin.msg().send(player, "&e" + p.getName() + " 手上还有别的局没结算，稍等。");
                return;
            }
        }

        int ante = lobby.ante();
        // 先按座位号把人钉死，再清座位：清完就查不到谁坐哪了
        List<PokerRound.Sit> sitters = new ArrayList<>(players.size());
        for (Player p : players) {
            int seat = lobby.seatOf(p.getUniqueId());
            sitters.add(new PokerRound.Sit(p, Math.max(0, seat)));
        }
        lobby.clear();
        for (Player p : players) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Holder) {
                p.closeInventory();
            }
        }
        if (!PokerRound.start(plugin, machine, ante, sitters)) {
            plugin.msg().send(player, "&c开局失败，基础投入已全部退回。");
        }
    }
}
