package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 积分兑换界面。
 *
 * <p>上面一行是余额与累计消费，中间三行是商品，点一下就换。
 * 商品和价格全部来自 {@code shop.yml} —— 管理员改完 {@code /slot admin reload} 立刻生效。</p>
 *
 * <p>扣分与发放的顺序是「先扣、发不出去就退」：宁可多一次退款流水，也不能出现
 * 积分扣了东西没到手的情况。</p>
 */
public final class PointsGui {

    /** 商品格：三行，每行 7 个，一共 21 个（编辑界面沿用同一套槽位）。 */
    static final int[] ITEM_SLOTS = itemSlots();

    private static final int SLOT_BALANCE = 4;
    private static final int SLOT_FOOTER = 48;
    private static final int SLOT_CLOSE = 49;

    public static final class Holder implements InventoryHolder {
        /** 格子 → 商品。点哪个格子换哪个，不去猜顺序。 */
        final Map<Integer, Shop.Item> slots = new LinkedHashMap<>();
        private Inventory inv;

        void bind(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private PointsGui() {
    }

    private static int[] itemSlots() {
        int[] out = new int[Shop.MAX_ITEMS];
        int n = 0;
        for (int row = 0; row < 3; row++) {
            int base = 10 + row * 9;
            for (int col = 0; col < 7 && n < out.length; col++) {
                out[n++] = base + col;
            }
        }
        return out;
    }

    public static void open(MineKUCasinoPlugin plugin, Player player) {
        Shop shop = plugin.shop();
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, Msg.c(shop.title()));
        holder.bind(inv);

        WheelGui.fillDark(inv);

        inv.setItem(SLOT_BALANCE, balance(plugin, player));

        List<Shop.Item> items = shop.items();
        for (int i = 0; i < items.size() && i < ITEM_SLOTS.length; i++) {
            Shop.Item it = items.get(i);
            int slot = ITEM_SLOTS[i];
            inv.setItem(slot, button(plugin, player, it));
            holder.slots.put(slot, it);
        }

        inv.setItem(SLOT_FOOTER, WheelGui.item(Material.BOOK, "&e怎么攒积分", List.of(
                shop.footer(),
                "",
                "&7每消费 &f" + Math.max(1, plugin.cfg().pointsPer) + " &7KU币得 &f1 &7积分",
                "&7六类机器都算，退款局不算")));
        inv.setItem(SLOT_CLOSE, WheelGui.item(Material.BARRIER, "&c关闭", List.of()));
        player.openInventory(inv);
    }

    /** 顶部那颗：当前积分、累计消费、已兑换。 */
    private static ItemStack balance(MineKUCasinoPlugin plugin, Player player) {
        Points pts = plugin.points();
        long have = pts.get(player.getUniqueId());
        long spent = pts.spentOf(player.getUniqueId());
        long used = pts.redeemedOf(player.getUniqueId());
        return WheelGui.item(Material.SUNFLOWER, "&6&l我的积分 &f" + Points.fmt(have), List.of(
                "&7当前积分：&e" + Points.fmt(have),
                "&7累计消费：&f" + Points.fmt(spent) + " &7KU币",
                "&7累计兑换：&f" + Points.fmt(used) + " &7积分",
                "",
                "&8消费 " + Math.max(1, plugin.cfg().pointsPer) + " KU币 = 1 积分"));
    }

    /** 一颗商品按钮：配置的文案 + 价格，够不够买一眼能看出来。 */
    static ItemStack button(MineKUCasinoPlugin plugin, Player player, Shop.Item item) {
        long have = plugin.points().get(player.getUniqueId());
        boolean enough = have >= item.cost;

        List<String> lore = new ArrayList<>(item.lore.size() + 4);
        lore.addAll(item.lore);
        if (!item.lore.isEmpty()) {
            lore.add("");
        }
        if (enough) {
            lore.add("&7价格：&e" + Points.fmt(item.cost) + " &7积分");
            lore.add("&a▶ 点击兑换");
        } else {
            lore.add("&7价格：&c" + Points.fmt(item.cost) + " &7积分");
            lore.add("&c还差 &f" + Points.fmt(item.cost - have) + " &c积分");
        }
        // 自定义物品直接把原件摆上去（名字、Lore、贴图都保留），老式商品按材质现造
        return Shop.icon(item, lore);
    }

    // ------------------------------------------------------------------ 兑换

    /** 点了一颗商品：够就扣分兑换，发不出去原样退回。 */
    public static void buy(MineKUCasinoPlugin plugin, Player player, Shop.Item item) {
        Points pts = plugin.points();
        long have = pts.get(player.getUniqueId());
        if (have < item.cost) {
            plugin.msg().send(player, "&c积分不够：这件要 &e" + Points.fmt(item.cost)
                    + " &c分，你现在有 &e" + Points.fmt(have) + " &c分。");
            player.playSound(player.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
            return;
        }
        if (!pts.redeem(player.getUniqueId(), item.cost, "兑换 " + plain(item.label()))) {
            plugin.msg().send(player, "&c兑换失败，请稍后再试。");
            return;
        }
        boolean ok;
        try {
            ok = deliver(plugin, player, item);
        } catch (Throwable t) {
            ok = false;
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "[兑换失败] " + player.getName() + " 兑换 " + item.id, t);
        }
        if (!ok) {
            // 东西没发出去，积分原样退回（流水里留痕，方便对账）
            pts.refund(player.getUniqueId(), player.getName(), item.cost, "兑换失败退款：" + plain(item.label()));
            plugin.msg().send(player, "&c兑换没成功，&e" + Points.fmt(item.cost) + " &c积分已退回。");
            return;
        }
        plugin.msg().send(player, "&a兑换成功：&f" + item.label() + " &7（-&e"
                + Points.fmt(item.cost) + " &7积分，剩 &e"
                + Points.fmt(pts.get(player.getUniqueId())) + "&7）");
        player.playSound(player.getLocation(), org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
        // 界面留在原地，余额和「还差多少」刷新一遍
        open(plugin, player);
    }

    /** 发东西：先给物品（背包满就掉在脚下，不吞），再跑命令。 */
    private static boolean deliver(MineKUCasinoPlugin plugin, Player player, Shop.Item item) {
        boolean any = false;
        ItemStack reward = item.reward();
        if (reward != null) {
            give(player, reward);
            any = true;
        }
        for (String raw : item.commands) {
            String line = raw.replace("{player}", player.getName());
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line);
            any = true;
        }
        if (!any) {
            plugin.getLogger().warning("[兑换] 商品 " + item.id + " 既没给物品也没命令，等于白扣分");
        }
        return any;
    }

    /** 背包塞不下的部分掉在脚下，不静默吞掉。 */
    private static void give(Player player, ItemStack stack) {
        Map<Integer, ItemStack> left = player.getInventory().addItem(stack);
        for (ItemStack rest : left.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), rest);
        }
    }

    /** 去掉颜色码，写流水用（CSV 里不需要转义符号）。 */
    static String plain(String s) {
        return s == null ? "" : org.bukkit.ChatColor.stripColor(Msg.c(s));
    }
}
