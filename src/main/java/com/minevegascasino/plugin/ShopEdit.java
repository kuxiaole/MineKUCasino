package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 积分商店的游戏内编辑器（{@code /slot shop edit}）。
 *
 * <p>做这个界面就是为了不用背物品 ID：管理员把要卖的东西拿在光标上（或者拿在主手），
 * 点一下空位，物品的完整数据就被存进 shop.yml —— CraftEngine、MythicMobs、带 NBT 的
 * 普通物品都一样，发放时原样还原。</p>
 *
 * <p>商品格子沿用玩家界面的槽位（同一套 {@link PointsGui#ITEM_SLOTS}），
 * 编辑时看到的位置就是玩家看到的位置，不会「编辑时在第 1 格、上线跑到第 4 格」。</p>
 */
public final class ShopEdit {

    private static final int SLOT_CLOSE_A = 0;
    private static final int SLOT_INFO = 4;
    private static final int SLOT_RELOAD = 8;
    private static final int SLOT_PREVIEW = 45;
    private static final int SLOT_CLOSE_B = 49;

    private static final int ITEM_BACK = 0;
    private static final int ITEM_PREVIEW = 4;
    private static final int ITEM_CLOSE = 8;
    private static final int ITEM_COST = 19;
    private static final int ITEM_NAME = 20;
    private static final int ITEM_LORE = 21;
    private static final int ITEM_AMOUNT = 22;
    private static final int ITEM_SWAP = 23;
    private static final int ITEM_COMMANDS = 24;
    private static final int ITEM_UP = 39;
    private static final int ITEM_DOWN = 41;
    private static final int ITEM_DELETE = 43;

    /** 删除要按两下：第一下只是变红提示，5 秒内再点才真删。 */
    private static final long DELETE_WINDOW_MS = 5_000L;

    private static final class DeleteAsk {
        final int index;
        final long at;

        DeleteAsk(int index, long at) {
            this.index = index;
            this.at = at;
        }
    }

    private static final Map<UUID, DeleteAsk> DELETE = new ConcurrentHashMap<>();

    public static final class ListHolder implements InventoryHolder {
        private Inventory inv;

        void bind(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    public static final class ItemHolder implements InventoryHolder {
        final int index;
        private Inventory inv;

        ItemHolder(int index) {
            this.index = index;
        }

        void bind(Inventory inv) {
            this.inv = inv;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private ShopEdit() {
    }

    // ------------------------------------------------------------------ 列表

    public static void openList(MineKUCasinoPlugin plugin, Player player) {
        Shop shop = plugin.shop();
        ListHolder holder = new ListHolder();
        Inventory inv = Bukkit.createInventory(holder, 54, Msg.c("&8积分商店 · 编辑"));
        holder.bind(inv);

        ItemStack filler = WheelGui.item(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < 54; i++) {
            inv.setItem(i, filler);
        }

        List<Shop.Item> items = shop.items();
        for (int i = 0; i < PointsGui.ITEM_SLOTS.length; i++) {
            int slot = PointsGui.ITEM_SLOTS[i];
            if (i < items.size()) {
                inv.setItem(slot, productButton(items.get(i)));
            } else {
                inv.setItem(slot, emptyButton(i + 1));
            }
        }

        List<String> info = new ArrayList<>(List.of(
                "&f1. &7把要卖的东西拿在光标上",
                "&8   （背包里点一下捡起来，或拿在主手）",
                "&f2. &7点一个绿框空位 → 立刻上架",
                "&f3. &7点商品改价格 / 名字 / 数量 / 说明",
                "",
                "&7物品按原样保存，不用记 ID",
                "&8CraftEngine、MythicMobs、带 NBT 的都行",
                "",
                "&7改动即时写盘，玩家不用重连",
                "&7右键商品 = 换成光标上这件",
                "",
                "&7当前商品：&f" + items.size() + " &7/ &f" + Shop.MAX_ITEMS));
        inv.setItem(SLOT_INFO, WheelGui.item(Material.WRITABLE_BOOK, "&e怎么上架", info));
        inv.setItem(SLOT_RELOAD, WheelGui.item(Material.CLOCK, "&e重新读取 shop.yml",
                List.of("&7手改过文件后点这里", "&8未保存的编辑会以文件为准")));
        inv.setItem(SLOT_PREVIEW, WheelGui.item(Material.ENDER_EYE, "&e预览玩家界面",
                List.of("&7用你自己的余额看一眼")));
        inv.setItem(SLOT_CLOSE_A, WheelGui.item(Material.BARRIER, "&c关闭", List.of()));
        inv.setItem(SLOT_CLOSE_B, WheelGui.item(Material.BARRIER, "&c关闭", List.of()));

        player.openInventory(inv);
    }

    /** 已上架商品在编辑器里的样子：保留物品本身，再补一行后台信息。 */
    private static ItemStack productButton(Shop.Item it) {
        List<String> lore = new ArrayList<>();
        lore.add("&8ID：" + it.id);
        lore.add("&7价格：&e" + Points.fmt(it.cost) + " &7积分");
        lore.add("&7每次给：&f×" + it.amount());
        if (it.custom()) {
            lore.add("&7来源：&a自定义物品原件");
        } else if (it.give != null) {
            lore.add("&7来源：&f" + it.give.name() + " ×" + it.giveAmount);
        }
        if (!it.commands.isEmpty()) {
            lore.add("&7附带命令：&f" + it.commands.size() + " 条");
        }
        lore.add("");
        lore.add("&e▶ 左键编辑");
        lore.add("&e▶ 右键换成手上的物品");
        return Shop.icon(it, lore);
    }

    private static ItemStack emptyButton(int no) {
        return WheelGui.item(Material.LIME_STAINED_GLASS_PANE, "&a空位 &8#" + no, List.of(
                "&7把物品拿在光标上点这里",
                "&7就能上架"));
    }

    // ------------------------------------------------------------------ 单个商品

    public static void openItem(MineKUCasinoPlugin plugin, Player player, int index) {
        Shop shop = plugin.shop();
        if (index < 0 || index >= shop.items().size()) {
            openList(plugin, player);
            return;
        }
        Shop.Item it = shop.items().get(index);
        ItemHolder holder = new ItemHolder(index);
        Inventory inv = Bukkit.createInventory(holder, 54, Msg.c("&8商品编辑 · " + it.id));
        holder.bind(inv);

        ItemStack filler = WheelGui.item(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        for (int i = 0; i < 54; i++) {
            inv.setItem(i, filler);
        }

        inv.setItem(ITEM_PREVIEW, Shop.icon(it, List.of(
                "",
                "&8这一格就是玩家看到的样子")));

        inv.setItem(ITEM_COST, WheelGui.item(Material.GOLD_INGOT, "&e价格 &f" + Points.fmt(it.cost) + " &7积分",
                List.of("&7左键改成别的数字")));

        inv.setItem(ITEM_NAME, WheelGui.item(Material.NAME_TAG, "&e显示名",
                List.of("&7当前：&f" + (it.name.isBlank() ? "用物品自带的名字" : it.name),
                        "&7左键改；输入 &f- &7恢复物品原名")));

        inv.setItem(ITEM_LORE, WheelGui.item(Material.BOOK, "&e说明 &7(" + it.lore.size() + " 行)",
                List.of("&7左键追加一行", "&7输入 &f- &7清空全部")));

        int cap = it.custom()
                ? Math.max(1, Math.min(64, it.stack.getMaxStackSize()))
                : 64;
        inv.setItem(ITEM_AMOUNT, WheelGui.item(Material.HOPPER, "&e每次给 &f×" + it.amount(),
                List.of("&7左键改数量（1~" + cap + "）")));

        inv.setItem(ITEM_SWAP, WheelGui.item(Material.ITEM_FRAME, "&e换成手上的物品",
                List.of("&7把新物品拿在光标上或主手", "&7点这里替换（发放内容跟着换）")));

        List<String> cmdLore = new ArrayList<>();
        if (it.commands.isEmpty()) {
            cmdLore.add("&7当前没有命令");
        } else {
            for (int i = 0; i < it.commands.size() && i < 8; i++) {
                cmdLore.add("&8· &f" + it.commands.get(i));
            }
            if (it.commands.size() > 8) {
                cmdLore.add("&8… 还有 " + (it.commands.size() - 8) + " 条");
            }
        }
        cmdLore.add("");
        cmdLore.add("&7左键追加一条，右键清空");
        inv.setItem(ITEM_COMMANDS, WheelGui.item(Material.COMMAND_BLOCK,
                "&e发货命令 &7(" + it.commands.size() + " 条)", cmdLore));

        inv.setItem(ITEM_UP, WheelGui.item(Material.ARROW, "&e前移", List.of("&7和前一格换位置")));
        inv.setItem(ITEM_DOWN, WheelGui.item(Material.ARROW, "&e后移", List.of("&7和后一格换位置")));

        DeleteAsk ask = DELETE.get(player.getUniqueId());
        boolean hot = ask != null && ask.index == index
                && System.currentTimeMillis() - ask.at <= DELETE_WINDOW_MS;
        inv.setItem(ITEM_DELETE, hot
                ? WheelGui.item(Material.RED_STAINED_GLASS_PANE, "&c&l再点一次确认删除",
                        List.of("&7这一下就真删了，5 秒内有效"))
                : WheelGui.item(Material.LAVA_BUCKET, "&c删除这个商品",
                        List.of("&7点了还要再确认一次")));

        inv.setItem(ITEM_BACK, WheelGui.item(Material.ARROW, "&e返回列表", List.of()));
        inv.setItem(ITEM_CLOSE, WheelGui.item(Material.BARRIER, "&c关闭", List.of()));

        player.openInventory(inv);
    }

    // ------------------------------------------------------------------ 点击

    public static void clickList(MineKUCasinoPlugin plugin, Player player, org.bukkit.event.inventory.InventoryClickEvent event,
                                 Inventory top, ListHolder holder) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == SLOT_CLOSE_A || slot == SLOT_CLOSE_B) {
            player.closeInventory();
            return;
        }
        if (slot == SLOT_RELOAD) {
            plugin.reloadShop();
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.4f);
            plugin.msg().send(player, "&a已重新读取 shop.yml，现在 " + plugin.shop().items().size() + " 个商品。");
            reopen(plugin, player, () -> openList(plugin, player));
            return;
        }
        if (slot == SLOT_PREVIEW) {
            reopen(plugin, player, () -> PointsGui.open(plugin, player));
            return;
        }

        int index = indexOf(slot);
        if (index < 0) {
            return;
        }
        Shop shop = plugin.shop();
        Shop.Item existing = index < shop.items().size() ? shop.items().get(index) : null;
        ItemStack source = source(player, event);

        if (existing == null) {
            if (source == null) {
                plugin.msg().send(player, "&c先把要卖的东西拿在光标上（背包里点一下捡起），再点这个空位。");
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
                return;
            }
            if (shop.items().size() >= Shop.MAX_ITEMS) {
                plugin.msg().send(player, "&c商品已满 " + Shop.MAX_ITEMS + " 个，先删一个再加。");
                return;
            }
            Shop.Item created = shop.addStack(source, 100);
            boolean saved = shop.save(plugin);
            plugin.msg().send(player, "&a已上架 &f" + created.id + "&a（默认 100 分，点进去改价格）"
                    + (saved ? "" : " &c—— 但写文件失败，看控制台"));
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.6f);
            final int at = shop.items().indexOf(created);
            reopen(plugin, player, () -> openItem(plugin, player, at));
            return;
        }

        // 右键：把商品换成光标上这件（保留价格与说明，只换发放的东西）。
        // 只认光标，不认主手 —— 手里拿着东西随手右键一下就把商品换掉太容易误操作
        ClickType click = event.getClick();
        ItemStack onCursor = cursor(event);
        if (onCursor != null && (click == ClickType.RIGHT || click == ClickType.SHIFT_RIGHT)) {
            existing.setStack(onCursor);
            boolean saved = shop.save(plugin);
            plugin.msg().send(player, "&a已把 &f" + existing.id + "&a 换成 &f" + onCursor.getType().name()
                    + "&a。" + (saved ? "" : " &c写文件失败，看控制台"));
            reopen(plugin, player, () -> openItem(plugin, player, index));
            return;
        }
        reopen(plugin, player, () -> openItem(plugin, player, index));
    }

    public static void clickItem(MineKUCasinoPlugin plugin, Player player, org.bukkit.event.inventory.InventoryClickEvent event,
                                 Inventory top, ItemHolder holder) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        Shop shop = plugin.shop();
        int index = holder.index;
        if (index < 0 || index >= shop.items().size()) {
            reopen(plugin, player, () -> openList(plugin, player));
            return;
        }
        Shop.Item it = shop.items().get(index);
        int slot = event.getRawSlot();
        ClickType click = event.getClick();

        switch (slot) {
            case ITEM_BACK -> reopen(plugin, player, () -> openList(plugin, player));
            case ITEM_CLOSE -> player.closeInventory();
            case ITEM_COST -> askCost(plugin, player, index);
            case ITEM_NAME -> askName(plugin, player, index);
            case ITEM_LORE -> askLore(plugin, player, index);
            case ITEM_AMOUNT -> askAmount(plugin, player, index);
            case ITEM_SWAP -> {
                ItemStack source = source(player, event);
                if (source == null) {
                    plugin.msg().send(player, "&c把新物品拿在光标上（或主手）再点这里。");
                    return;
                }
                it.setStack(source);
                boolean saved = shop.save(plugin);
                plugin.msg().send(player, "&a已换成 &f" + source.getType().name()
                        + "&a，每次给 ×" + it.amount() + (saved ? "" : " &c（写文件失败）"));
                reopenItem(plugin, player, index);
            }
            case ITEM_COMMANDS -> {
                if (click == ClickType.RIGHT || click == ClickType.SHIFT_RIGHT) {
                    it.commands.clear();
                    boolean saved = shop.save(plugin);
                    plugin.msg().send(player, "&a已清空这个商品的发货命令。" + (saved ? "" : " &c（写文件失败）"));
                    reopenItem(plugin, player, index);
                } else {
                    askCommand(plugin, player, index);
                }
            }
            case ITEM_UP -> {
                shop.move(index, -1);
                shop.save(plugin);
                reopen(plugin, player, () -> openList(plugin, player));
            }
            case ITEM_DOWN -> {
                shop.move(index, 1);
                shop.save(plugin);
                reopen(plugin, player, () -> openList(plugin, player));
            }
            case ITEM_DELETE -> {
                DeleteAsk ask = DELETE.get(player.getUniqueId());
                if (ask != null && ask.index == index
                        && System.currentTimeMillis() - ask.at <= DELETE_WINDOW_MS) {
                    DELETE.remove(player.getUniqueId());
                    String id = it.id;
                    shop.remove(index);
                    boolean saved = shop.save(plugin);
                    plugin.msg().send(player, "&c已删除 &f" + id + "&c。" + (saved ? "" : " &c（写文件失败）"));
                    reopen(plugin, player, () -> openList(plugin, player));
                } else {
                    DELETE.put(player.getUniqueId(), new DeleteAsk(index, System.currentTimeMillis()));
                    plugin.msg().send(player, "&e再点一次那个红色格子就真删了（5 秒内有效）。");
                    reopenItem(plugin, player, index);
                }
            }
            default -> {
                // 预览格、空白格：什么都不做
            }
        }
    }

    // ------------------------------------------------------------------ 输入

    private static void askCost(MineKUCasinoPlugin plugin, Player player, int index) {
        Shop shop = plugin.shop();
        plugin.chat().ask(player, "&e这件现在卖 &f" + Points.fmt(shop.items().get(index).cost)
                + " &e分，输入新的价格（整数）：", text -> {
            long v;
            try {
                v = Long.parseLong(text.replace(",", "").trim());
            } catch (NumberFormatException e) {
                plugin.msg().send(player, "&c不是整数，价格没改。");
                reopenItem(plugin, player, index);
                return;
            }
            if (v <= 0 || v > Shop.MAX_COST) {
                plugin.msg().send(player, "&c价格要在 1 ~ " + Shop.MAX_COST + " 之间。");
                reopenItem(plugin, player, index);
                return;
            }
            Shop.Item it = itemAt(plugin, index);
            if (it == null) {
                openList(plugin, player);
                return;
            }
            it.cost = v;
            boolean saved = shop.save(plugin);
            plugin.msg().send(player, "&a价格改成 &e" + Points.fmt(v) + " &a积分。" + (saved ? "" : " &c（写文件失败）"));
            reopenItem(plugin, player, index);
        });
    }

    private static void askName(MineKUCasinoPlugin plugin, Player player, int index) {
        plugin.chat().ask(player, "&e输入新的显示名（可以用 & 颜色码，输入 &f- &e恢复物品原名）：", text -> {
            Shop shop = plugin.shop();
            Shop.Item it = itemAt(plugin, index);
            if (it == null) {
                openList(plugin, player);
                return;
            }
            it.name = text.equals("-") ? "" : text;
            boolean saved = shop.save(plugin);
            plugin.msg().send(player, "&a名字已更新。" + (saved ? "" : " &c（写文件失败）"));
            reopenItem(plugin, player, index);
        });
    }

    private static void askLore(MineKUCasinoPlugin plugin, Player player, int index) {
        plugin.chat().ask(player, "&e输入要追加的一行说明（输入 &f- &e清空全部）：", text -> {
            Shop shop = plugin.shop();
            Shop.Item it = itemAt(plugin, index);
            if (it == null) {
                openList(plugin, player);
                return;
            }
            if (text.equals("-")) {
                it.lore.clear();
            } else {
                if (it.lore.size() >= 12) {
                    plugin.msg().send(player, "&c说明最多 12 行，先用 &f- &c清空再加。");
                    reopenItem(plugin, player, index);
                    return;
                }
                it.lore.add(text);
            }
            boolean saved = shop.save(plugin);
            plugin.msg().send(player, "&a说明已更新，现在 " + it.lore.size() + " 行。"
                    + (saved ? "" : " &c（写文件失败）"));
            reopenItem(plugin, player, index);
        });
    }

    private static void askAmount(MineKUCasinoPlugin plugin, Player player, int index) {
        Shop.Item probe = itemAt(plugin, index);
        // 上限跟着物品本身走：武器、装备这类最大堆叠就是 1，写着 1~64 会让人白输
        final int max = probe == null ? 64
                : probe.custom() ? Math.max(1, Math.min(64, probe.stack.getMaxStackSize())) : 64;
        plugin.chat().ask(player, "&e输入每次兑换给几个（1~" + max + " 的整数）：", text -> {
            Shop shop = plugin.shop();
            Shop.Item it = itemAt(plugin, index);
            if (it == null) {
                openList(plugin, player);
                return;
            }
            int v;
            try {
                v = Integer.parseInt(text.trim());
            } catch (NumberFormatException e) {
                plugin.msg().send(player, "&c不是整数，数量没改。");
                reopenItem(plugin, player, index);
                return;
            }
            if (v < 1 || v > max) {
                plugin.msg().send(player, "&c数量要在 1~" + max + " 之间。");
                reopenItem(plugin, player, index);
                return;
            }
            it.setAmount(v);
            boolean saved = shop.save(plugin);
            plugin.msg().send(player, "&a每次给 &f×" + it.amount() + "&a。" + (saved ? "" : " &c（写文件失败）"));
            reopenItem(plugin, player, index);
        });
    }

    private static void askCommand(MineKUCasinoPlugin plugin, Player player, int index) {
        plugin.chat().ask(player, "&e输入一条控制台命令（不用带 /，{player} 会替换成玩家名）：", text -> {
            Shop shop = plugin.shop();
            Shop.Item it = itemAt(plugin, index);
            if (it == null) {
                openList(plugin, player);
                return;
            }
            String line = text.trim();
            while (line.startsWith("/")) {
                line = line.substring(1).trim();
            }
            if (line.isEmpty()) {
                plugin.msg().send(player, "&c命令是空的，没加。");
                reopenItem(plugin, player, index);
                return;
            }
            if (it.commands.size() >= 10) {
                plugin.msg().send(player, "&c一个商品最多 10 条命令。");
                reopenItem(plugin, player, index);
                return;
            }
            it.commands.add(line);
            boolean saved = shop.save(plugin);
            plugin.msg().send(player, "&a已加命令：&f" + line + (saved ? "" : " &c（写文件失败）"));
            reopenItem(plugin, player, index);
        });
    }

    // ------------------------------------------------------------------ 小工具

    private static Shop.Item itemAt(MineKUCasinoPlugin plugin, int index) {
        Shop shop = plugin.shop();
        if (index < 0 || index >= shop.items().size()) {
            return null;
        }
        return shop.items().get(index);
    }

    /** 光标上的物品优先，没有就取主手 —— 两种拿法都算「手里拿着」。 */
    static ItemStack source(Player player, org.bukkit.event.inventory.InventoryClickEvent event) {
        ItemStack cursor = event == null ? null : event.getCursor();
        if (cursor != null && !cursor.getType().isAir() && cursor.getAmount() > 0) {
            return cursor.clone();
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand.getType() != Material.AIR && hand.getAmount() > 0) {
            return hand.clone();
        }
        return null;
    }

    /** 只认光标上的物品（替换这类操作宁可严格一点）。 */
    private static ItemStack cursor(org.bukkit.event.inventory.InventoryClickEvent event) {
        ItemStack c = event == null ? null : event.getCursor();
        if (c != null && !c.getType().isAir() && c.getAmount() > 0) {
            return c.clone();
        }
        return null;
    }

    /** 点空位 / 商品时，这个格子是第几个商品（不是商品格返回 -1）。 */
    private static int indexOf(int slot) {
        for (int i = 0; i < PointsGui.ITEM_SLOTS.length; i++) {
            if (PointsGui.ITEM_SLOTS[i] == slot) {
                return i;
            }
        }
        return -1;
    }

    private static void reopen(MineKUCasinoPlugin plugin, Player player, Runnable action) {
        // 在点击事件里直接换界面容易让客户端报「ignoring click」，隔一 tick 再开；
        // 换界面只能在玩家自己的线程上做（Folia）
        Sched.player(plugin, player, action);
    }

    private static void reopenItem(MineKUCasinoPlugin plugin, Player player, int index) {
        Shop shop = plugin.shop();
        if (shop.items().isEmpty()) {
            reopen(plugin, player, () -> openList(plugin, player));
            return;
        }
        int i = Math.max(0, Math.min(shop.items().size() - 1, index));
        reopen(plugin, player, () -> openItem(plugin, player, i));
    }
}
