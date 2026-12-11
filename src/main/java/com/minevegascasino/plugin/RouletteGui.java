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
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8色彩转盘 · " + machine.name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        int bet = plugin.betOf(player);
        int color = plugin.colorOf(player);

        OddsGui.addEntry(inv);

        inv.setItem(4, WheelGui.item(Material.SUNFLOWER, "&6&l色彩转盘", List.of(
                "&7你的KU币：&f" + WheelGui.fmt(plugin.eco().balance(player)),
                "&7当前投入额：&e" + bet,
                "&7选择的颜色：" + RouletteTable.colorTag(color) + RouletteTable.betName(color),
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
            lore.add("&7选中可得 &e" + (long) Math.round(bet * RouletteTable.multiplier(c)) + " &7KU币");
            lore.add("");
            lore.add(on ? "&a✔ 你现在选择的就是这个" : "&7点击选择这个");
            inv.setItem(18 + c, WheelGui.item(ICON[c],
                    (on ? "&a&l▶ " : "&f") + RouletteTable.betName(c), lore));
        }

        inv.setItem(WheelGui.ACTION_SLOT, WheelGui.item(Material.GOLD_INGOT, "&6&l开转", List.of(
                "&7选择 " + RouletteTable.colorTag(color) + RouletteTable.betName(color),
                "&7投入额 &e" + bet + " &7KU币",
                "",
                "&8点一下就开转，落袋在开转前已定好")));

        player.openInventory(inv);
    }
}
