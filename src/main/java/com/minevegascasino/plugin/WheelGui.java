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
 * 财富轮盘的两个界面：控制台（选注额 / 开转）与 16 格赔率表。
 */
public final class WheelGui {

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

    private WheelGui() {
    }

    // ------------------------------------------------------------------ 统一版式

    /** 第 3 排正中的主操作键（摇 / 转 / 发牌 / 放球 / 入座）。 */
    static final int ACTION_SLOT = 22;

    /**
     * 底注档位在第 2 排居中排开，返回第一格的槽位。
     *
     * <p>五档 → 11..15（中心 13，正对下面的主按钮 22）；三档 → 12..14；七档 → 10..16。
     * 各界面都用这一个算法，档位数变了也不会歪。</p>
     */
    static int betStart(int count) {
        int n = Math.max(1, Math.min(count, 9));
        return 13 - (n - 1) / 2;
    }

    /** 各玩法面板统一铺黑玻璃底：深底压住之后，亮色按钮和选中光效才跳得出来。 */
    static void fillDark(Inventory inv) {
        ItemStack filler = item(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
    }

    public static void openPanel(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(Kind.PANEL, machine);
        Inventory inv = Bukkit.createInventory(holder, 27, Msg.c("&8命运之轮 · " + machine.name));
        holder.bind(inv);

        fillDark(inv);

        double balance = plugin.eco().balance(player);
        int bet = plugin.betOf(player);

        inv.setItem(0, item(Material.BOOK, "&e&l赔率表", List.of(
                "&7点开看 16 格的倍率与概率",
                "&8规则：指针停在哪一格，就按那格倍率派彩")));

        inv.setItem(4, item(Material.SUNFLOWER, "&6&l命运之轮", List.of(
                "&7你的KU币：&f" + fmt(balance),
                "&7当前注额：&e" + bet,
                "&7最高可得：&e" + WheelTable.payout(bet, jackpotSegment(), cfg.wheelDivisor) + " &7KU币",
                "",
                "&7本机累计：&f" + machine.spins + " &7次 / 投入 &f" + fmt(machine.moneyIn)
                        + " &7/ 派出 &f" + fmt(machine.moneyOut),
                "&7实测回收：&f" + String.format("%.1f%%", machine.actualRtp() * 100))));

        inv.setItem(8, item(Material.BARRIER, "&c关闭", List.of()));
        RankGui.addEntry(plugin, inv, machine);

        List<Integer> tiers = cfg.tiers;
        int start = betStart(tiers.size());
        for (int i = 0; i < tiers.size() && i < 9; i++) {
            int tier = tiers.get(i);
            boolean on = tier == bet;
            inv.setItem(start + i, betButton(on, i, tier, null));
        }

        inv.setItem(ACTION_SLOT, item(Material.GOLD_INGOT, "&6&l开　转", List.of(
                "&7押 &e" + bet + " &7KU币，转一次",
                "",
                "&8点一下就开始转动，结果在转之前已经定好")));

        player.openInventory(inv);
    }

    public static void openPaytable(MineKUCasinoPlugin plugin, Player player, Machine machine) {
        SlotConfig cfg = plugin.cfg();
        Holder holder = new Holder(Kind.PAYTABLE, machine);
        Inventory inv = Bukkit.createInventory(holder, 54, Msg.c("&8命运之轮 · 赔率表"));
        holder.bind(inv);

        fillDark(inv);

        inv.setItem(4, item(Material.SUNFLOWER, "&6&l16 格倍率", List.of(
                "&7回收率：&f" + String.format("%.2f%%", WheelTable.rtp(cfg.wheelDivisor) * 100),
                "&7有回报概率：&f" + String.format("%.1f%%", WheelTable.hitRate() * 100),
                "&7赚到概率：&f" + String.format("%.1f%%", WheelTable.profitRate(cfg.wheelDivisor) * 100))));

        for (int s = 0; s < WheelTable.SEGMENTS; s++) {
            int row = s / 8;
            int col = s % 8;
            int slot = 19 + row * 9 + col;
            int q = WheelTable.quarters(s);
            int kind = WheelTable.kindOf(q);
            Material mat = switch (kind) {
                case WheelTable.JACKPOT -> Material.NETHER_STAR;
                case WheelTable.WIN -> Material.GOLD_BLOCK;
                case WheelTable.PUSH -> Material.GOLD_NUGGET;
                case WheelTable.PARTIAL -> Material.GOLD_INGOT;
                default -> Material.COAL;
            };
            List<String> lore = new ArrayList<>();
            lore.add("&7倍率：&e" + WheelTable.multiplierText(s, cfg.wheelDivisor));
            lore.add("&7权重：&f" + WheelTable.weight(s) + " &8/ " + WheelTable.TOTAL_WEIGHT);
            lore.add("&7概率：&f" + String.format("%.2f%%", WheelTable.weight(s) * 100.0 / WheelTable.TOTAL_WEIGHT));
            if (q > 0) {
                lore.add("");
                lore.add("&7押 &f" + cfg.defaultBet + " &7可得 &e"
                        + WheelTable.payout(cfg.defaultBet, s, cfg.wheelDivisor) + " &7KU币");
            }
            inv.setItem(slot, item(mat, "&e第 " + (s + 1) + " 格", lore));
        }

        inv.setItem(40, item(Material.ARROW, "&a返回", List.of()));
        inv.setItem(44, item(Material.BARRIER, "&c关闭", List.of()));
        player.openInventory(inv);
    }

    private static int jackpotSegment() {
        int best = 0;
        for (int s = 0; s < WheelTable.SEGMENTS; s++) {
            if (WheelTable.quarters(s) > WheelTable.quarters(best)) {
                best = s;
            }
        }
        return best;
    }

    static ItemStack item(Material mat, String name, List<String> lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Msg.c(name));
            List<String> colored = new ArrayList<>(lore.size());
            for (String line : lore) {
                colored.add(Msg.c(line));
            }
            meta.setLore(colored);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** 带堆叠数量的图标（积分商店里「钻石 × 8」这种一眼能看出给多少）。 */
    static ItemStack item(Material mat, String name, List<String> lore, int amount) {
        ItemStack stack = item(mat, name, lore);
        stack.setAmount(Math.max(1, Math.min(64, amount)));
        return stack;
    }

    /** 注额档位图标：越贵越"高级"，材质形状差别大，不看提示也能分出高低。 */
    private static final Material[] BET_ICONS = {
            Material.IRON_NUGGET, Material.IRON_INGOT, Material.GOLD_INGOT, Material.GOLD_BLOCK,
            Material.DIAMOND, Material.EMERALD_BLOCK, Material.NETHERITE_INGOT, Material.NETHER_STAR,
    };

    /**
     * 注额档位按钮。原来各界面都用浅灰玻璃板，几块长得一模一样，不把鼠标移上去就读不出金额；
     * 这里改成按档位递进的材质 + 千分位数字 + 选中态附魔光效，扫一眼就知道哪档贵、当前选的哪档。
     *
     * @param index 档位序号（0 起，越大越贵）
     * @param extra 附加说明，可为 null
     */
    static ItemStack betButton(boolean selected, int index, int tier, List<String> extra) {
        Material mat = BET_ICONS[Math.min(Math.max(index, 0), BET_ICONS.length - 1)];
        List<String> lore = new ArrayList<>(4);
        lore.add(selected ? "&a▶ 当前注额" : "&7点一下换成 &f" + money(tier) + " &7KU币");
        if (extra != null) {
            lore.addAll(extra);
        }
        ItemStack stack = item(mat, (selected ? "&a&l▶ " : "&f&l") + money(tier) + " &7KU币", lore);
        if (selected) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                meta.setEnchantmentGlintOverride(Boolean.TRUE);
                stack.setItemMeta(meta);
            }
        }
        return stack;
    }

    /** 1000 → 1,000：位数挤在一起玩家容易看错一位。走机器那边的同一个实现，别两套口径。 */
    static String money(int v) {
        return MachineManager.fmt(v);
    }

    static String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.005) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format("%.2f", v);
    }
}
