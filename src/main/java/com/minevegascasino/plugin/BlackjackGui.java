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
 * 21 点桌的界面：押注界面 + 行动界面（要牌 / 停牌 / 加倍）。
 *
 * <p>两个界面共用一个 Holder，{@code task == null} 表示押注界面。</p>
 */
public final class BlackjackGui {

    public static final class Holder implements InventoryHolder {
        public final Machine machine;
        public final BlackjackTask task;
        private Inventory inv;

        Holder(Machine machine, BlackjackTask task) {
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

    private BlackjackGui() {
    }

    // ------------------------------------------------------------------ 押注界面

    public static void open(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(machine, null);
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8二十一点 · " + machine.name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        int bet = plugin.betOf(player);
        inv.setItem(0, WheelGui.item(Material.BOOK, "&e&l怎么玩", List.of(
                "&7先选注额，点发牌，之后可以要牌或停牌",
                "&7点数比庄家大就赢，超过 21 点就爆",
                "&7庄家 17 点必停，前两张牌才能加倍",
                "",
                "&7普通赢：&e" + fmt(BlackjackTable.MULT_WIN) + "x &7注额",
                "&7两张 21 点：&6" + fmt(BlackjackTable.MULT_NATURAL) + "x &7注额",
                "&7和局：退回注额")));

        inv.setItem(4, WheelGui.item(Material.SUNFLOWER, "&6&l二十一点", List.of(
                "&7你的KU币：&f" + WheelGui.fmt(plugin.eco().balance(player)),
                "&7当前注额：&e" + bet,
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
            boolean on = tier == bet;
            inv.setItem(start + i, WheelGui.betButton(on, i, tier, null));
        }

        inv.setItem(WheelGui.ACTION_SLOT, WheelGui.item(Material.GOLD_INGOT, "&6&l发牌", List.of(
                "&7押 &e" + bet + " &7KU币开一局",
                "",
                "&8庄家 17 点停 · 前两张牌可以加倍")));
        inv.setItem(26, WheelGui.item(Material.PAPER, "&7桌上的牌",
                List.of("&7牌会发到桌面上，界面关掉也能看")));

        player.openInventory(inv);
    }

    // ------------------------------------------------------------------ 行动界面

    public static void openTurn(MineKUCasinoPlugin plugin, Player player, BlackjackTask task) {
        Holder holder = new Holder(task.machine(), task);
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8你的牌 · " + task.machine().name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        List<String> mine = new ArrayList<>();
        mine.add("&7你的牌：" + BlackjackTable.handName(task.playerCards(), task.playerCount()));
        mine.add("&7点数：" + BlackjackTable.totalName(task.playerCards(), task.playerCount()));
        mine.add("");
        mine.add("&7庄家明牌：" + BlackjackTable.cardName(task.dealerUpCard()));
        mine.add("&7注额：&e" + task.bet() + " &7KU币");

        inv.setItem(4, WheelGui.item(Material.PAPER, "&6&l你的牌", mine));

        inv.setItem(11, WheelGui.item(Material.LIME_CONCRETE, "&a&l要牌", List.of(
                "&7再发一张",
                "&7超过 21 点就爆")));
        inv.setItem(13, WheelGui.item(Material.RED_CONCRETE, "&c&l停牌", List.of(
                "&7不再要牌，交给庄家")));

        boolean canDouble = task.canDouble();
        List<String> lore = new ArrayList<>();
        if (canDouble) {
            lore.add("&7注额翻倍到 &e" + (task.bet() * 2) + " &7KU币");
            lore.add("&7只发一张牌，然后自动停牌");
            lore.add("");
            lore.add("&7KU币不够就不能加倍");
        } else {
            lore.add("&8只有前两张牌时能加倍");
        }
        inv.setItem(15, WheelGui.item(
                canDouble ? Material.GOLD_BLOCK : Material.GRAY_CONCRETE,
                (canDouble ? "&6&l加倍" : "&8加倍"), lore));

        inv.setItem(8, WheelGui.item(Material.BARRIER, "&7收起界面", List.of(
                "&7牌还在桌上，右键机器可以再打开",
                "&860 秒不操作会自动停牌")));
        inv.setItem(26, WheelGui.item(Material.CLOCK, "&7还剩 &f" + task.secondsLeft() + " &7秒",
                List.of("&7点要牌 / 停牌继续")));

        player.openInventory(inv);
    }

    static String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.005) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format("%.2f", v);
    }
}
