package com.minevegascasino.plugin;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.io.File;
import java.time.LocalDate;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * /slot 命令树。
 *
 * <p>层级与下标严格配对：{@code args[0]=bet} 用 {@code args[1]}（门槛 length&gt;=2），
 * {@code args[0]=admin create} 用 {@code args[2]}（门槛 length&gt;=3）。
 * 改层级时这三处（onCommand / 帮助文案 / onTabComplete）必须一起改。</p>
 */
public final class CmdSlot implements CommandExecutor, TabCompleter {

    private final MineKUCasinoPlugin plugin;

    public CmdSlot(MineKUCasinoPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            help(sender, args);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "help", "h", "tutorial", "教程" -> {
                help(sender, args);
                return true;
            }
            case "bet" -> {
                if (!(sender instanceof Player player)) {
                    plugin.msg().send(sender, "&c这个命令只能玩家用。");
                    return true;
                }
                if (args.length < 2) {
                    plugin.msg().send(sender, "&e用法：&7/slot bet <KU币>");
                    return true;
                }
                int amount;
                try {
                    amount = Integer.parseInt(args[1]);
                } catch (NumberFormatException e) {
                    plugin.msg().send(sender, "&c投入额必须是整数。");
                    return true;
                }
                if (!plugin.cfg().tiers.contains(amount)) {
                    plugin.msg().send(sender, "&c投入额只能是 " + plugin.cfg().tiers + " 其中之一。");
                    return true;
                }
                plugin.setBet(player, amount);
                plugin.msg().send(sender, "&a投入额已设为 &e" + amount + " &aKU币。");
                return true;
            }
            case "limit", "额度", "限额" -> {
                dailyLimit(sender);
                return true;
            }
            case "odds", "rules", "概率", "公示" -> {
                odds(sender, args, 1);
                return true;
            }
            case "admin" -> {
                return admin(sender, args);
            }
            case "titles", "title", "称号" -> {
                titles(sender);
                return true;
            }
            case "rate", "rtp", "回报率" -> {
                rate(sender);
                return true;
            }
            case "stats", "stat", "总账", "盈亏", "profit" -> {
                stats(sender, args);
                return true;
            }
            case "points", "积分", "shop", "商店", "兑换" -> {
                return pointsCmd(sender, args);
            }
            default -> {
                help(sender, args);
                return true;
            }
        }
    }

    // ------------------------------------------------------------------ 积分

    private void titles(CommandSender sender) {
        PlayerTitleBridge bridge = plugin.titles();
        if (bridge == null) {
            plugin.msg().send(sender, "&c称号联动尚未启动。");
            return;
        }
        UUID id = sender instanceof Player player ? player.getUniqueId() : null;
        PlayerTitleBridge.Status status = bridge.status(id);
        plugin.msg().send(sender, "&6称号联动：" + (!status.available() ? "&c未检测到 PlayerTitle，请检查启动日志并重启服务器"
                : !status.enabled() ? "&e配置已关闭（titles.enabled）"
                : status.ready() ? "&a已就绪" : "&e初始化中 / 等待重试"));
        plugin.msg().raw(sender, " &7历史统计：" + (status.ledgerReady() ? "&a已恢复" : "&e尚未恢复")
                + " &7· 游艺之星 ID：&f" + status.godId() + " &7· 历练者 ID：&f" + status.gamblerId());
        if (id != null) {
            if (status.ledgerReady()) {
                plugin.msg().raw(sender, " &7你的全玩法累计净收益：" + money(status.net()) + " &7KU币");
                plugin.msg().raw(sender, " &7游艺之星：" + (status.godAwarded() ? "&a当前持有" : "&e当前未持有")
                        + " &7（净赚至少 " + MachineManager.fmt(plugin.cfg().titleGodThreshold) + " KU币）");
                plugin.msg().raw(sender, " &7历练者：" + (status.gamblerAwarded() ? "&a当前持有" : "&e当前未持有")
                        + " &7（净亏至少 " + MachineManager.fmt(plugin.cfg().titleGamblerLossThreshold) + " KU币）");
            } else {
                plugin.msg().raw(sender, " &e历史统计尚未恢复，当前无法准确判断称号进度。");
            }
        }
        if (!status.error().isBlank()) {
            if (sender.hasPermission("minevegascasino.admin")) {
                plugin.msg().raw(sender, " &c最近错误：" + status.error());
            } else {
                plugin.msg().raw(sender, " &c称号联动发生错误，请联系管理员检查日志。");
            }
        }
        plugin.msg().raw(sender, " &7每局结算自动更新：达标授予，不达标收回；使用 &e/plt open &7佩戴。");
        if (sender.hasPermission("minevegascasino.admin")) {
            plugin.msg().raw(sender, " &7立即重试：&e/slot admin titles retry &7（不会清空玩家数据）");
        }
    }

    private void dailyLimit(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            plugin.msg().send(sender, "&c每日投入额度请玩家在游戏内查询：&e/slot limit");
            return;
        }
        LocalDate today = LocalDate.now();
        long limit = plugin.cfg().dailySpendLimit;
        long used = plugin.dailyLimit().spent(player.getUniqueId(), today);
        long remaining = Math.max(0L, limit - Math.min(limit, used));
        plugin.msg().raw(sender, "&6&l今日投入额度 &8· &f" + today);
        plugin.msg().raw(sender, " &7已投入：&e" + MachineManager.fmt(used) + " / "
                + MachineManager.fmt(limit) + " KU币");
        plugin.msg().raw(sender, " &7剩余额度：&a" + MachineManager.fmt(remaining) + " KU币");
        plugin.msg().raw(sender, " &8按服务器日期每日 00:00 重置；按各玩法累计投入计算，奖励返还不恢复额度。");
    }

    /**
     * 积分命令。
     *
     * <ul>
     *   <li>{@code /slot points} —— 看自己余额并打开兑换界面</li>
     *   <li>{@code /slot points look <玩家>} —— 管理员查某人</li>
     *   <li>{@code /slot points give|take|set <玩家> <数量>} —— 管理员发/扣/设</li>
     * </ul>
     */
    private boolean pointsCmd(CommandSender sender, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        Points pts = plugin.points();

        if (sub.equals("edit") || sub.equals("editor") || sub.equals("编辑") || sub.equals("管理")) {
            if (!sender.hasPermission("minevegascasino.admin")) {
                plugin.msg().send(sender, "&c只有管理员能编辑商店。");
                return true;
            }
            if (!(sender instanceof Player player)) {
                plugin.msg().send(sender, "&c编辑商店要在游戏里开界面。");
                return true;
            }
            ShopEdit.openList(plugin, player);
            return true;
        }

        if (sub.isEmpty() || sub.equals("me") || sub.equals("我")) {
            if (!(sender instanceof Player player)) {
                plugin.msg().send(sender, "&c这个命令要在游戏里用；查别人用 &e/slot points look <玩家>&c。");
                return true;
            }
            plugin.msg().send(player, "&7你的积分：&e" + Points.fmt(pts.get(player.getUniqueId()))
                    + "&7，累计消费 &f" + Points.fmt(pts.spentOf(player.getUniqueId()))
                    + " &7KU币。");
            PointsGui.open(plugin, player);
            return true;
        }

        if (sub.equals("look") || sub.equals("check") || sub.equals("查")) {
            if (!sender.hasPermission("minevegascasino.admin")) {
                plugin.msg().send(sender, "&c只有管理员能查别人的积分。");
                return true;
            }
            if (args.length < 3) {
                plugin.msg().send(sender, "&e用法：&7/slot points look <玩家>");
                return true;
            }
            UUID id = resolvePlayer(args[2]);
            if (id == null) {
                plugin.msg().send(sender, "&c找不到玩家 &e" + args[2] + "&c（没在服务器登录过）。");
                return true;
            }
            plugin.msg().send(sender, "&f" + args[2] + " &7的积分：&e" + Points.fmt(pts.get(id))
                    + " &8| &7累计消费 &f" + Points.fmt(pts.spentOf(id))
                    + " &8| &7已兑换 &f" + Points.fmt(pts.redeemedOf(id)));
            return true;
        }

        if (!sender.hasPermission("minevegascasino.admin")) {
            plugin.msg().send(sender, "&c只有管理员能改积分。");
            return true;
        }
        if (args.length < 4) {
            plugin.msg().send(sender, "&e用法：&7/slot points give|take|set <玩家> <数量>");
            return true;
        }
        long amount;
        try {
            amount = Long.parseLong(args[3]);
        } catch (NumberFormatException e) {
            plugin.msg().send(sender, "&c数量必须是整数。");
            return true;
        }
        if (amount < 0) {
            plugin.msg().send(sender, "&c数量不能是负数。");
            return true;
        }
        UUID id = resolvePlayer(args[2]);
        if (id == null) {
            plugin.msg().send(sender, "&c找不到玩家 &e" + args[2] + "&c（没在服务器登录过）。");
            return true;
        }
        String name = pts.nameOf(id).isEmpty() ? args[2] : pts.nameOf(id);
        switch (sub) {
            case "give", "add", "给" -> {
                long now = pts.give(id, name, amount);
                plugin.msg().send(sender, "&a已给 &f" + name + " &e" + Points.fmt(amount)
                        + " &a积分，现在有 &e" + Points.fmt(now) + "&a。");
            }
            case "take", "remove", "扣" -> {
                long cut = pts.take(id, amount);
                plugin.msg().send(sender, "&a已从 &f" + name + " &a扣掉 &e" + Points.fmt(cut)
                        + " &a积分，现在有 &e" + Points.fmt(pts.get(id)) + "&a。");
            }
            case "set", "设" -> {
                long old = pts.set(id, name, amount);
                plugin.msg().send(sender, "&a已把 &f" + name + " &a的积分从 &e" + Points.fmt(old)
                        + " &a改成 &e" + Points.fmt(pts.get(id)) + "&a。");
            }
            default -> plugin.msg().send(sender, "&e用法：&7/slot points give|take|set <玩家> <数量>");
        }
        return true;
    }

    /** 先查积分表里的名字，查不到再问服务器（可能联网查正版档案，管理员命令里偶尔用可以接受）。 */
    private UUID resolvePlayer(String name) {
        UUID byName = plugin.points().findByName(name);
        if (byName != null) {
            return byName;
        }
        org.bukkit.OfflinePlayer op = Bukkit.getOfflinePlayer(name);
        return op.hasPlayedBefore() || op.isOnline() ? op.getUniqueId() : null;
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("minevegascasino.admin")) {
            plugin.msg().send(sender, "&c你没有管理权限。");
            return true;
        }
        // reload 必须排在 ready() 检查之前：配置坏了的时候 ready() 是 false，
        // 若先挡一道，就会出现「提示你去敲 reload，reload 却永远走不到」的死循环。
        if (args.length >= 2 && args[1].equalsIgnoreCase("reload")) {
            reload(sender);
            return true;
        }
        if (args.length >= 2 && List.of("titles", "title", "称号").contains(args[1].toLowerCase(Locale.ROOT))) {
            if (args.length == 3 && args[2].equalsIgnoreCase("retry")) {
                boolean requested = plugin.titles() != null && plugin.titles().retry();
                plugin.msg().send(sender, requested ? "&a已提交称号重试，请稍后用 /slot titles 查看结果。"
                        : "&e称号联动未启用或任务正在处理，请用 /slot titles 查看状态。");
            } else if (args.length == 2) {
                titles(sender);
            } else {
                plugin.msg().send(sender, "&e用法：&7/slot admin titles [retry]");
            }
            return true;
        }
        if (!plugin.cfg().ready()) {
            plugin.msg().send(sender, "&c配置当前不可用（先看控制台日志），修好 config.yml 再 /slot admin reload。");
            return true;
        }
        if (args.length < 2) {
            adminHelp(sender);
            return true;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "create" -> {
                if (!(sender instanceof Player player)) {
                    plugin.msg().send(sender, "&c建机器只能玩家用（要取你的位置和朝向）。");
                    return true;
                }
                if (args.length < 3) {
                    plugin.msg().send(sender, "&e用法：&7/slot admin create <名称> [slot|wheel|derby|plinko|roulette|blackjack|poker]");
                    return true;
                }
                Machine.Kind kind = Machine.Kind.SLOT;
                if (args.length >= 4) {
                    String raw = args[3].toLowerCase(Locale.ROOT);
                    if (raw.equals("wheel") || raw.equals("轮盘") || raw.equals("幸运转盘") || raw.equals("fortune")) {
                        kind = Machine.Kind.WHEEL;
                    } else if (raw.equals("derby") || raw.equals("鸭子") || raw.equals("duck")) {
                        kind = Machine.Kind.DERBY;
                    } else if (raw.equals("plinko") || raw.equals("弹珠") || raw.equals("弹珠机")) {
                        kind = Machine.Kind.PLINKO;
                    } else if (raw.equals("roulette") || raw.equals("色彩转盘") || raw.equals("轮盘桌") || raw.equals("赌桌")) {
                        kind = Machine.Kind.ROULETTE;
                    } else if (raw.equals("blackjack") || raw.equals("21点") || raw.equals("21") || raw.equals("二十一点")) {
                        kind = Machine.Kind.BLACKJACK;
                    } else if (raw.equals("poker") || raw.equals("pokerholdem") || raw.equals("扑克对战") || raw.equals("扑克") || raw.equals("德州")) {
                        kind = Machine.Kind.POKER;
                    } else if (!raw.equals("slot") && !raw.equals("转轴机") && !raw.equals("老虎机")) {
                        plugin.msg().send(sender, "&c类型只能是 &eslot&c、&ewheel&c、&ederby&c、&eplinko&c、&eroulette&c、&eblackjack&c、&epoker&c。");
                        return true;
                    }
                }
                create(sender, player, args[2], kind);
            }
            case "remove" -> {
                if (args.length < 3) {
                    plugin.msg().send(sender, "&e用法：&7/slot admin remove <名称>");
                    return true;
                }
                if (plugin.machines().remove(args[2])) {
                    plugin.msg().send(sender, "&a已删除转轴机 &e" + args[2] + " &a（展示实体已清掉）。");
                } else {
                    plugin.msg().send(sender, "&c没有叫 &e" + args[2] + " &c的机器。");
                }
            }
            case "list" -> list(sender);
            case "odds" -> odds(sender, args, 2);
            case "ledger", "流水", "账本" -> ledger(sender, args);
            case "rank", "ranking", "榜", "排行" -> rankPurge(sender, args);
            case "entities", "ent", "实体" -> entities(sender, args);
            case "doctor", "diag", "体检" -> doctor(sender);
            case "debug", "调试" -> debug(sender, args);
            case "shop", "store", "兑换", "商店" -> {
                if (!(sender instanceof Player player)) {
                    plugin.msg().send(sender, "&c编辑商店要在游戏里开界面。");
                    return true;
                }
                ShopEdit.openList(plugin, player);
            }
            case "reload" -> reload(sender);
            default -> adminHelp(sender);
        }
        return true;
    }

    private void create(CommandSender sender, Player player, String name, Machine.Kind kind) {
        if (plugin.machines().get(name) != null) {
            plugin.msg().send(sender, "&c已经有一台叫 &e" + name + " &c的机器。");
            return;
        }
        if (!name.matches("[A-Za-z0-9_\\-\\u4e00-\\u9fa5]{1,24}")) {
            plugin.msg().send(sender, "&c名称只能用字母、数字、下划线、短横线或中文，最多 24 字。");
            return;
        }
        Location loc = player.getLocation().clone();
        World world = loc.getWorld();
        // 玩家仰头/低头看时水平分量会是零向量，退回按 yaw 取水平朝向
        org.bukkit.util.Vector dir = loc.getDirection().setY(0);
        if (dir.lengthSquared() < 1.0e-6) {
            dir = new Location(world, 0, 0, 0, loc.getYaw(), 0f).getDirection().setY(0);
        }
        dir.normalize();
        Location target = loc.clone().add(dir.multiply(1.2));
        Block block = world.getBlockAt(target.getBlockX(), target.getBlockY(), target.getBlockZ());
        if (block.getType().isSolid()) {
            plugin.msg().send(sender, "&c这个位置（" + block.getX() + "," + block.getY() + "," + block.getZ()
                    + "）是实心方块，机器会嵌进去。退一步再建。");
            return;
        }
        // 机身正面朝玩家：朝向取玩家朝向 +180°
        float yaw = (loc.getYaw() + 180f) % 360f;
        Location at = new Location(world, target.getBlockX(), target.getBlockY(), target.getBlockZ());
        Machine m = plugin.machines().create(kind, name, at, yaw);
        if (m == null) {
            Machine busy = plugin.machines().at(at);
            plugin.msg().send(sender, busy != null
                    ? "&c这个位置已经有 &e" + busy.name + " &c了。先 &7/slot admin remove " + busy.name
                      + " &c再放新的，别两套叠在一起。"
                    : "&c建失败了，看控制台日志。刚才那一套已经回滚，可以直接重试。");
            return;
        }
        String kindName = MachineManager.kindName(kind);
        String title = kindName.equals(m.name) ? "&e" + m.name : "&e" + kindName + " &e" + m.name;
        plugin.msg().send(sender, "&a已建好" + title + " &a："
                + world.getName() + " " + m.bx + "," + m.by + "," + m.bz);
        plugin.msg().send(sender, "&7占地 &f" + m.kind.columns() + "x" + m.kind.rows()
                + " &7格，锚点格是这一格；右键它打开界面。");
    }

    /**
     * 流水维护：把某几台机器的记录从 {@code ledger/*.csv} 里真删掉。
     *
     * <p>只在「机器已经拆了、这部分账也已经单独清算过」时用 —— 删完 /slot stats 里就再也算不出它，
     * 想找回来只能靠事先备份的文件。删之前先自己留一份。</p>
     */
    private void ledger(CommandSender sender, String[] args) {
        if (args.length < 4 || !args[2].equalsIgnoreCase("purge")) {
            plugin.msg().send(sender, "&e用法：&7/slot admin ledger purge <机器名> [机器名...]");
            plugin.msg().send(sender, "&7把这几台机器的记录从流水文件里真删掉，删了就找不回来");
            return;
        }
        List<String> names = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            names.add(args[i]);
        }
        long t0 = System.currentTimeMillis();
        int n = plugin.ledger().purgeMachines(names);
        long ms = System.currentTimeMillis() - t0;
        if (n > 0) {
            plugin.getLogger().info("[流水] " + sender.getName() + " 删除了机器 "
                    + String.join("、", names) + " 的 " + n + " 行流水");
            plugin.msg().send(sender, "&a已从流水里删掉 &e" + n + " &a行（&f"
                    + String.join("、", names) + "&a），耗时 " + ms + "ms，已落盘。");
            plugin.msg().send(sender, "&7下次写新记录会自动重新打开文件，不会丢账。");
        } else {
            plugin.msg().send(sender, "&c流水里没找到这些机器的记录（名字得跟机器名完全一致）。");
        }
    }

    /**
     * 清掉一台已删机器残留的排行榜。
     *
     * <p>/slot admin remove 只删 machines.yml，ranking.yml 里那段累计投入还在。
     * 重建同名新桌时牌子会照旧显示历史数据，所以拆桌后想连榜一起清就敲这个。</p>
     */
    private void rankPurge(CommandSender sender, String[] args) {
        if (args.length < 3) {
            plugin.msg().send(sender, "&e用法：&7/slot admin rank <机器名> &8- 删掉这台机器残留的排行榜");
            plugin.msg().send(sender, "&7想先看有哪些：&f/slot admin rank list");
            return;
        }
        if (args[2].equalsIgnoreCase("list")) {
            java.util.Set<String> names = plugin.rank().machineNames();
            plugin.msg().send(sender, "&7榜里有 &e" + names.size() + " &7台机器：&f" + String.join("、", names));
            return;
        }
        int n = plugin.rank().purge(args[2]);
        if (n > 0) {
            plugin.msg().send(sender, "&a已删掉机器 &e" + args[2] + " &a的排行榜，共 &e" + n + " &a人，已落盘。");
        } else {
            plugin.msg().send(sender, "&c榜里没有 &e" + args[2] + " &c（名字得跟当初建机器时一致）。");
        }
    }

    /**
     * 实体体检：每台机器「应有 / 实际」摆了多少个展示实体。
     *
     * <p>实际比应有多的部分就是叠出来的幽灵实体 —— 它们不在插件账上，但照样占客户端的渲染量。
     * 加 {@code fix} 一次清掉，也可以用 {@code /slot admin entities} 先只看数字。</p>
     */
    private void entities(CommandSender sender, String[] args) {
        boolean fix = args.length >= 3
                && (args[2].equalsIgnoreCase("fix") || args[2].equals("清理") || args[2].equals("清"));
        // 读实体列表只能在机器所在的区域线程上做（Folia），所以体检走回调，
        // 结果再回到发送者自己的线程一条条发出去
        plugin.machines().audit(rows -> backToMain(sender, () -> showEntities(sender, fix, rows)));
    }

    /** 把体检结果发给发送者；{@code fix} 时再排一轮清场 + 补齐。 */
    private void showEntities(CommandSender sender, boolean fix,
                              List<MachineManager.Health> rows) {
        if (rows.isEmpty()) {
            plugin.msg().send(sender, "&7还没有任何转轴机。");
            return;
        }
        int want = 0;
        int have = 0;
        plugin.msg().raw(sender, "&8&m────────&r &6&l实体体检 &8&m────────");
        for (MachineManager.Health h : rows) {
            // 只统计区块已加载的机器：没加载就查不到实体，把它的 expected 算进来
            // 会让 want 虚高，多余的实体永远判不出来（和 doctor 保持同一口径）
            if (h.actual() < 0) {
                plugin.msg().raw(sender, " &e" + h.name() + " &8| &7应有 &f" + h.expected()
                        + " &8实际 &7- &8区块没加载，跳过");
                continue;
            }
            want += h.expected();
            have += h.actual();
            String tail = h.extra() > 0 ? " &c多 " + h.extra() : " &a正常";
            plugin.msg().raw(sender, " &e" + h.name() + " &8| &7应有 &f" + h.expected()
                    + " &8实际 &f" + h.actual() + tail);
        }
        plugin.msg().raw(sender, " &8合计 &7应有 &f" + want + " &8实际 &f" + have
                + (have > want ? " &c多 " + (have - want) : " &a对得上"));
        if (!fix) {
            if (have > want) {
                plugin.msg().send(sender, "&e有多余实体：&7/slot admin entities fix &e一键清掉");
            }
            return;
        }
        // 清场 + 补齐也都要在机器各自的区域线程上做：先逐台清账外实体，再逐台补齐缺件，
        // 两步都跑完才回话（中间别发消息，Folia 下回调线程不固定）
        plugin.machines().purgeEach(removed -> plugin.machines().ensureAll(healed ->
                backToMain(sender, () -> {
                    plugin.msg().send(sender, "&a已清掉 &f" + removed + " &a个叠出来的实体"
                            + (healed > 0 ? "，补齐 &f" + healed + " &a台缺部件的机器" : "") + "。");
                    plugin.getLogger().info("[实体] " + sender.getName() + " 手动清理了 " + removed
                            + " 个多余实体，补齐 " + healed + " 台");
                })));
    }

    /**
     * 服务端体检：区分「服务端真的卡」和「服务端没事、卡在客户端渲染」。
     *
     * <p>玩家说卡，第一件事是量 TPS。TPS 正常而玩家掉帧，那就是客户端在画东西，
     * 再怎么优化插件 tick 都没用；这时候要看实体/模型数量。这个命令只在管理员手动敲时
     * 才遍历实体（几毫秒），不挂在任何定时任务上。</p>
     */
    private void doctor(CommandSender sender) {
        double[] tps = Bukkit.getTPS();
        // 体检要读每台机器周围的实体列表（Folia 只能在该机器所在区域线程上读），
        // 所以先排一轮体检，拿结果再回发送者线程输出
        plugin.machines().audit(rows -> backToMain(sender, () -> printDoctor(sender, tps, rows)));
    }

    /** doctor 的正文：数字已经全部拿齐，这里只负责发消息。 */
    private void printDoctor(CommandSender sender, double[] tps, List<MachineManager.Health> rows) {
        Runtime rt = Runtime.getRuntime();
        long mb = 1024L * 1024L;
        long used = (rt.totalMemory() - rt.freeMemory()) / mb;
        plugin.msg().raw(sender, "&8&m────────&r &6&l服务端体检 &8&m────────");
        plugin.msg().raw(sender, " &7TPS &f" + String.format(Locale.ROOT, "%.2f %.2f %.2f",
                tps[0], tps[1], tps[2])
                + " &8| &7内存 &f" + used + "/" + rt.maxMemory() / mb + " MB"
                + " &8| &7在线 &f" + plugin.onlinePlayerNames().size());

        int want = 0;
        int have = 0;
        int machines = 0;
        for (MachineManager.Health h : rows) {
            machines++;
            if (h.actual() >= 0) {
                want += h.expected();
                have += h.actual();
            }
        }
        plugin.msg().raw(sender, " &7本插件 &f机器 " + machines + " · 实体 &f" + have + "/" + want
                + (have > want ? " &c多 " + (have - want) : "")
                + " &8| &7对局中 &f" + plugin.running().size()
                + " &8| &7累计 建" + plugin.machines().spawnedTotal()
                + " 拆" + plugin.machines().despawnedTotal()
                + " 重建" + plugin.machines().rebuildTotal());

        if (Sched.folia()) {
            // Folia 没有「全服实体总表」这一层：每个区域只认自己手上的实体，
            // 跨区域遍历会被直接拦下，这里老实说跳过了，别拿 0 误导管理员
            plugin.msg().raw(sender, " &8（Folia 核心不提供全服实体统计，本段跳过）");
        } else {
            for (World w : Bukkit.getWorlds()) {
                int display = 0;
                int interaction = 0;
                int item = 0;
                int living = 0;
                int other = 0;
                for (Entity e : w.getEntities()) {
                    if (e instanceof Display) {
                        display++;
                    } else if (e instanceof Interaction) {
                        interaction++;
                    } else if (e instanceof Item) {
                        item++;
                    } else if (e instanceof LivingEntity) {
                        living++;
                    } else {
                        other++;
                    }
                }
                plugin.msg().raw(sender, " &7" + w.getName() + " &8: &f展示 " + display
                        + " &8/ &f判定 " + interaction + " &8/ &f生物 " + living
                        + " &8/ &f掉落物 " + item + " &8/ &f其他 " + other);
            }
        }

        // 每个在线玩家「客户端真要画几个展示实体」—— 以 64 格为界，正好是显示实体
        // 默认渲染距离的上限，跟 F3 里那个 E 值是同一个量级。数字大就是渲染量本身大。
        if (!Sched.folia()) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                int disp = 0;
                int inter = 0;
                try {
                    for (Entity e : p.getNearbyEntities(64, 64, 64)) {
                        if (e instanceof Display) {
                            disp++;
                        } else if (e instanceof Interaction) {
                            inter++;
                        }
                    }
                } catch (RuntimeException ignored) {
                    plugin.msg().raw(sender, " &7" + p.getName() + " 周围 64 格 &8: &7实体列表不可用，跳过");
                    continue;
                }
                plugin.msg().raw(sender, " &7" + p.getName() + " 周围 64 格 &8: &f展示 " + disp
                        + " &8/ &f判定 " + inter);
            }
        } else {
            plugin.msg().raw(sender, " &8（Folia 下跳过全服玩家周边实体统计，避免跨区域读取）");
        }

        // 按机器名数一遍世界上实际站着的实体，一眼看出是哪台在漏（总数只是个结果，
        // 定位要具体到机器：漏的那台通常远超它自己的应有值）
        Map<String, Integer> tags = plugin.machines().tagCounts();
        int taggedTotal = 0;
        for (int v : tags.values()) {
            taggedTotal += v;
        }
        StringBuilder leak = new StringBuilder();
        for (Machine m : plugin.machines().all()) {
            int actualTag = tags.getOrDefault(m.name, 0);
            int exp = MachineManager.expectedEntities(m);
            if (actualTag > exp) {
                leak.append(leak.length() == 0 ? "" : "&7, ")
                        .append("&c").append(m.name).append("&8 实际&f").append(actualTag)
                        .append("&8/&f").append(exp);
            }
        }
        if (Sched.folia()) {
            plugin.msg().raw(sender, " &8（Folia 不做跨区域标签扫描；上方的逐机体检结果为准）");
        } else {
            plugin.msg().raw(sender, " &7带标签实体合计 &f" + taggedTotal
                    + (leak.length() > 0 ? " &8| &7在漏： " + leak : " &a| 没有超额的机器"));
        }

        // 骑在区块边界上的机器，区块单独加载时会诱发「整台重建」，单独点出来
        StringBuilder span = new StringBuilder();
        for (Machine m : plugin.machines().all()) {
            int n = MachineManager.chunkSpan(m);
            if (n > 1) {
                span.append(span.length() == 0 ? "" : "&7, ").append("&e").append(m.name)
                        .append("&8(").append(n).append("块)");
            }
        }
        if (span.length() > 0) {
            plugin.msg().raw(sender, " &7跨区块的机器 &8: " + span
                    + " &8（区块单独加载时可能反复重建）");
        }

        if (tps[0] < 18.0) {
            plugin.msg().raw(sender, " &cTPS 偏低：服务端在卡。把这张截图发出来查 tick。");
        } else {
            plugin.msg().raw(sender, " &aTPS 正常：服务端没卡，掉帧来自客户端渲染量"
                    + "（实体数 / 模型面数 / 光影）。");
        }
    }

    /**
     * 调试：给某人挂一次「下一把在某台机器上必中」。
     *
     * <p>只在内存里挂着，只对该玩家、该机器、该机型生效一次；取用后自动删除，
     * 插件重载即全部清空。</p>
     */
    private void debug(CommandSender sender, String[] args) {
        if (args.length >= 3) {
            String head = args[2].toLowerCase(Locale.ROOT);
            if (head.equals("clear") || head.equals("清空")) {
                int n = plugin.debug().all().size();
                plugin.debug().clear();
                plugin.msg().send(sender, "&a已清空全部调试挂载（" + n + " 条）。");
                return;
            }
            if (head.equals("off") || head.equals("取消")) {
                if (args.length < 4) {
                    plugin.msg().send(sender, "&e用法：&7/slot admin debug off <玩家>");
                    return;
                }
                UUID id = resolvePlayer(args[3]);
                if (id == null) {
                    plugin.msg().send(sender, "&c找不到玩家 &e" + args[3] + "&c。");
                    return;
                }
                plugin.msg().send(sender, plugin.debug().remove(id)
                        ? "&a已取消 &f" + args[3] + " &a的调试。"
                        : "&7" + args[3] + " 身上没有挂着的调试。");
                return;
            }
        }
        if (args.length < 4 || args[2].equalsIgnoreCase("list") || args[2].equals("列表")) {
            List<Debug.Entry> all = plugin.debug().all();
            plugin.msg().raw(sender, "&8&m──────&r &6&l游艺中心调试 &8&m──────");
            if (all.isEmpty()) {
                plugin.msg().raw(sender, " &7当前没有挂着的调试。");
            } else {
                for (Debug.Entry e : all) {
                    plugin.msg().raw(sender, " &8· &f" + e.playerName + " &7@ &e" + e.machine
                            + " &8→ &f" + e.label);
                }
            }
            plugin.msg().raw(sender, " &e/slot admin debug <玩家> <机器> [max|编号]");
            plugin.msg().raw(sender, " &8  max 最高档 · hit 跟着参与走 · 数字指定档位");
            plugin.msg().raw(sender, " &7/slot admin debug off <玩家> &8· 取消某人");
            plugin.msg().raw(sender, " &7/slot admin debug clear &8· 全部清空");
            plugin.msg().raw(sender, " &8只生效一把，取用即删；插件重载会全部清空。");
            return;
        }

        UUID id = resolvePlayer(args[2]);
        if (id == null) {
            plugin.msg().send(sender, "&c找不到玩家 &e" + args[2] + "&c（没在服务器登录过）。");
            return;
        }
        Machine m = plugin.machines().get(args[3]);
        if (m == null) {
            plugin.msg().send(sender, "&c没有叫 &e" + args[3] + " &c的机器。");
            StringBuilder names = new StringBuilder();
            for (Machine other : plugin.machines().all()) {
                names.append(names.length() == 0 ? "" : "&7, ").append("&e").append(other.name);
            }
            if (names.length() > 0) {
                plugin.msg().raw(sender, " &7现有机器： " + names);
            }
            return;
        }
        String pname = plugin.points().nameOf(id);
        if (pname == null || pname.isEmpty()) {
            pname = args[2];
        }
        Debug.Entry e;
        try {
            e = Debug.make(id, pname, m, plugin.cfg(), args.length >= 5 ? args[4] : "max");
        } catch (IllegalArgumentException ex) {
            plugin.msg().send(sender, "&c" + ex.getMessage());
            return;
        }
        plugin.debug().put(e);
        plugin.msg().send(sender, "&a已挂好：&f" + pname + " &a下一把在 &e" + m.name
                + " &a必中 &f" + e.label + "&a。");
        plugin.msg().send(sender, "&7只生效一把，取用后自动删除；插件重载会全部清空。");
        plugin.getLogger().info("[调试] " + sender.getName() + " -> " + pname
                + " @" + m.name + " (" + m.kind + ") pick=" + e.pick);
    }

    private void list(CommandSender sender) {
        if (plugin.machines().all().isEmpty()) {
            plugin.msg().send(sender, "&7还没有任何转轴机。&e/slot admin create <名称> &7建一台。");
            return;
        }
        plugin.msg().raw(sender, "&8&m────────────&r &6&lMineKU Casino &8&m────────────");
        for (Machine m : plugin.machines().all()) {
            plugin.msg().raw(sender, " &e" + m.name + " &8| &f" + m.worldName + " "
                    + m.bx + "," + m.by + "," + m.bz
                    + " &8| &f" + m.spins + " 次"
                    + " &8| 投入 " + fmt(m.moneyIn) + " 派出 " + fmt(m.moneyOut)
                    + " &8| 实测 " + String.format("%.1f%%", m.actualRtp() * 100));
        }
        plugin.msg().raw(sender, " &8转轴机理论回收率 "
                + String.format("%.2f%%", SlotMachineGame.returnRate(plugin.cfg().slotJackpotChance, plugin.cfg().slotPrizeChance) * 100)
                + " · 奖励命中率 " + String.format("%.2f%%", SlotMachineGame.hitRate(plugin.cfg().slotJackpotChance, plugin.cfg().slotPrizeChance) * 100));
    }

    private void odds(CommandSender sender, String[] args, int kindIndex) {
        Machine.Kind kind;
        try {
            kind = args.length > kindIndex
                    ? Machine.Kind.valueOf(args[kindIndex].toUpperCase(Locale.ROOT)) : Machine.Kind.SLOT;
        } catch (IllegalArgumentException e) {
            plugin.msg().send(sender, "&e用法：&7/slot odds [slot|wheel|derby|plinko|roulette|blackjack|poker]");
            return;
        }
        if (sender instanceof Player player) {
            Sched.player(plugin, player, () -> OddsGui.open(plugin, player, kind, null, false));
            return;
        }
        OddsDisclosure.Page page = OddsDisclosure.page(kind, plugin.cfg(), plugin.cfg().defaultBet);
        plugin.msg().raw(sender, "&6" + page.title() + " · 规则与概率");
        for (String line : page.rules()) plugin.msg().raw(sender, " &7" + line);
        for (OddsDisclosure.Outcome outcome : page.outcomes()) {
            plugin.msg().raw(sender, " &f" + outcome.label() + " &7概率 &e"
                    + OddsDisclosure.percent(outcome.probability()) + " &7返还 ×"
                    + OddsDisclosure.number(outcome.multiplier()) + " = " + outcome.payout() + " KU币");
        }
        for (OddsDisclosure.Card card : page.cards()) {
            plugin.msg().raw(sender, " &e" + card.title());
            for (String line : card.lines()) plugin.msg().raw(sender, " &7" + line);
        }
        plugin.msg().raw(sender, " &7返还包含可退回的投入；净盈亏 = 返还 − 实际已扣总投入。");
        plugin.msg().raw(sender, " &7理论概率不保证短期收益；不计积分/称号价值；管理员强制结果除外。");
        plugin.msg().raw(sender, " &7显示概率保留 4 位小数；配置更新后重新查询。");
    }

    private void reload(CommandSender sender) {
        plugin.reloadEverything();
        if (!plugin.cfg().ready()) {
            plugin.msg().send(sender, "&c配置有问题，插件当前不可用，看控制台日志。");
            return;
        }
        plugin.msg().send(sender, String.format("&a已重载：转轴机按当前配置运行，理论返还率 &e%.2f%%&a，奖励命中率 &e%.2f%%&a。",
                SlotMachineGame.returnRate(plugin.cfg().slotJackpotChance, plugin.cfg().slotPrizeChance) * 100,
                SlotMachineGame.hitRate(plugin.cfg().slotJackpotChance, plugin.cfg().slotPrizeChance) * 100));
    }

    /**
     * 六类机器的回报率总榜。
     *
     * <p>按「类型」而不是按「机器」汇总 —— 同一种机器可能摆了四五台，
     * 逐台列出来没人看得完；玩家真正关心的是「玩哪种最划算」。</p>
     *
     * <p>口径 = 派出 ÷ 投入（累计，跨重启），不扣任何手续费；投入为 0 的类型排最后。
     * 数字全部来自 machines.yml 的流水，和 /slot admin list 同一份，不会两处打架。</p>
     */
    private void rate(CommandSender sender) {
        Machine.Kind[] kinds = {
                Machine.Kind.SLOT, Machine.Kind.WHEEL, Machine.Kind.DERBY,
                Machine.Kind.PLINKO, Machine.Kind.ROULETTE, Machine.Kind.BLACKJACK,
                Machine.Kind.POKER};
        final long[] in = new long[kinds.length];
        final long[] out = new long[kinds.length];
        final long[] spins = new long[kinds.length];
        for (Machine m : plugin.machines().all()) {
            for (int i = 0; i < kinds.length; i++) {
                if (m.kind == kinds[i]) {
                    in[i] += Math.round(m.moneyIn);
                    out[i] += Math.round(m.moneyOut);
                    spins[i] += m.spins;
                }
            }
        }
        // 有流水的按回报率降序，没流水的沉底；同率按投入多的在前
        List<Integer> order = new ArrayList<>(kinds.length);
        for (int i = 0; i < kinds.length; i++) {
            order.add(i);
        }
        order.sort((a, b) -> {
            double ra = in[a] <= 0 ? -1 : (double) out[a] / in[a];
            double rb = in[b] <= 0 ? -1 : (double) out[b] / in[b];
            if (ra != rb) {
                return Double.compare(rb, ra);
            }
            return Long.compare(in[b], in[a]);
        });

        plugin.msg().raw(sender, "&8&m───────&r &6&l机器回报率总榜 &8派出 ÷ 投入 &8&m───────");
        int rank = 0;
        long allIn = 0;
        long allOut = 0;
        for (int idx : order) {
            allIn += in[idx];
            allOut += out[idx];
            String name = MachineManager.kindName(kinds[idx]);
            if (in[idx] <= 0) {
                plugin.msg().raw(sender, " &8#- &7" + name + " &8· &7还没有人玩过");
                continue;
            }
            rank++;
            double rtp = (double) out[idx] / in[idx];
            plugin.msg().raw(sender, " &e#" + rank + " &f" + name
                    + " &8· &7投 &f" + MachineManager.fmt(in[idx])
                    + " &8· &7出 &f" + MachineManager.fmt(out[idx])
                    + " &8· " + rateColor(rtp) + String.format(Locale.ROOT, "%.1f%%", rtp * 100)
                    + " &8(" + spins[idx] + " 局)");
        }
        if (allIn > 0) {
            plugin.msg().raw(sender, " &8全服 &7投 &f" + MachineManager.fmt(allIn)
                    + " &8· &7出 &f" + MachineManager.fmt(allOut)
                    + " &8· " + rateColor((double) allOut / allIn)
                    + String.format(Locale.ROOT, "%.1f%%", allOut * 100.0 / allIn));
        }
    }

    /** 回报率配色：超过 100% 说明玩家整体赚了，越高越亮。 */
    private static String rateColor(double rtp) {
        if (rtp >= 1.0) {
            return "&a&l";
        }
        if (rtp >= 0.8) {
            return "&a";
        }
        return rtp >= 0.6 ? "&e" : "&c";
    }

    // ------------------------------------------------------------------ 总账

    /**
     * 统计专用线程池：单线程、队列最多排 8 个、空闲 30 秒就回收。
     *
     * <p>为什么不直接 {@code runTaskAsynchronously}：那是 Bukkit 的共享异步池，
     * 别的插件正在写数据库 / 存玩家数据时也挤在那条队上。统计要读十几 MB 文件，
     * 占着共享池会让「别人的存档」排在后面 —— 各用各的线程，互不干扰。</p>
     *
     * <p>队列塞满就丢最旧的：总账是查询，不是交易，宁可让玩家再点一次，
     * 也不能让它无限堆积把内存吃光。</p>
     */
    private static final java.util.concurrent.ThreadPoolExecutor STATS_POOL = statsPool();

    /**
     * 关掉统计线程池。
     *
     * <p>必须做，而且必须在 {@code onDisable} 里做：这个池是 {@code static} 的，
     * 线程活着就一直持有本插件的类引用，旧 ClassLoader 因此无法卸载。
     * 用 {@code /plugman reload} 热替换 jar 时，新旧两份 ClassLoader 会同时存在，
     * 枚举 {@code Machine.Kind} 也就有两份实例，于是 {@code switch} 用的
     * {@code $SwitchMap} 对不上 —— 表现就是日志里那一串
     * {@code NoClassDefFoundError: CmdSlot$1}。</p>
     *
     * <p>池里的任务是总账查询，丢了最多让玩家重点一次，不影响任何交易数据。</p>
     */
    public static void shutdownPool() {
        STATS_POOL.shutdownNow();
    }

    private static java.util.concurrent.ThreadPoolExecutor statsPool() {
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(
                1, 1, 30L, java.util.concurrent.TimeUnit.SECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(8),
                r -> {
                    Thread t = new Thread(r, "MineKUCasino-stats");
                    t.setDaemon(true);
                    return t;
                },
                new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** 把统计结果发回主线程；插件正在卸载就静默放弃。 */
    private void backToMain(org.bukkit.command.CommandSender sender, Runnable r) {
        try {
            if (sender instanceof Player p) {
                // 只有玩家需要在自己的线程上收消息（Folia）
                Sched.player(plugin, p, r);
            } else {
                Sched.run(plugin, r);
            }
        } catch (RuntimeException ignored) {
            // 关服途中调度器已停，这条查询没人看了
        }
    }

    /**
     * 总账查询冷却表。算一次要读全部流水文件（满量 60 天约 17 MB），
     * 一个人连点五次就会排队读五遍 —— 限到 1.5 秒一次，正常使用完全无感。
     */
    private final Map<UUID, Long> statsCool = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long STATS_COOLDOWN_MS = 1500L;

    /**
     * 赌场盈亏总账。
     *
     * <ul>
     *   <li>{@code /slot stats} —— 全服，走流水（跨机器重建，历史最长）</li>
     *   <li>{@code /slot stats today} —— 今天，走流水</li>
     *   <li>{@code /slot stats me} —— 自己的账，走流水</li>
     *   <li>{@code /slot stats <玩家>} —— 某人，走流水（需要管理员）</li>
     * </ul>
     */
    private void stats(CommandSender sender, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        File dir = new File(plugin.getDataFolder(), "ledger");

        // 全服总账是经营数据，默认只给管理员看；玩家看自己的账不受限制
        boolean wholeServer = sub.isEmpty() || sub.equals("today") || sub.equals("今日");
        if (wholeServer && !plugin.cfg().statsPublic && !sender.hasPermission("minevegascasino.admin")) {
            plugin.msg().send(sender, "&c全服总账只有管理员能看。看自己的账敲 &f/slot stats me&c。");
            return;
        }

        if (sender instanceof Player who) {
            long now = System.currentTimeMillis();
            Long last = statsCool.get(who.getUniqueId());
            if (last != null && now - last < STATS_COOLDOWN_MS) {
                plugin.msg().send(sender, "&7刚算过一遍，稍等一下再看。");
                return;
            }
            statsCool.put(who.getUniqueId(), now);
            if (statsCool.size() > 512) {
                statsCool.values().removeIf(t -> now - t > 60_000L);
            }
        }

        if (sub.equals("today") || sub.equals("今日")) {
            flow(sender, dir, "今日账目", null, null, LocalDate.now(), LocalDate.now());
            return;
        }
        if (sub.equals("me") || sub.equals("我")) {
            if (!(sender instanceof Player player)) {
                plugin.msg().send(sender, "&c控制台没有自己的账，用 &f/slot stats <玩家> &c查。");
                return;
            }
            flow(sender, dir, "我的游艺中心账", player.getUniqueId(), player.getName(), null, null);
            return;
        }
        if (!sub.isEmpty()) {
            if (!sender.hasPermission("minevegascasino.admin")) {
                plugin.msg().send(sender, "&c查别人的账要管理员权限。");
                return;
            }
            Player online = Bukkit.getPlayerExact(args[1]);
            flow(sender, dir, args[1] + " 的游艺中心账",
                    online == null ? null : online.getUniqueId(),
                    online == null ? args[1] : online.getName(), null, null);
            return;
        }
        total(sender, dir);
    }

    /** 全服总账：总数与分类都走流水——跨机器重建、历史最长。 */
    private void total(CommandSender sender, File dir) {
        LocalDate today = LocalDate.now();
        // 名单先拷一份带进线程，别在异步里读可能被重载换掉的 config
        Set<String> ignore = new LinkedHashSet<>(plugin.cfg().statsIgnore);
        STATS_POOL.execute(() -> {
            Stats.Totals sum;
            Stats.Totals day;
            Map<Machine.Kind, Stats.Totals> grouped;
            try {
                sum = Stats.scan(dir, null, null, null, null, ignore);
                day = Stats.scan(dir, today, today, null, null, ignore);
                grouped = Stats.byKind(dir, ignore);
            } catch (RuntimeException e) {
                plugin.getLogger().warning("[总账] 流水统计失败：" + e);
                sum = new Stats.Totals();
                day = new Stats.Totals();
                grouped = new HashMap<>();
            }
            Stats.Totals allTime = sum;
            Stats.Totals snapshot = day;
            Map<Machine.Kind, Stats.Totals> byKind = grouped;
            backToMain(sender, () -> printTotal(sender, allTime, byKind, snapshot));
        });
    }

    private void printTotal(CommandSender sender, Stats.Totals sum,
                            Map<Machine.Kind, Stats.Totals> byKind, Stats.Totals day) {
        plugin.msg().raw(sender, "&8&m───────&r &6&lMineKU Casino · 总账 &8&m───────");
        if (sum.empty()) {
            plugin.msg().raw(sender, " &7还没有人参与过。");
            return;
        }
        plugin.msg().raw(sender, " &8───── 全历史 ─────");
        plugin.msg().raw(sender, " &7总投入 &f" + MachineManager.fmt(sum.bet)
                + " &8· &7总派出 &f" + MachineManager.fmt(sum.pay));
        plugin.msg().raw(sender, " &7系统方净收 " + money(sum.bet - sum.pay)
                + " &8· &7返还率 &e" + pct(sum.rtp())
                + " &8· &7" + MachineManager.fmt(sum.rounds) + " 局");
        if (sum.missingRounds > 0) {
            plugin.msg().raw(sender, " &8其中 &7" + MachineManager.fmt(sum.missingRounds)
                    + " 局 &8为早期记录，只记投入没记派发（带 &7*&8 的机器派出偏低）");
        }
        if (day.empty()) {
            plugin.msg().raw(sender, " &8今日 &7还没有投入记录");
        } else {
            plugin.msg().raw(sender, " &8今日 &7投 &f" + MachineManager.fmt(day.bet)
                    + " &8· &7出 &f" + MachineManager.fmt(day.pay)
                    + " &8· &7净 " + money(day.bet - day.pay)
                    + " &8· &7" + MachineManager.fmt(day.rounds) + " 局");
        }
        List<Machine.Kind> order = new ArrayList<>(byKind.keySet());
        order.sort((a, b) -> Long.compare(byKind.get(b).bet, byKind.get(a).bet));
        if (!order.isEmpty()) {
            plugin.msg().raw(sender, " &8───── 分机器（全历史） ─────");
        }
        for (Machine.Kind kind : order) {
            Stats.Totals t = byKind.get(kind);
            plugin.msg().raw(sender, " &8· &7" + MachineManager.kindName(kind)
                    + " &8投 &f" + MachineManager.fmt(t.bet)
                    + " &8出 &f" + MachineManager.fmt(t.pay)
                    + " &8净 " + money(t.bet - t.pay)
                    + " &8(" + MachineManager.fmt(t.rounds) + " 局)"
                    + (t.missingRounds > 0 ? " &8*" : ""));
        }
    }

    /** 流水口径：异步扫文件，回主线程发消息。 */
    private void flow(CommandSender sender, File dir, String title,
                      UUID id, String name, LocalDate from, LocalDate to) {
        STATS_POOL.execute(() -> {
            Stats.Totals t;
            LocalDate first;
            Set<String> ignore = new LinkedHashSet<>(plugin.cfg().statsIgnore);
            try {
                t = Stats.scan(dir, from, to, id, name, ignore);
                first = Stats.firstDay(dir);
            } catch (RuntimeException e) {
                plugin.getLogger().warning("[总账] 统计失败：" + e);
                return;
            }
            Stats.Totals snapshot = t;
            backToMain(sender, () -> printFlow(sender, title, snapshot, first, from != null));
        });
    }

    private void printFlow(CommandSender sender, String title, Stats.Totals t,
                           LocalDate first, boolean singleDay) {
        plugin.msg().raw(sender, "&8&m───────&r &6&l" + title + " &8&m───────");
        if (t.empty()) {
            plugin.msg().raw(sender, " &7没有投入记录。");
            if (first != null) {
                plugin.msg().raw(sender, " &8流水从 &7" + day(first) + " &8开始记");
            } else {
                plugin.msg().raw(sender, " &8流水功能刚启用，从下一局起才有账");
            }
            return;
        }
        long net = t.net();
        plugin.msg().raw(sender, " &7投入 &f" + MachineManager.fmt(t.bet)
                + " &8· &7返还 &f" + MachineManager.fmt(t.pay)
                + " &8· &7" + MachineManager.fmt(t.rounds) + " 局");
        plugin.msg().raw(sender, " &7净 " + money(net) + " &8("
                + (net > 0 ? "&a赚了" : net < 0 ? "&c亏了" : "&7不赚不亏") + "&8)");
        plugin.msg().raw(sender, " &8单局最好 &a+" + MachineManager.fmt(t.bestGain)
                + " &8· &8最惨 &c-" + MachineManager.fmt(t.worstLoss));
        if (t.missingRounds > 0) {
            plugin.msg().raw(sender, " &8其中 &7" + MachineManager.fmt(t.missingRounds)
                    + " 局 &8为早期记录，当时只记投入没记派发（派出偏低）");
        }
        if (first != null && !singleDay) {
            plugin.msg().raw(sender, " &8统计自 &7" + day(first) + " &8起");
        }
    }

    /** 带正负号的金额：赚绿、亏红、零灰。 */
    private static String money(long v) {
        String color = v > 0 ? "&a+" : v < 0 ? "&c-" : "&7";
        return color + MachineManager.fmt(Math.abs(v));
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.1f%%", v * 100);
    }

    private static String day(LocalDate d) {
        return String.format(Locale.ROOT, "%02d-%02d", d.getMonthValue(), d.getDayOfMonth());
    }

    private void help(CommandSender sender, String[] args) {
        String page = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (page.equals("admin") || page.equals("管理")) {
            adminHelp(sender);
            return;
        }
        if (page.equals("games") || page.equals("玩法")) {
            gameHelp(sender);
            return;
        }
        if (!page.isEmpty()) {
            plugin.msg().send(sender, "&e用法：&7/slot help [games|admin]");
            return;
        }

        plugin.msg().raw(sender, "&8&m──────────&r &6&lMineKU Casino &8&m──────────");
        plugin.msg().raw(sender, " &e开始玩：&7右键机台 → 先看「规则与概率」→ 选择 KU币投入额 → 点开始。");
        plugin.msg().raw(sender, " &e参与条件：&7KUAccount 账号等级达到 3 级；&f/account &7查看等级。");
        plugin.msg().raw(sender, " &e调投入额：&7/slot bet <KU币>（只接受服务器配置的档位）");
        plugin.msg().raw(sender, " &e每日额度：&7/slot limit &8（每日最多投入 "
                + MachineManager.fmt(plugin.cfg().dailySpendLimit) + " KU币）");
        plugin.msg().raw(sender, " &e概率公示：&7/slot odds [玩法] &8（所有玩家可查，按当前配置计算）");
        plugin.msg().raw(sender, " &e账目：&7/slot stats me &8看自己的账，&7/slot stats today &8看今日总账");
        plugin.msg().raw(sender, " &e回报率：&7/slot rate　&e积分商店：&7/slot points");
        plugin.msg().raw(sender, " &e称号进度：&7/slot titles &8（全玩法累计净盈亏，达标授予，不达标收回）");
        plugin.msg().raw(sender, " &e玩法教程：&7/slot help games　&e更多指令：&7/slot help admin");
        plugin.msg().raw(sender, " &8KU币余额由服务器 Vault 经济提供方（如 XConomy）管理。");
        plugin.msg().raw(sender, " &8CraftEngine 机台道具不会自动进背包：&7/ce item get minevegascasino:slot_machine 1");
        if (sender.hasPermission("minevegascasino.admin")) {
            plugin.msg().raw(sender, " &e建机：&7/slot admin create <名称> [类型]　&e管理帮助：&7/slot help admin");
        }
    }

    private void gameHelp(CommandSender sender) {
        plugin.msg().raw(sender, "&8&m────────&r &6&l七种机台玩法 &8&m────────");
        plugin.msg().raw(sender, " &e转轴机 &7(slot)：选投入额后摇一次，按返还线结算。");
        plugin.msg().raw(sender, " &e幸运转盘 &7(wheel)：选择投入额后转盘，按停下的扇区返还。");
        plugin.msg().raw(sender, " &e鸭子赛跑 &7(derby)：选一条赛道，冠军返还、亚军按规则返还。");
        plugin.msg().raw(sender, " &e弹珠台 &7(plinko)：投入后放球，按落袋倍率结算。");
        plugin.msg().raw(sender, " &e色彩转盘 &7(roulette)：选红/黑/绿，球停下后按返还倍率结算。");
        plugin.msg().raw(sender, " &e二十一点 &7(blackjack)：按界面选择要牌、停牌或加倍。");
        plugin.msg().raw(sender, " &e扑克对战 &7(poker)：入座等桌，按回合选择跟进或弃牌。");
        plugin.msg().raw(sender, " &8点击机台左上角「规则与概率」，或 /slot odds <上方英文玩法> 查看公示。");
    }

    private void adminHelp(CommandSender sender) {
        if (!sender.hasPermission("minevegascasino.admin")) {
            plugin.msg().send(sender, "&c你没有管理权限。需要 &eminevegascasino.admin&c。");
            return;
        }
        plugin.msg().raw(sender, "&8&m────────&r &6&lMineKU Casino 管理帮助 &8&m────────");
        plugin.msg().raw(sender, " &e机台：&7/slot admin create <名称> [slot|wheel|derby|plinko|roulette|blackjack|poker]");
        plugin.msg().raw(sender, " &7/slot admin remove <名称>　/slot admin list　/slot admin odds");
        plugin.msg().raw(sender, " &7/slot admin entities [fix]　/slot admin doctor　/slot admin reload");
        plugin.msg().raw(sender, " &e称号排查：&7/slot admin titles [retry]");
        plugin.msg().raw(sender, " &e记录：&7/slot admin rank <名称|list>　/slot admin ledger purge <名称...>");
        plugin.msg().raw(sender, " &e调试：&7/slot admin debug <玩家> <机台> [max|hit|编号]");
        plugin.msg().raw(sender, " &7/slot admin debug off <玩家>　/slot admin debug clear　/slot admin debug list");
        plugin.msg().raw(sender, " &e商店：&7/slot admin shop　&e积分：&7/slot points look|give|take|set ...");
        plugin.msg().raw(sender, " &8注意：ledger purge 会永久删除对应机台流水，执行前先备份。");
    }

    private static String fmt(double v) {
        return String.valueOf(Math.round(v * 100) / 100.0);
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        Set<String> out = new LinkedHashSet<>();
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        boolean admin = sender.hasPermission("minevegascasino.admin");

        if (args.length == 1) {
            offer(out, List.of("help", "bet", "limit", "odds", "rate", "stats", "points", "titles"), prefix);
            offer(out, List.of("rtp", "stat", "shop"), prefix);
            if (admin) offer(out, List.of("admin"), prefix);
        } else if (args.length == 2) {
            String root = args[0].toLowerCase(Locale.ROOT);
            if (root.equals("help") || root.equals("h") || root.equals("tutorial") || root.equals("教程")) {
                offer(out, admin ? List.of("games", "admin") : List.of("games"), prefix);
            } else if (root.equals("bet")) {
                List<String> tiers = new ArrayList<>();
                for (int tier : plugin.cfg().tiers) tiers.add(String.valueOf(tier));
                offer(out, tiers, prefix);
            } else if (List.of("odds", "rules", "概率", "公示").contains(root)) {
                offer(out, List.of("slot", "wheel", "derby", "plinko", "roulette", "blackjack", "poker"), prefix);
            } else if (List.of("stats", "stat", "总账", "盈亏", "profit").contains(root)) {
                offer(out, List.of("today", "me"), prefix);
                if (admin) offer(out, plugin.onlinePlayerNames(), prefix);
            } else if (List.of("points", "积分", "shop", "商店", "兑换").contains(root)) {
                offer(out, List.of("me"), prefix);
                if (admin) offer(out, List.of("edit", "look", "give", "take", "set"), prefix);
            } else if (List.of("rate", "rtp", "回报率").contains(root)) {
                // No arguments are used by the rate command.
            } else if (root.equals("admin") && admin) {
                offer(out, List.of("create", "remove", "rank", "ledger", "list", "odds", "shop", "reload",
                        "entities", "doctor", "debug", "titles"), prefix);
            }
        } else if (args.length == 3) {
            String root = args[0].toLowerCase(Locale.ROOT);
            String sub = args[1].toLowerCase(Locale.ROOT);
            if (List.of("points", "积分", "shop", "商店", "兑换").contains(root) && admin
                    && List.of("look", "check", "查", "give", "add", "给", "take", "remove", "扣", "set", "设").contains(sub)) {
                offer(out, plugin.onlinePlayerNames(), prefix);
            } else if ((root.equals("admin")) && admin) {
                switch (sub) {
                    case "odds" -> offer(out, List.of("slot", "wheel", "derby", "plinko", "roulette", "blackjack", "poker"), prefix);
                    case "titles", "title", "称号" -> offer(out, List.of("retry"), prefix);
                    case "remove" -> offerMachines(out, prefix);
                    case "rank", "ranking", "榜", "排行" -> {
                        offer(out, plugin.rank().machineNames(), prefix);
                        offer(out, List.of("list"), prefix);
                    }
                    case "ledger", "流水", "账本" -> offer(out, List.of("purge"), prefix);
                    case "entities", "ent", "实体" -> offer(out, List.of("fix"), prefix);
                    case "debug", "调试" -> {
                        offer(out, plugin.onlinePlayerNames(), prefix);
                        offer(out, List.of("off", "clear", "list"), prefix);
                    }
                    default -> { }
                }
            }
        } else if (args.length == 4) {
            String root = args[0].toLowerCase(Locale.ROOT);
            String sub = args[1].toLowerCase(Locale.ROOT);
            if (root.equals("admin") && admin && (sub.equals("debug") || sub.equals("调试"))) {
                if (List.of("off", "取消").contains(args[2].toLowerCase(Locale.ROOT))) {
                    offer(out, plugin.onlinePlayerNames(), prefix);
                } else {
                    offerMachines(out, prefix);
                }
            } else if (root.equals("admin") && admin && (sub.equals("ledger") || sub.equals("流水") || sub.equals("账本"))
                    && args[2].equalsIgnoreCase("purge")) {
                offerMachines(out, prefix);
            } else if (root.equals("admin") && admin && sub.equals("create")) {
                offer(out, List.of("slot", "wheel", "derby", "plinko", "roulette", "blackjack", "poker"), prefix);
            }
        } else if (args.length == 5 && args[0].equalsIgnoreCase("admin") && admin
                && (args[1].equalsIgnoreCase("debug") || args[1].equals("调试"))) {
            offer(out, List.of("max", "hit", "1"), prefix);
        } else if (args.length >= 5 && args[0].equalsIgnoreCase("admin") && admin
                && (args[1].equalsIgnoreCase("ledger") || args[1].equals("流水") || args[1].equals("账本"))
                && args[2].equalsIgnoreCase("purge")) {
            offerMachines(out, prefix);
        }
        return new ArrayList<>(out);
    }

    private void offerMachines(Set<String> out, String prefix) {
        List<String> names = new ArrayList<>();
        for (Machine machine : plugin.machines().all()) names.add(machine.name);
        offer(out, names, prefix);
    }

    private static void offer(Set<String> out, Iterable<String> candidates, String prefix) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        for (String candidate : candidates) {
            if (candidate != null && candidate.toLowerCase(Locale.ROOT).startsWith(normalized)) {
                out.add(candidate);
            }
        }
    }
}
