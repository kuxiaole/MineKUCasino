package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 「在聊天框里输一个参数」的小工具。
 *
 * <p>改价格、改名字这类操作没法在箱子里打字，与其塞一堆告示牌，不如让管理员直接
 * 在聊天框里敲一行：点按钮 → 敲内容 → 回车，界面自动跳回去。</p>
 *
 * <p>只接管登记过的那一次发言，取消事件后不会把内容广播出去；超时、退服、
 * 输入「取消」都会清掉待办。</p>
 */
public final class ChatInput implements Listener {

    private static final long TIMEOUT_MS = 120_000L;

    private static final class Pending {
        final Consumer<String> action;
        final long expire;

        Pending(Consumer<String> action, long expire) {
            this.action = action;
            this.expire = expire;
        }
    }

    private final MineKUCasinoPlugin plugin;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    public ChatInput(MineKUCasinoPlugin plugin) {
        this.plugin = plugin;
    }

    /** 让这个玩家下一次发言被当作参数收走。 */
    public void ask(Player player, String prompt, Consumer<String> action) {
        if (player == null || action == null) {
            return;
        }
        pending.put(player.getUniqueId(), new Pending(action, System.currentTimeMillis() + TIMEOUT_MS));
        plugin.msg().send(player, prompt);
        plugin.msg().send(player, "&8直接打在聊天框里，输入 &f取消 &8放弃（两分钟内有效）");
    }

    public boolean cancel(Player player) {
        return player != null && pending.remove(player.getUniqueId()) != null;
    }

    public boolean waiting(Player player) {
        return player != null && pending.containsKey(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent event) {
        handle(event.getPlayer(), event.getMessage(), () -> event.setCancelled(true));
    }

    /**
     * Paper 的新聊天事件。
     *
     * <p>两个事件都会触发，谁先到谁收走（{@link #pending} 是原子弹出），另一个就什么都不做。
     * 只挂老事件的话，哪天服务端不再派发它，编辑器就会「点了按钮没反应」。</p>
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onAsyncChat(io.papermc.paper.event.player.AsyncChatEvent event) {
        String text = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                .plainText().serialize(event.message());
        handle(event.getPlayer(), text, () -> event.setCancelled(true));
    }

    private void handle(Player player, String message, Runnable cancel) {
        Pending p = pending.remove(player.getUniqueId());
        if (p == null) {
            return;
        }
        cancel.run();
        String text = message == null ? "" : message.trim();

        if (System.currentTimeMillis() > p.expire) {
            plugin.msg().send(player, "&c等太久了，这次输入作废，重新点一下按钮。");
            return;
        }
        if (text.isEmpty()) {
            plugin.msg().send(player, "&c内容不能是空的，重新点一下按钮。");
            return;
        }
        if (text.equalsIgnoreCase("取消") || text.equalsIgnoreCase("cancel") || text.equalsIgnoreCase("q")) {
            plugin.msg().send(player, "&7已取消。");
            return;
        }
        // 聊天事件线程不固定：改商店 / 开界面都得回到玩家自己的线程
        Sched.player(plugin, player, () -> {
            try {
                p.action.accept(text);
            } catch (RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "[商店编辑] 处理输入失败：" + text, e);
                plugin.msg().send(player, "&c这次改动没成功，看控制台日志。");
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pending.remove(event.getPlayer().getUniqueId());
    }
}
