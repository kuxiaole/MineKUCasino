package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.ArrayList;
import java.util.List;

/** Read-only disclosure pages; every navigation runs on the player's scheduler. */
final class OddsGui {
    static final class Holder implements InventoryHolder {
        final Machine back;
        final boolean solo;
        Inventory inventory;
        Holder(Machine back, boolean solo) { this.back = back; this.solo = solo; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private OddsGui() {}

    static void addEntry(Inventory inventory) {
        inventory.setItem(0, WheelGui.item(Material.BOOK, "&e&l规则与概率", List.of(
                "&7点击查看当前配置的概率、返还与消耗说明",
                "&7可切换查看全部七种玩法",
                "&8返还包含可退回的投入；净盈亏 = 返还 − 实际投入")));
    }

    static void open(MineKUCasinoPlugin plugin, Player player, Machine.Kind kind, Machine back, boolean solo) {
        Holder holder = new Holder(back, solo);
        Inventory inv = Bukkit.createInventory(holder, 54, Msg.c("&8规则与概率 · " + MachineManager.kindName(kind)));
        holder.inventory = inv;
        WheelGui.fillDark(inv);
        Machine.Kind[] kinds = Machine.Kind.values();
        for (int i = 0; i < kinds.length; i++) {
            inv.setItem(i, WheelGui.item(kinds[i] == kind ? Material.ENCHANTED_BOOK : Material.BOOK,
                    (kinds[i] == kind ? "&a&l" : "&e") + MachineManager.kindName(kinds[i]),
                    List.of("&7点击查看 " + kinds[i].name().toLowerCase(java.util.Locale.ROOT))));
        }
        OddsDisclosure.Page page = OddsDisclosure.page(kind, plugin.cfg(), plugin.betOf(player));
        inv.setItem(13, WheelGui.item(Material.PAPER, "&6&l" + page.title() + " · 规则", colored(page.rules())));
        int slot = 18;
        for (OddsDisclosure.Outcome outcome : page.outcomes()) {
            inv.setItem(slot++, WheelGui.item(outcome.payout() > 0 ? Material.GOLD_NUGGET : Material.GRAY_DYE,
                    "&e" + outcome.label(), List.of(
                            "&7结果概率：&e" + OddsDisclosure.percent(outcome.probability()),
                            "&7返还倍率：&f×" + OddsDisclosure.number(outcome.multiplier()),
                            "&7当前投入时返还：&f" + outcome.payout() + " KU币")));
        }
        for (OddsDisclosure.Card card : page.cards()) {
            inv.setItem(slot++, WheelGui.item(Material.WRITABLE_BOOK, "&e&l" + card.title(), colored(card.lines())));
        }
        inv.setItem(45, WheelGui.item(Material.OAK_SIGN, "&e统计口径", List.of(
                "&7返还总额包含可退回的投入，不会额外再退一次",
                "&7净盈亏 = 返还总额 − 实际已扣总投入",
                "&7概率是长期理论值，不保证每次结果或短期收益",
                "&7取整已计入当前投入额的理论返还率",
                "&7概率保留 4 位小数，显示合计可能有舍入误差",
                "&7不包含积分兑换或称号价值；管理员测试强制结果除外",
                "&7配置更新后重新打开本页以刷新公示")));
        if (back != null) inv.setItem(49, WheelGui.item(Material.ARROW, "&e返回机台", List.of()));
        inv.setItem(53, WheelGui.item(Material.BARRIER, "&c关闭", List.of()));
        player.openInventory(inv);
    }

    private static List<String> colored(List<String> lines) {
        List<String> result = new ArrayList<>(lines.size());
        for (String line : lines) result.add("&7" + line);
        return result;
    }

    static void click(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                      Inventory top, Holder holder) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) return;
        int slot = event.getRawSlot();
        Machine.Kind[] kinds = Machine.Kind.values();
        if (slot >= 0 && slot < kinds.length) {
            Sched.player(plugin, player, () -> open(plugin, player, kinds[slot], holder.back, holder.solo));
        } else if (slot == 49 && holder.back != null) {
            Sched.player(plugin, player, () -> {
                if (holder.solo && holder.back.kind == Machine.Kind.POKER) {
                    PokerGui.open(plugin, player, holder.back);
                } else {
                    RankGui.backTo(plugin, player, holder.back);
                }
            });
        } else if (slot == 53) Sched.player(plugin, player, player::closeInventory);
    }
}
