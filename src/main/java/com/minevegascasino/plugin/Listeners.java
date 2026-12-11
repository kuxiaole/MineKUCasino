package com.minevegascasino.plugin;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 交互入口：点机器、点界面、别把机器打坏。 */
public final class Listeners implements Listener {

    private final MineKUCasinoPlugin plugin;
    private static final Map<String, Machine.Kind> CE_MACHINE_ITEMS = Map.of(
            "minevegascasino:slot_machine", Machine.Kind.SLOT,
            "minevegascasino:fortune_wheel", Machine.Kind.WHEEL,
            "minevegascasino:duck_derby", Machine.Kind.DERBY,
            "minevegascasino:plinko", Machine.Kind.PLINKO,
            "minevegascasino:roulette_table", Machine.Kind.ROULETTE,
            "minevegascasino:blackjack_table", Machine.Kind.BLACKJACK,
            "minevegascasino:poker_table", Machine.Kind.POKER
    );

    /**
     * 最近一次开界面是哪一刻（毫秒）。手滑连点右键会连续触发 3~5 次实体交互，
     * 每次都要把整屏 54 格重新拼一遍（十几毫秒），叠起来就是一次卡顿。
     * 300 毫秒内的第二次直接吞掉 —— 界面本来就已经开着，重开没有任何意义。
     */
    private final java.util.Map<java.util.UUID, Long> lastOpen = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long OPEN_COOLDOWN_MS = 300L;

    public Listeners(MineKUCasinoPlugin plugin) {
        this.plugin = plugin;
    }

    /** 玩家退出时把这个人的冷却记录删掉，别让 map 一直长。 */
    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
        plugin.playerJoined(event.getPlayer());
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        lastOpen.remove(event.getPlayer().getUniqueId());
        plugin.playerQuit(event.getPlayer());
    }

    /** CE 机台道具直接生成对应的可交互机台；模型 key 同时作为轻量、稳定的物品标识。 */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMachineItemPlace(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null) {
            return;
        }
        Key model = item.getData(DataComponentTypes.ITEM_MODEL);
        Machine.Kind kind = model == null ? null : CE_MACHINE_ITEMS.get(model.asString());
        if (kind == null) {
            return;
        }
        event.setCancelled(true);

        Player player = event.getPlayer();
        if (!player.hasPermission("minevegascasino.admin")) {
            plugin.msg().send(player, "&c只有管理员可以摆放游艺中心机台。");
            return;
        }
        if (event.getBlockFace() != org.bukkit.block.BlockFace.UP) {
            plugin.msg().send(player, "&c请拿着机台道具右键地面方块的顶面放置。");
            return;
        }

        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        org.bukkit.World world = clicked.getWorld();
        var face = event.getBlockFace();
        int targetX = clicked.getX() + face.getModX();
        int targetY = clicked.getY() + face.getModY();
        int targetZ = clicked.getZ() + face.getModZ();
        Location at = new Location(world, targetX, targetY, targetZ);
        // The interaction event runs on the player's entity thread. Do not inspect or
        // mutate a target owned by another Folia region.
        if (Sched.folia() && !Bukkit.isOwnedByCurrentRegion(at)) {
            plugin.msg().send(player, "&c放置点跨越 Folia 区域边界，请换一个位置。");
            return;
        }
        Block target = world.getBlockAt(targetX, targetY, targetZ);
        if (target.getType().isSolid()) {
            plugin.msg().send(player, "&c这里没有足够空间放置机台。");
            return;
        }

        float yaw = (player.getLocation().getYaw() + 180f) % 360f;
        String name;
        do {
            name = "ce_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        } while (plugin.machines().get(name) != null);

        Machine machine = plugin.machines().create(kind, name, at, yaw);
        if (machine == null) {
            plugin.msg().send(player, "&c这个位置无法放置机台；可能已被占用，或机台跨越 Folia 区域。");
            return;
        }

        if (player.getGameMode() != GameMode.CREATIVE) {
            ItemStack held = player.getInventory().getItemInMainHand();
            if (held.getAmount() <= 1) {
                player.getInventory().setItemInMainHand(ItemStack.of(Material.AIR));
            } else {
                held.setAmount(held.getAmount() - 1);
                player.getInventory().setItemInMainHand(held);
            }
        }
        plugin.msg().send(player, "&a已放置 &e" + MachineManager.kindName(kind) + " &a机台（编号 " + name + "）。");
    }

    /**
     * 区块加载时把机器实体补回来。
     *
     * <p>展示实体是 non-persistent 的：区块卸载就随实体一起丢掉。等玩家再走过来，
     * 右键根本打不到实体，也就没机会触发重建 —— 机器会像「消失」一样再也点不开。
     * 这里在区块加载的那一刻检查一次，代价是几十次坐标比较。</p>
     */
    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        // 先纯坐标筛一遍：绝大多数区块跟机器无关，不该为它们排任务
        if (!plugin.machines().hasMachineAtChunk(event.getWorld(),
                event.getChunk().getX(), event.getChunk().getZ())) {
            return;
        }
        final org.bukkit.World world = event.getWorld();
        final int cx = event.getChunk().getX();
        final int cz = event.getChunk().getZ();
        // 区块刚加载完时地形可能还在铺，延一 tick 再补实体更稳
        org.bukkit.Location chunkAt = new org.bukkit.Location(world, (cx << 4) + 8, 0, (cz << 4) + 8);
        Sched.runAt(plugin, chunkAt, () -> plugin.machines().ensureAtChunk(world, cx, cz));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        // 主手副手各触发一次，只认主手
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Machine machine = plugin.machines().machineOf(event.getRightClicked());
        if (machine == null) {
            return;
        }
        event.setCancelled(true);

        Player player = event.getPlayer();
        Runnable open = () -> {
        if (!player.hasPermission("minevegascasino.use")) {
            plugin.msg().send(player, "&c你没有使用游艺中心机器的权限。");
            return;
        }
        // 判定框给得再贴，实体交互距离本身还有 3 米，隔着好几格照样点得到 ——
        // 这里再压一道「必须走近」：太远就只提示一句，不开界面（不扣钱、不占机器）
        if (plugin.machines().tooFarToUse(player, machine)) {
            player.sendActionBar(LegacyComponentSerializer.legacyAmpersand()
                    .deserialize("&7离机器太远了，走近一点再点"));
            return;
        }
        // 连点右键只算第一次：重拼整屏界面比点一下贵两个数量级
        long now = System.currentTimeMillis();
        Long last = lastOpen.put(player.getUniqueId(), now);
        if (last != null && now - last < OPEN_COOLDOWN_MS) {
            return;
        }

        // 右键只开界面：下注与开玩都在界面里做，避免手滑点一下就扣钱
        switch (machine.kind) {
            case WHEEL -> WheelGui.openPanel(plugin, player, machine);
            case DERBY -> DerbyGui.open(plugin, player, machine);
            case PLINKO -> PlinkoGui.open(plugin, player, machine);
            case ROULETTE -> RouletteGui.open(plugin, player, machine);
            case BLACKJACK -> {
                BlackjackTask task = plugin.blackjackTask(machine);
                if (task == null) {
                    BlackjackGui.open(plugin, player, machine);
                } else if (task.playerId().equals(player.getUniqueId())) {
                    // 牌还在桌上，右键就是重新打开行动界面
                    BlackjackGui.openTurn(plugin, player, task);
                } else {
                    plugin.msg().send(player, "&e这张桌子有人在玩，等他这一局打完。");
                }
            }
            case POKER -> {
                PokerRound round = plugin.roundTask(machine);
                if (round != null) {
                    // 多人局进行中：本局的人随时能看自己的牌，其他人看热闹
                    if (!round.has(player.getUniqueId())) {
                        plugin.msg().send(player, "&e这张桌子正在多人对局，等他们打完再坐。");
                    } else if (round.over()) {
                        plugin.msg().send(player, "&7这一把已经结算完，等桌面清台。");
                    } else if (!round.dealt()) {
                        plugin.msg().send(player, "&7还在发牌，稍等一下。");
                    } else {
                        PokerRound.openTurn(plugin, player, round,
                                round.seatOf(player.getUniqueId()));
                        if (!round.canAct(player.getUniqueId())) {
                            plugin.msg().send(player, "&7现在还没轮到你，先看牌。");
                        }
                    }
                    return;
                }
                PokerTask task = plugin.pokerTask(machine);
                if (task == null) {
                    PokerLobby.open(plugin, player, machine);
                } else if (task.playerId().equals(player.getUniqueId())) {
                    // 牌还在桌上：决策阶段就重开决策界面，其余阶段让他看牌
                    if (task.canCall() || task.canFold()) {
                        PokerGui.openTurn(plugin, player, task);
                    } else {
                        plugin.msg().send(player, "&7这局还在发牌/摊牌，等结果出来。");
                    }
                } else {
                    plugin.msg().send(player, "&e这张桌子有人在玩，等他这一局打完。");
                }
            }
            default -> SlotGui.openPanel(plugin, player, machine);
        }
        };
        if (Sched.folia() && !org.bukkit.Bukkit.isOwnedByCurrentRegion(player)) {
            Sched.player(plugin, player, open);
        } else {
            open.run();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        // 无参 getHolder() 对木桶/箱子/潜影盒会把整个方块实体重新快照（物品全量 NBT 反序列化 +
        // 再序列化），满箱时主线程停 0.6~1 秒，且每个监听器各付一次。getHolder(false) 只要 holder
        // 不做快照，对真实容器返回的仍不是我们的 GUI.Holder，instanceof 判定结果与原来一致。
        InventoryHolder holder = top.getHolder(false);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (holder instanceof OddsGui.Holder gui) {
            OddsGui.click(plugin, player, event, top, gui);
        } else if (holder instanceof SlotGui.Holder gui) {
            clickSlot(plugin, player, event, top, gui);
        } else if (holder instanceof WheelGui.Holder gui) {
            clickWheel(plugin, player, event, top, gui);
        } else if (holder instanceof DerbyGui.Holder gui) {
            clickDerby(plugin, player, event, top, gui);
        } else if (holder instanceof PlinkoGui.Holder gui) {
            clickPlinko(plugin, player, event, top, gui);
        } else if (holder instanceof RouletteGui.Holder gui) {
            clickRoulette(plugin, player, event, top, gui);
        } else if (holder instanceof BlackjackGui.Holder gui) {
            clickBlackjack(plugin, player, event, top, gui);
        } else if (holder instanceof PokerGui.Holder gui) {
            clickPoker(plugin, player, event, top, gui);
        } else if (holder instanceof PokerLobby.Holder gui) {
            PokerLobby.click(plugin, player, event, top, gui);
        } else if (holder instanceof PokerRound.Holder gui) {
            PokerRound.click(plugin, player, event, top, gui);
        } else if (holder instanceof RankGui.Holder gui) {
            clickRank(plugin, player, event, top, gui);
        } else if (holder instanceof PointsGui.Holder gui) {
            clickPoints(plugin, player, event, top, gui);
        } else if (holder instanceof ShopEdit.ListHolder gui) {
            ShopEdit.clickList(plugin, player, event, top, gui);
        } else if (holder instanceof ShopEdit.ItemHolder gui) {
            ShopEdit.clickItem(plugin, player, event, top, gui);
        }
    }

    /** 积分兑换界面：点商品就换，其余格子一律锁死。 */
    private void clickPoints(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                             Inventory top, PointsGui.Holder gui) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == 49) {
            player.closeInventory();
            return;
        }
        Shop.Item item = gui.slots.get(slot);
        if (item != null) {
            PointsGui.buy(plugin, player, item);
        }
    }

    private void clickSlot(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                           Inventory top, SlotGui.Holder gui) {
        // 自家界面一律锁死：既防物品被塞进按钮格，也防把按钮当物品拖走
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        SlotConfig cfg = plugin.cfg();

        if (gui.kind == SlotGui.Kind.PANEL) {
            if (slot == RankGui.ENTRY_SLOT) {
                nextTick(player, () -> RankGui.open(plugin, player, gui.machine));
                return;
            }
            if (slot == 0) {
                nextTick(player, () -> SlotGui.openPaytable(plugin, player, gui.machine));
                return;
            }
            if (slot == 8) {
                player.closeInventory();
                return;
            }
            if (slot == 22) {
                // 先开摇，真开起来了才关界面：钱不够 / 机器还在转时界面留着，能就地改注额
                if (plugin.startSpin(player, gui.machine)) {
                    player.closeInventory();
                }
                return;
            }
            int index = slot - WheelGui.betStart(cfg.tiers.size());
            List<Integer> tiers = cfg.tiers;
            if (index >= 0 && index < tiers.size() && index < 9) {
                plugin.setBet(player, tiers.get(index));
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.6f);
                nextTick(player, () -> SlotGui.openPanel(plugin, player, gui.machine));
            }
            return;
        }

        if (gui.kind == SlotGui.Kind.PAYTABLE) {
            if (slot == 40) {
                nextTick(player, () -> SlotGui.openPanel(plugin, player, gui.machine));
            } else if (slot == 44) {
                player.closeInventory();
            }
        }
    }

    private void clickWheel(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                            Inventory top, WheelGui.Holder gui) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        SlotConfig cfg = plugin.cfg();

        if (gui.kind == WheelGui.Kind.PANEL) {
            if (slot == RankGui.ENTRY_SLOT) {
                nextTick(player, () -> RankGui.open(plugin, player, gui.machine));
                return;
            }
            if (slot == 0) {
                nextTick(player, () -> WheelGui.openPaytable(plugin, player, gui.machine));
                return;
            }
            if (slot == 8) {
                player.closeInventory();
                return;
            }
            if (slot == 22) {
                if (plugin.startSpin(player, gui.machine)) {
                    player.closeInventory();
                }
                return;
            }
            int index = slot - WheelGui.betStart(cfg.tiers.size());
            List<Integer> tiers = cfg.tiers;
            if (index >= 0 && index < tiers.size() && index < 9) {
                plugin.setBet(player, tiers.get(index));
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.6f);
                nextTick(player, () -> WheelGui.openPanel(plugin, player, gui.machine));
            }
            return;
        }

        if (slot == 40) {
            nextTick(player, () -> WheelGui.openPanel(plugin, player, gui.machine));
        } else if (slot == 44) {
            player.closeInventory();
        }
    }

    private void clickDerby(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                            Inventory top, DerbyGui.Holder gui) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        SlotConfig cfg = plugin.cfg();

        if (slot == 0) {
            nextTick(player, () -> OddsGui.open(plugin, player, gui.machine.kind, gui.machine, false));
            return;
        }
        if (slot == RankGui.ENTRY_SLOT) {
            nextTick(player, () -> RankGui.open(plugin, player, gui.machine));
            return;
        }
        if (slot == 8) {
            player.closeInventory();
            return;
        }
        if (slot == DerbyGui.ACTION_SLOT) {
            if (plugin.startSpin(player, gui.machine)) {
                player.closeInventory();
            }
            return;
        }
        int index = slot - WheelGui.betStart(cfg.tiers.size());
        List<Integer> tiers = cfg.tiers;
        if (index >= 0 && index < tiers.size() && index < 9) {
            plugin.setBet(player, tiers.get(index));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.6f);
            nextTick(player, () -> DerbyGui.open(plugin, player, gui.machine));
            return;
        }
        int lane = slot - 18;
        if (lane >= 0 && lane < 4) {
            plugin.setLane(player, lane);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.3f);
            nextTick(player, () -> DerbyGui.open(plugin, player, gui.machine));
        }
    }

    private void clickPlinko(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                             Inventory top, PlinkoGui.Holder gui) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        SlotConfig cfg = plugin.cfg();

        if (slot == 0) {
            nextTick(player, () -> OddsGui.open(plugin, player, gui.machine.kind, gui.machine, false));
            return;
        }
        if (slot == RankGui.ENTRY_SLOT) {
            nextTick(player, () -> RankGui.open(plugin, player, gui.machine));
            return;
        }
        if (slot == 8) {
            player.closeInventory();
            return;
        }
        if (slot == WheelGui.ACTION_SLOT) {
            if (plugin.startSpin(player, gui.machine)) {
                player.closeInventory();
            }
            return;
        }
        int index = slot - WheelGui.betStart(cfg.tiers.size());
        List<Integer> tiers = cfg.tiers;
        if (index >= 0 && index < tiers.size() && index < 9) {
            plugin.setBet(player, tiers.get(index));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.6f);
            nextTick(player, () -> PlinkoGui.open(plugin, player, gui.machine));
        }
    }

    private void clickRoulette(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                               Inventory top, RouletteGui.Holder gui) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        SlotConfig cfg = plugin.cfg();

        if (slot == 0) {
            nextTick(player, () -> OddsGui.open(plugin, player, gui.machine.kind, gui.machine, false));
            return;
        }
        if (slot == RankGui.ENTRY_SLOT) {
            nextTick(player, () -> RankGui.open(plugin, player, gui.machine));
            return;
        }
        if (slot == 8) {
            player.closeInventory();
            return;
        }
        if (slot == WheelGui.ACTION_SLOT) {
            if (plugin.startSpin(player, gui.machine)) {
                player.closeInventory();
            }
            return;
        }
        int index = slot - WheelGui.betStart(cfg.tiers.size());
        List<Integer> tiers = cfg.tiers;
        if (index >= 0 && index < tiers.size() && index < 9) {
            plugin.setBet(player, tiers.get(index));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.6f);
            nextTick(player, () -> RouletteGui.open(plugin, player, gui.machine));
            return;
        }
        int color = slot - 18;
        if (color >= 0 && color < 3) {
            plugin.setColor(player, color);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
            nextTick(player, () -> RouletteGui.open(plugin, player, gui.machine));
        }
    }

    private void clickBlackjack(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                                Inventory top, BlackjackGui.Holder gui) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        BlackjackTask task = gui.task;

        if (task != null) {
            // 行动界面：认人
            if (!task.playerId().equals(player.getUniqueId())) {
                player.closeInventory();
                return;
            }
            switch (slot) {
                case 11 -> {
                    player.closeInventory();
                    task.hit();
                }
                case 13 -> {
                    player.closeInventory();
                    task.stand();
                }
                case 15 -> {
                    if (task.canDouble()) {
                        player.closeInventory();
                        task.doubleDown();
                    } else {
                        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.8f);
                    }
                }
                case 8 -> player.closeInventory();
                default -> {
                }
            }
            return;
        }

        SlotConfig cfg = plugin.cfg();
        if (slot == 0) {
            nextTick(player, () -> OddsGui.open(plugin, player, gui.machine.kind, gui.machine, false));
            return;
        }
        if (slot == RankGui.ENTRY_SLOT) {
            nextTick(player, () -> RankGui.open(plugin, player, gui.machine));
            return;
        }
        if (slot == 8) {
            player.closeInventory();
            return;
        }
        if (slot == 22) {
            if (plugin.startSpin(player, gui.machine)) {
                player.closeInventory();
            }
            return;
        }
        int index = slot - WheelGui.betStart(cfg.tiers.size());
        List<Integer> tiers = cfg.tiers;
        if (index >= 0 && index < tiers.size() && index < 9) {
            plugin.setBet(player, tiers.get(index));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.6f);
            nextTick(player, () -> BlackjackGui.open(plugin, player, gui.machine));
        }
    }

    private void clickPoker(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                            Inventory top, PokerGui.Holder gui) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        PokerTask task = gui.task;

        if (task != null) {
            // 决策界面：只认这把牌的主人
            if (!task.playerId().equals(player.getUniqueId())) {
                player.closeInventory();
                return;
            }
            switch (slot) {
                case 11 -> {
                    if (task.canCall()) {
                        player.closeInventory();
                        task.call();
                    } else {
                        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.8f);
                    }
                }
                case 13 -> {
                    if (task.canFold()) {
                        player.closeInventory();
                        task.fold();
                    }
                }
                case 8 -> player.closeInventory();
                default -> {
                }
            }
            return;
        }

        SlotConfig cfg = plugin.cfg();
        if (slot == 0 || slot == 26) {
            nextTick(player, () -> OddsGui.open(plugin, player, gui.machine.kind, gui.machine, true));
            return;
        }
        if (slot == RankGui.ENTRY_SLOT) {
            nextTick(player, () -> RankGui.open(plugin, player, gui.machine));
            return;
        }
        if (slot == 8) {
            player.closeInventory();
            return;
        }
        if (slot == 22) {
            // 先开局，真开起来了才关界面：余额不够时留在原地能改底注
            if (plugin.startSpin(player, gui.machine)) {
                player.closeInventory();
            }
            return;
        }
        int index = slot - WheelGui.betStart(cfg.tiers.size());
        List<Integer> tiers = cfg.tiers;
        if (index >= 0 && index < tiers.size() && index < 9) {
            plugin.setBet(player, tiers.get(index));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.6f);
            nextTick(player, () -> PokerGui.open(plugin, player, gui.machine));
        }
    }

    private void clickRank(MineKUCasinoPlugin plugin, Player player, InventoryClickEvent event,
                           Inventory top, RankGui.Holder gui) {        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot == 40) {
            nextTick(player, () -> RankGui.backTo(plugin, player, gui.machine));
        } else if (slot == 44) {
            player.closeInventory();
        }
    }

    /**
     * 在点击事件里直接换界面容易让客户端报「ignoring click」，隔一 tick 再开。
     *
     * <p>换界面必须落在玩家自己的线程上：Folia 下开背包跨线程直接抛异常。</p>
     */
    private void nextTick(Player player, Runnable action) {
        Sched.player(plugin, player, action);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        // 无参 getHolder() 对木桶/箱子/潜影盒会把整个方块实体重新快照（物品全量 NBT 反序列化 +
        // 再序列化），满箱时主线程停 0.6~1 秒，且每个监听器各付一次。getHolder(false) 只要 holder
        // 不做快照，对真实容器返回的仍不是我们的 GUI.Holder，instanceof 判定结果与原来一致。
        InventoryHolder holder = top.getHolder(false);
        if (holder instanceof SlotGui.Holder || holder instanceof WheelGui.Holder
                || holder instanceof DerbyGui.Holder || holder instanceof PlinkoGui.Holder
                || holder instanceof RouletteGui.Holder
                || holder instanceof BlackjackGui.Holder
                || holder instanceof PokerGui.Holder
                || holder instanceof PokerLobby.Holder
                || holder instanceof PokerRound.Holder
                || holder instanceof OddsGui.Holder
                || holder instanceof RankGui.Holder
                || holder instanceof PointsGui.Holder
                || holder instanceof ShopEdit.ListHolder
                || holder instanceof ShopEdit.ItemHolder) {
            event.setCancelled(true);
        }
    }

    /** 展示实体和判定框都不参与战斗，避免误伤 / 被爆炸波及后机器散架。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityDamage(EntityDamageEvent event) {
        Entity entity = event.getEntity();
        if (plugin.machines().isOurEntity(entity)) {
            event.setCancelled(true);
        }
    }
}
