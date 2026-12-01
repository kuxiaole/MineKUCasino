package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * 扑克桌的界面：入座押注界面 + 决策界面（加注 / 弃牌）。
 *
 * <p>两个界面共用一个 Holder，{@code task == null} 表示押注界面。</p>
 */
public final class PokerGui {

    public static final class Holder implements InventoryHolder {
        public final Machine machine;
        public final PokerTask task;
        private Inventory inv;

        Holder(Machine machine, PokerTask task) {
            this.machine = machine;
            this.task = task;
        }

        void bind(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private PokerGui() {
    }

    // ------------------------------------------------------------------ 押注界面

    public static void open(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(machine, null);
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8德州扑克 · " + machine.name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        int ante = plugin.betOf(player);

        inv.setItem(0, WheelGui.item(Material.BOOK, "&e&l怎么玩", List.of(
                "&7你和庄家各两张底牌，桌面五张公共牌",
                "&7看过牌之后选加注还是弃牌",
                "&7弃牌只输底注，加注要再押两倍底注",
                "",
                "&7比大小：各自底牌 + 公共牌里挑最好的五张",
                "&7庄家要有一对 4 以上才算够牌，否则直接赔底注")));

        inv.setItem(4, WheelGui.item(Material.SUNFLOWER, "&6&l德州扑克", List.of(
                "&7你的KU币：&f" + WheelGui.fmt(plugin.eco().balance(player)),
                "&7我的积分：&e" + Points.fmt(plugin.points() == null ? 0L
                        : plugin.points().get(player.getUniqueId())),
                "&7当前底注：&e" + ante,
                "&7加注后总共要押：&e" + (ante * 3),
                "",
                "&7本机累计：&f" + machine.spins + " &7局 / 投入 &f" + WheelGui.fmt(machine.moneyIn)
                        + " &7/ 派出 &f" + WheelGui.fmt(machine.moneyOut),
                "&7实测回收：&f" + String.format("%.1f%%", machine.actualRtp() * 100))));

        inv.setItem(8, WheelGui.item(Material.BARRIER, "&c关闭", List.of()));
        RankGui.addEntry(plugin, inv, machine);

        List<Integer> tiers = cfg.tiers;
        int start = WheelGui.betStart(tiers.size());
        for (int i = 0; i < tiers.size() && i < 9; i++) {
            int tier = tiers.get(i);
            boolean on = tier == ante;
            inv.setItem(start + i, WheelGui.betButton(on, i, tier, null));
        }

        inv.setItem(WheelGui.ACTION_SLOT, WheelGui.item(Material.GOLD_INGOT, "&6&l入座发牌", List.of(
                "&7先押底注 &e" + ante + " &7KU币",
                "",
                "&8看完牌再决定加不加")));
        inv.setItem(26, WheelGui.item(Material.PAPER, "&7赔率表",
                payTableLore(ante)));

        player.openInventory(inv);
    }

    /** 右侧那张赔率表的说明（押注界面用）。 */
    static List<String> payTableLore(int ante) {
        List<String> lore = new ArrayList<>();
        lore.add("&7赢：净赚 &e" + (PokerTable.UNITS_WIN - 3 == Math.floor(PokerTable.UNITS_WIN - 3)
                ? String.valueOf((long) (PokerTable.UNITS_WIN - 3)) : String.valueOf(PokerTable.UNITS_WIN - 3))
                + " 倍底注 &7+ 牌型奖励");
        lore.add("&7庄家不够牌：照赔 &e"
                + (PokerTable.UNITS_NO_QUALIFY - 3 == Math.floor(PokerTable.UNITS_NO_QUALIFY - 3)
                ? String.valueOf((long) (PokerTable.UNITS_NO_QUALIFY - 3)) : String.valueOf(PokerTable.UNITS_NO_QUALIFY - 3))
                + " 倍底注 &7+ 牌型奖励");
        lore.add("&7和局：退还全部押注");
        lore.add("");
        lore.add("&7牌型奖励（按底注倍数）：");
        for (int cat = PokerTable.CATEGORIES - 1; cat >= PokerTable.STRAIGHT; cat--) {
            int pays = PokerTable.antePaysByCategory(cat);
            if (pays <= 0) {
                continue;
            }
            lore.add("&7· " + PokerTable.CATEGORY_NAME[cat] + " &e" + pays + ":1");
        }
        lore.add("&7· 顺子及以下 &8无");
        lore.add("");
        lore.add("&8底注 " + ante + " 时，皇家同花顺奖励 "
                + (ante * PokerTable.antePaysByCategory(PokerTable.ROYAL_FLUSH)) + " KU币");
        return lore;
    }

    // ------------------------------------------------------------------ 决策界面

    public static void openTurn(MineKUCasinoPlugin plugin, Player player, PokerTask task) {
        Holder holder = new Holder(task.machine(), task);
        Inventory inv = Bukkit.createInventory(holder, 27,
                Msg.c("&8你的牌 · " + task.machine().name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        List<String> mine = new ArrayList<>();
        mine.add("&7你的底牌：" + hand(task.playerCards()));
        mine.add("&7现在能成的牌型：&e" + PokerTable.categoryName(task.playerScore()));
        mine.add("");
        mine.add("&7公共牌：" + board(task));
        mine.add("");
        mine.add("&7底注：&e" + task.ante() + " &7KU币（已扣）");
        mine.add("&7加注：再押 &e" + task.callCost() + " &7KU币");
        inv.setItem(4, WheelGui.item(Material.PAPER, "&6&l你的牌", mine));

        boolean canCall = task.canCall();
        boolean afford = plugin.eco().has(player, task.callCost());

        List<String> callLore = new ArrayList<>();
        callLore.add("&7再押 &e" + task.callCost() + " &7KU币，翻完五张公共牌");
        callLore.add("&7赢了净赚 &e" + WheelGui.fmt(Math.round(task.ante() * (PokerTable.UNITS_WIN - 3))) + " &7KU币 + 牌型奖励");
        callLore.add("&7庄家不够牌也照赔，净赚 &e" + WheelGui.fmt(Math.round(task.ante() * (PokerTable.UNITS_NO_QUALIFY - 3))) + " &7KU币 + 牌型奖励");
        callLore.add("");
        callLore.add(afford ? "&7加注后这一局总共押 &e" + task.totalStake()
                : "&cKU币不够，只能弃牌");
        inv.setItem(11, WheelGui.item(
                canCall && afford ? Material.LIME_CONCRETE : Material.GRAY_CONCRETE,
                (canCall && afford ? "&a&l加注" : "&8加注"), callLore));

        inv.setItem(13, WheelGui.item(Material.RED_CONCRETE, "&c&l弃牌", List.of(
                "&7不要这把了",
                "&7只损失已经押的底注 &e" + task.ante() + " &7KU币")));

        inv.setItem(15, WheelGui.item(Material.BOOK, "&7赔率表", payTableLore(task.ante())));

        inv.setItem(8, WheelGui.item(Material.BARRIER, "&7收起界面", List.of(
                "&7牌还在桌上，右键桌子可以再打开",
                "&730 秒不操作会自动弃牌")));
        inv.setItem(26, WheelGui.item(Material.CLOCK, "&7限时 &f" + PokerTask.TURN_SECONDS + " &7秒",
                List.of("&7点加注 / 弃牌继续", "&8超时按弃牌处理")));

        player.openInventory(inv);
    }

    static String hand(int[] cards) {
        return BlackjackTable.cardName(cards[0]) + " &7" + BlackjackTable.cardName(cards[1]);
    }

    static String board(PokerTask task) {
        StringBuilder sb = new StringBuilder();
        int n = task.boardCount();
        for (int i = 0; i < 5; i++) {
            if (i > 0) {
                sb.append(" &8");
            }
            sb.append(i < n ? BlackjackTable.cardName(task.boardCards()[i]) : "&8■");
        }
        return sb.toString();
    }
}
