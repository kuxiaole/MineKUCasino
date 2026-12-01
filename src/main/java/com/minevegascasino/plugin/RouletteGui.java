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
 * 轮盘赌桌的押注界面：押红 / 黑 / 单零，再选注额，点开转。
 */
public final class RouletteGui {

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

    private static final Material[] ICON = {
            Material.RED_CONCRETE, Material.BLACK_CONCRETE, Material.LIME_CONCRETE
    };

    private RouletteGui() {
    }

    public static void open(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(machine);
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8轮盘赌桌 · " + machine.name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        int bet = plugin.betOf(player);
        int color = plugin.colorOf(player);

        inv.setItem(0, WheelGui.item(Material.BOOK, "&e&l怎么玩", List.of(
                "&7先押一个颜色，再点开转",
                "&7球停在哪一格，就按那一格的颜色结算",
                "",
                "&7押中红 / 黑：&e" + RouletteTable.multiplierText(RouletteTable.RED) + "x &7注额",
                "&7押中单零：&e" + RouletteTable.multiplierText(RouletteTable.GREEN) + "x &7注额",
                "&7红 18 格 · 黑 18 格 · 只有 0 是绿的")));

        inv.setItem(4, WheelGui.item(Material.SUNFLOWER, "&6&l轮盘赌桌", List.of(
                "&7你的KU币：&f" + WheelGui.fmt(plugin.eco().balance(player)),
                "&7当前注额：&e" + bet,
                "&7押的颜色：" + RouletteTable.colorTag(color) + RouletteTable.betName(color),
                "",
                "&7本机累计：&f" + machine.spins + " &7转 / 投入 &f" + WheelGui.fmt(machine.moneyIn)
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

        for (int c = 0; c < 3; c++) {
            boolean on = c == color;
            int count = RouletteTable.count(c);
            List<String> lore = new ArrayList<>();
            lore.add("&7" + count + " / 37 格 · 命中 &f"
                    + String.format("%.1f%%", RouletteTable.probability(c) * 100));
            lore.add("&7押中可得 &e" + (long) Math.round(bet * RouletteTable.multiplier(c)) + " &7KU币");
            lore.add("");
            lore.add(on ? "&a✔ 你现在押的就是这个" : "&7点一下押这个");
            inv.setItem(18 + c, WheelGui.item(ICON[c],
                    (on ? "&a&l▶ " : "&f") + RouletteTable.betName(c), lore));
        }

        inv.setItem(WheelGui.ACTION_SLOT, WheelGui.item(Material.GOLD_INGOT, "&6&l开转", List.of(
                "&7押 " + RouletteTable.colorTag(color) + RouletteTable.betName(color),
                "&7注额 &e" + bet + " &7KU币",
                "",
                "&8点一下就开转，落袋在开转前已定好")));

        player.openInventory(inv);
    }
}
