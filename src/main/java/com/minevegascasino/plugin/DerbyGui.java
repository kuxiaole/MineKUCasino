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
 * 鸭子赛跑的押注界面：先选跑道，再选注额，点开始。
 */
public final class DerbyGui {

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

    /**
     * 跑道颜色与名字 —— 必须和机器上四只鸭子的贴图顺序一致：
     * lane 0 黄 #ffd048 / lane 1 红 #ba2834 / lane 2 白 #e8e2cc / lane 3 黑 #363c48
     * （本体是 derby_duck_0..3，贴图集左上→右上→左下→右下）。
     */
    static final Material[] LANE_ICON = {
            Material.YELLOW_DYE, Material.RED_DYE, Material.WHITE_DYE, Material.BLACK_DYE
    };
    static final String[] LANE_NAME = {"&e一号道 · 黄鸭", "&c二号道 · 红鸭", "&f三号道 · 白鸭", "&7四号道 · 黑鸭"};

    /** 四条跑道占 18..21，开跑键单独放在 24，和最后一条道隔一格。 */
    static final int ACTION_SLOT = 24;

    private DerbyGui() {
    }

    public static void open(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(machine);
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8鸭子赛跑 · " + machine.name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        int bet = plugin.betOf(player);
        int lane = plugin.laneOf(player);

        inv.setItem(0, WheelGui.item(Material.BOOK, "&e&l怎么玩", List.of(
                "&7下面四颗染料就是四条跑道，先押一条",
                "&7四只鸭子一起跑，先到终点的是冠军",
                "",
                "&7押中冠军：&e" + cfg.derbyChampion + "% &7注额",
                "&7押中亚军：&b" + cfg.derbySecond + "% &7注额",
                "&8亚军 = 第二只到终点的鸭子")));

        inv.setItem(4, WheelGui.item(Material.SUNFLOWER, "&6&l鸭子赛跑", List.of(
                "&7你的KU币：&f" + WheelGui.fmt(plugin.eco().balance(player)),
                "&7当前注额：&e" + bet,
                "&7押的跑道：" + LANE_NAME[lane],
                "",
                "&7本机累计：&f" + machine.spins + " &7场 / 投入 &f" + WheelGui.fmt(machine.moneyIn)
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

        for (int i = 0; i < 4; i++) {
            boolean on = i == lane;
            List<String> lore = new ArrayList<>();
            lore.add(on ? "&a✔ 你押的就是这条道" : "&7点一下押这条道");
            if (on) {
                lore.add("");
                lore.add("&7押中冠军可得 &e" + (bet * cfg.derbyChampion / 100) + " &7KU币");
                lore.add("&7押中亚军退回 &b" + (bet * cfg.derbySecond / 100) + " &7KU币");
            }
            inv.setItem(18 + i, WheelGui.item(LANE_ICON[i],
                    (on ? "&a&l▶ " : "&f") + LANE_NAME[i], lore));
        }

        // 四条跑道占 18..21，开跑键挪到 24：中间留一格，别和最后一条道挨着误点
        inv.setItem(ACTION_SLOT, WheelGui.item(Material.GOLD_INGOT, "&6&l开始比赛", List.of(
                "&7押 " + LANE_NAME[lane],
                "&7注额 &e" + bet + " &7KU币",
                "",
                "&8点一下就开跑，冠军在开跑前已定好")));

        player.openInventory(inv);
    }
}
