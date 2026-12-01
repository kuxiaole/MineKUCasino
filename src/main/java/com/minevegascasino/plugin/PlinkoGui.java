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
 * 弹珠机的押注界面：选注额 → 放球 → 关界面看球落袋。
 *
 * <p>版式和其他玩法一致：第一排说明 / 桌况 / 关闭，第二排底注五档居中，
 * 第三排左边一张「九格口袋」卡、正中放球键。九个口袋的倍率摊在一张卡里，
 * 不再占满一整排 —— 界面只有三排，扫一眼就知道点哪。</p>
 */
public final class PlinkoGui {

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

    private PlinkoGui() {
    }

    public static void open(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(machine);
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8弹珠台 · " + machine.name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        int bet = plugin.betOf(player);

        inv.setItem(0, WheelGui.item(Material.BOOK, "&e&l怎么玩", List.of(
                "&7点「放球」，一颗球从顶上落下",
                "&7球在八行钉子里左右弹，落进下面的口袋",
                "&7掉进哪个口袋就按口袋上的数字派彩",
                "",
                "&7左边那张卡是九个口袋的倍率，从左到右")));

        inv.setItem(4, WheelGui.item(Material.SUNFLOWER, "&6&l弹珠台", List.of(
                "&7你的KU币：&f" + WheelGui.fmt(plugin.eco().balance(player)),
                "&7当前注额：&e" + bet,
                "",
                "&7本机累计：&f" + machine.spins + " &7球 / 投入 &f" + WheelGui.fmt(machine.moneyIn)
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

        // 九个口袋压进一张卡：倍率 + 命中概率 + 当前注额能拿多少
        List<String> pockets = new ArrayList<>();
        pockets.add("&7从左到右九个口袋：");
        for (int k = 0; k < PlinkoTable.POCKETS; k++) {
            double p = PlinkoTable.probability(k);
            pockets.add("&8· &7第" + (k + 1) + "格 &e" + PlinkoTable.multiplierText(k) + "x"
                    + " &8· &7命中 " + String.format("%.2f%%", p * 100)
                    + " &8· &7押 &f" + bet + " &7得 &f" + PlinkoTable.payout(bet, k));
        }
        inv.setItem(18, WheelGui.item(Material.PAPER, "&e&l九格口袋", pockets));

        inv.setItem(WheelGui.ACTION_SLOT, WheelGui.item(Material.GOLD_INGOT, "&6&l放球", List.of(
                "&7注额 &e" + bet + " &7KU币",
                "",
                "&8点一下球就从顶上落下，落点在松手前已定好")));

        player.openInventory(inv);
    }
}
