package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * 摇奖机的两个界面：控制台（选注额 / 开摇）与赔付表。
 *
 * <p>用 {@link Holder} 认领自家界面，点击事件按 holder 类型分流 ——
 * 这样不会和服务器上 DeluxeMenus / CommandPanels 那些 GUI 互相抢事件。</p>
 */
public final class SlotGui {

    public enum Kind { PANEL, PAYTABLE }

    public static final class Holder implements InventoryHolder {
        public final Kind kind;
        public final Machine machine;
        private Inventory inv;

        Holder(Kind kind, Machine machine) {
            this.kind = kind;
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

    private SlotGui() {
    }

    // ------------------------------------------------------------------ 控制台

    public static void openPanel(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(Kind.PANEL, machine);
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8转轴机 · " + machine.name));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        double balance = plugin.eco().balance(player);
        int bet = plugin.betOf(player);

        OddsGui.addEntry(inv);

        inv.setItem(4, item(Material.SUNFLOWER, "&6&lMineKU Casino", List.of(
                "&7你的KU币：&f" + fmt(balance),
                "&7当前投入额：&e" + bet,
                "&7最高可得：&e" + Math.round(bet * peakMultiplier(cfg)) + " &7KU币",
                "",
                "&7本机累计：&f" + machine.spins + " &7次 / 投入 &f" + fmt(machine.moneyIn)
                        + " &7/ 派出 &f" + fmt(machine.moneyOut),
                "&7实测回收：&f" + String.format("%.1f%%", machine.actualRtp() * 100))));

        inv.setItem(8, item(Material.BARRIER, "&c关闭", List.of()));
        RankGui.addEntry(plugin, inv, machine);

        List<Integer> tiers = cfg.tiers;
        int start = WheelGui.betStart(tiers.size());
        double peak = peakMultiplier(cfg);
        for (int i = 0; i < tiers.size() && i < 9; i++) {
            int value = tiers.get(i);
            inv.setItem(start + i, WheelGui.betButton(value == bet, i, value,
                    List.of("&8最高返还倍率 " + trim(peak) + " 倍 → " + Math.round(value * peak) + " KU币")));
        }

        if (machine.busy) {
            // 机器正被占着（可能是别人在玩）：把拉杆换成红玻璃，别让人白点
            inv.setItem(WheelGui.ACTION_SLOT, item(Material.RED_STAINED_GLASS_PANE, "&c&l正在转动", List.of(
                    "&7等这一摇结束再点",
                    "&8界面可以先开着，投入额想换就换")));
        } else {
            inv.setItem(WheelGui.ACTION_SLOT, item(Material.LEVER, "&6&l摇一次 &7(" + bet + " KU币)", List.of(
                    "&7点一下开摇，界面会自动关掉",
                    "&7看着机器转完，屏幕上出结果")));
        }

        player.openInventory(inv);
    }

    // ------------------------------------------------------------------ 赔付表

    public static void openPaytable(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        OddsGui.open(plugin, player, machine.kind, machine, false);
    }

    // ------------------------------------------------------------------ 工具

    /** 表里最高的三连赔率，用来给玩家一个「最多能赢多少」的量级。 */
    public static double peakMultiplier(SlotConfig cfg) {
        return 100.0;
    }

    private static Material symbolMaterial(int symbol) {
        return switch (symbol) {
            case SlotMachineGame.SEVEN -> Material.NETHER_STAR;
            case SlotMachineGame.DIAMOND -> Material.DIAMOND;
            case SlotMachineGame.BAR -> Material.IRON_INGOT;
            case SlotMachineGame.BELL -> Material.BELL;
            case SlotMachineGame.LEMON -> Material.GOLDEN_APPLE;
            default -> Material.APPLE;
        };
    }

    private static String fmt(double v) {
        return String.valueOf(Math.round(v * 100) / 100.0);
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack is = new ItemStack(material);
        ItemMeta meta = is.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Msg.c(name));
            if (!lore.isEmpty()) {
                List<String> colored = new ArrayList<>(lore.size());
                for (String line : lore) {
                    colored.add(Msg.c(line));
                }
                meta.setLore(colored);
            }
            is.setItemMeta(meta);
        }
        return is;
    }
}
