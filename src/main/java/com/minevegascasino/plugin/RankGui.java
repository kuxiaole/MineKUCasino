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
 * 每台机器的「豪客榜」：面板上一颗按钮，描述里直接是前十名；点开是逐名一格的详情页。
 *
 * <p>榜不挂在世界里 —— 以前那套是机器右上方一块悬浮文字，走近了挡视线、走远了看不清，
 * 还多一个要维护的展示实体。收进界面以后看数据顺手，服务器也少一批实体。</p>
 */
public final class RankGui {

    /** 入口按钮位置：关闭键左边那一格，六套面板界面这个位置都是空的。 */
    public static final int ENTRY_SLOT = 7;

    /** 详情页：前五行、后五行各占一行，居中排开。 */
    private static final int ROW_A = 20;
    private static final int ROW_B = 29;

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

    private RankGui() {
    }

    // ------------------------------------------------------------------ 面板入口

    /** 往机器面板里塞入口按钮（排行榜关掉时什么都不放）。 */
    public static void addEntry(MineKUCasinoPlugin plugin, Inventory inv, Machine machine) {
        if (!plugin.cfg().rankEnabled) {
            return;
        }
        inv.setItem(ENTRY_SLOT, entry(plugin, machine));
    }

    /** 机器面板上的「豪客榜」按钮：前十名写进描述，不点开也能读完。 */
    public static ItemStack entry(MineKUCasinoPlugin plugin, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Ranking rank = plugin.rank();
        List<Ranking.Row> rows = rows(plugin, machine);
        List<String> lore = new ArrayList<>(cfg.rankSize + 4);
        if (rows.isEmpty()) {
            lore.add(cfg.rankNoData);
            lore.add("&8第一个上桌的就是榜首");
        } else {
            lore.add("&7累计投入（KU币）前 &f" + cfg.rankSize + " &7位");
            lore.addAll(lines(rows, cfg.rankSize));
            lore.add("");
            lore.add("&7共 &f" + (rank == null ? rows.size() : rank.size(machine)) + " &7人上榜");
        }
        lore.add("");
        lore.add("&e▶ 点开看完整榜");
        return WheelGui.item(Material.GOLD_BLOCK, "&6&l豪客榜", lore);
    }

    // ------------------------------------------------------------------ 详情页

    public static void open(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(machine);
        Inventory inv = Bukkit.createInventory(holder, 54, Msg.c("&8豪客榜 · " + machine.name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        long total = Math.round(machine.moneyIn);
        List<Ranking.Row> rows = rows(plugin, machine);

        inv.setItem(4, WheelGui.item(Material.SUNFLOWER, "&6&l" + machine.name + " · 豪客榜", List.of(
                "&7累计投入：&e" + MachineManager.fmt(total) + " &7KU币",
                "&7累计派出：&f" + MachineManager.fmt(Math.round(machine.moneyOut)) + " &7KU币",
                "&7开过：&f" + machine.spins + " &7局",
                "&8榜按这台机器真正结算掉的下注累计，退款局不算")));

        for (int i = 0; i < rows.size() && i < cfg.rankSize; i++) {
            Ranking.Row r = rows.get(i);
            double share = total > 0 ? r.in * 100.0 / total : 0.0;
            int slot = i < 5 ? ROW_A + i : ROW_B + (i - 5);
            inv.setItem(slot, WheelGui.item(icon(i),
                    (i < 3 ? "&6&l#" : "&f&l#") + r.rank + " &f" + r.name, List.of(
                            "&7累计投入：&e" + MachineManager.fmt(r.in) + " &7KU币",
                            "&7占本机：&f" + String.format("%.1f%%", share),
                            "&8" + MachineManager.kindName(machine.kind) + " · " + machine.name)));
        }

        inv.setItem(40, WheelGui.item(Material.ARROW, "&e返回", List.of("&7回到机器面板")));
        inv.setItem(44, WheelGui.item(Material.BARRIER, "&c关闭", List.of()));
        player.openInventory(inv);
    }

    /** 详情页的「返回」：按机器类型回到它自己的面板（21 点手里还有牌就回行动界面）。 */
    public static void backTo(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        switch (machine.kind) {
            case WHEEL -> WheelGui.openPanel(plugin, player, machine);
            case DERBY -> DerbyGui.open(plugin, player, machine);
            case PLINKO -> PlinkoGui.open(plugin, player, machine);
            case ROULETTE -> RouletteGui.open(plugin, player, machine);
            case POKER -> PokerLobby.open(plugin, player, machine);
            case BLACKJACK -> {
                BlackjackTask task = plugin.blackjackTask(machine);
                if (task != null && task.playerId().equals(player.getUniqueId())) {
                    BlackjackGui.openTurn(plugin, player, task);
                } else {
                    BlackjackGui.open(plugin, player, machine);
                }
            }
            default -> SlotGui.openPanel(plugin, player, machine);
        }
    }

    // ------------------------------------------------------------------ 工具

    private static List<Ranking.Row> rows(MineKUCasinoPlugin plugin, Machine machine) {
        Ranking rank = plugin.rank();
        if (rank == null) {
            return List.of();
        }
        return rank.top(machine, plugin.cfg().rankSize);
    }

    /**
     * 榜单正文，一行一名（纯字符串，可离线单测）。
     *
     * <p>只列真实上榜的人，不补占位空行 —— 三个人就显示三行，别让一颗按钮拖出十行灰杠。</p>
     */
    static List<String> lines(List<Ranking.Row> rows, int size) {
        List<String> out = new ArrayList<>(Math.min(size, rows.size()));
        for (int i = 0; i < rows.size() && i < size; i++) {
            Ranking.Row r = rows.get(i);
            out.add(shade(i) + r.rank + " &f" + r.name + " &8· " + shade(i) + MachineManager.fmt(r.in));
        }
        return out;
    }

    /** 前三名给金银铜，往后一律暗灰 —— 一眼扫过去先看到头名。 */
    private static String shade(int i) {
        return switch (i) {
            case 0 -> "&6";
            case 1 -> "&7";
            case 2 -> "&e";
            default -> "&8";
        };
    }

    private static Material icon(int i) {
        return switch (i) {
            case 0 -> Material.NETHER_STAR;
            case 1 -> Material.GOLD_BLOCK;
            case 2 -> Material.GOLD_INGOT;
            default -> Material.IRON_INGOT;
        };
    }
}
