package com.minevegascasino.plugin;

import org.bukkit.ChatColor;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * config.yml 的内存镜像。所有字段都有硬编码兜底，配置写错时宁可回退也不要让插件起不来。
 */
public final class SlotConfig {

    public String label = "&6&lMineKU Casino &7&o右键开始";
    public String labelWheel = "&6&l命运之轮 &7&o右键开始";
    public String labelDerby = "&6&l鸭子赛跑 &7&o右键参与";
    public String labelPlinko = "&6&l弹珠台 &7&o右键放球";
    public String labelRoulette = "&6&l色彩转盘 &7&o右键参与";
    public String labelBlackjack = "&6&l二十一点 &7&o右键坐下";
    public String labelPoker = "&6&l扑克对战 &7&o右键入座";

    /**
     * 轮盘除数：派彩 = 注 * 扇区值 / divisor。
     * <b>必须保持 4</b>，盘面印的倍率就是「扇区值 / 4」；调大会让盘面数字和实付对不上。
     */
    public int wheelDivisor = 4;
    /** 鸭子赛跑：冠军返还 300%，亚军返还 100%（默认规则）。 */
    public int derbyChampion = 300;
    public int derbySecond = 100;

    public List<Integer> tiers = new ArrayList<>(List.of(10, 50, 100, 500, 1000, 10000));
    public int defaultBet = 50;
    /** 每位玩家每日最多累计投入的 KU币；返还和奖励不冲减已用额度。 */
    public long dailySpendLimit = 100_000L;
    /** 777 最高奖结果的保留概率；默认是原始概率的三分之一。 */
    public double slotJackpotChance = 1.0 / 3.0;
    /** 777 以外各档奖的保留概率；默认下调四分之一。 */
    public double slotPrizeChance = 0.75;
    /** 派彩倍数达到这个值就全服播报（0 = 关闭播报）。 */
    public double broadcastMin = 5.0;

    /** 播报的最低保底派彩（KU币）。0 = 只看倍数，不看金额。 */
    public long broadcastMinPay = 0L;

    public String prefix = "&8[&6&lMineKU Casino&8] &r";
    public String msgNoMoney = "&cKU币不够，这一摇要 &e{bet} &cKU币。";
    public String msgSpinning = "&e这台机器正在转动，稍等这一摇结束。";
    public String msgBusy = "&e你手上还有一摇没结算完。";
    public String msgWin = "&a{line} &f{pay} &aKU币";
    public String msgLose = "&7空转，这次没有返还。";
    public final List<String> warnings = new ArrayList<>();

    // ---- 机器面板里的豪客榜 ----
    public boolean rankEnabled = true;
    /** 只显示前几名（1..Ranking.MAX_SIZE）。 */
    public int rankSize = 10;
    /** 一个人都没玩过时显示这一行。 */
    public String rankNoData = "&8还没有人在这里参与过";

    // ---- 消费流水（plugins/MineKUCasino/ledger/<日期>.csv） ----
    public boolean ledgerEnabled = true;
    /** 流水保留天数，超期的文件在启动时清掉；0 = 不清理。 */
    public int ledgerKeepDays = 60;

    // ---- 渲染 ----
    /**
     * 展示实体的渲染距离（倍率）。1.0 = 实体默认距离（约 64 格）。
     * 赌场是一堆实体模型堆在一起，实体渲染没有区块网格缓存、也没有遮挡剔除，
     * 这个值放大一倍，同屏要画的实体数量就翻几倍。
     */
    public float renderViewRange = 1.0f;

    /**
     * 机器所占区块是否常驻内存。
     *
     * <p>展示实体是非持久的，区块卸载即丢弃；区块反复装卸会让自愈判定「部件全没了」
     * 并整台重建，而重建前的清理只能按 UUID 找，旧那一套的 UUID 已经被覆盖 ——
     * 旧的留在原地、新的又摆一套，这就是「刚放不卡、久了越来越卡」的成因。
     * 钉住区块后实体不会丢，自愈不再触发，叠加无从发生。</p>
     */
    public boolean renderKeepLoaded = true;

    // ---- 总账（/slot stats） ----
    /** 全服总账是否对玩家开放；false 时只有管理员能看，玩家仍可看自己的账。 */
    public boolean statsPublic = false;

    /**
     * 总账与个人账里不统计的机器名。
     *
     * <p>流水是审计底稿，插件从不删改 {@code ledger/*.csv}；想彻底把某台机器从账里拿掉，
     * 用 {@code /slot admin ledger purge <机器名>} 真删流水。这里只是不删文件的软排除 ——
     * 比如临时统计「不含某台」的口径用。默认空。</p>
     */
    public Set<String> statsIgnore = new LinkedHashSet<>();

    // ---- 消费积分 ----
    public boolean pointsEnabled = true;
    /** 消费多少KU币得 1 积分（10 = 消费金额的十分之一）。 */
    public int pointsPer = 10;

    // ---- PlayerTitle 联动 ----
    public boolean titlesEnabled = true;
    public long titleGodThreshold = 500_000L;
    public String titleGodName = "§6§l游艺之星";
    public long titleGamblerLossThreshold = 100_000L;
    public String titleGamblerName = "§c§l历练者";

    public void load(FileConfiguration cfg, Logger log) {
        warnings.clear();

        label = cfg.getString("machine.label", label);
        labelWheel = cfg.getString("machine.label-wheel", labelWheel);
        labelDerby = cfg.getString("machine.label-derby", labelDerby);
        labelPlinko = cfg.getString("machine.label-plinko", labelPlinko);
        labelRoulette = cfg.getString("machine.label-roulette", labelRoulette);
        labelBlackjack = cfg.getString("machine.label-blackjack", labelBlackjack);
        labelPoker = cfg.getString("machine.label-poker", labelPoker);

        wheelDivisor = cfg.getInt("wheel.divisor", wheelDivisor);
        if (wheelDivisor < 1) {
            warnings.add("wheel.divisor=" + wheelDivisor + " 非法，已改回 4（盘面数字原样返还）");
            wheelDivisor = 4;
        } else if (wheelDivisor != 4) {
            warnings.add("wheel.divisor=" + wheelDivisor + " ≠ 4：盘面印的倍率会和实付对不上"
                    + "（盘面写 5 实际只给 " + String.format("%.2f", 20.0 / wheelDivisor) + "）");
        }
        derbyChampion = Math.max(0, cfg.getInt("derby.champion-percent", derbyChampion));
        derbySecond = Math.max(0, cfg.getInt("derby.second-percent", derbySecond));

        slotJackpotChance = cfg.getDouble("slot.jackpot-chance", slotJackpotChance);
        if (Double.isNaN(slotJackpotChance) || Double.isInfinite(slotJackpotChance)
                || slotJackpotChance < 0.0 || slotJackpotChance > 1.0) {
            warnings.add("slot.jackpot-chance=" + slotJackpotChance
                    + " 非法，已改回 0.333333（原始最高奖概率的三分之一）");
            slotJackpotChance = 1.0 / 3.0;
        }

        slotPrizeChance = cfg.getDouble("slot.prize-chance", slotPrizeChance);
        if (!Double.isFinite(slotPrizeChance) || slotPrizeChance < 0.0 || slotPrizeChance > 1.0) {
            warnings.add("slot.prize-chance=" + slotPrizeChance
                    + " 非法，已改回 0.75（非最高奖概率下调四分之一）");
            slotPrizeChance = 0.75;
        }

        LinkedHashSet<Integer> tierSet = new LinkedHashSet<>();
        for (int t : cfg.getIntegerList("bet.tiers")) {
            if (t > 0) {
                tierSet.add(t);
            } else {
                warnings.add("bet.tiers 里有非正数 " + t + "，已忽略");
            }
        }
        if (tierSet.isEmpty()) {
            warnings.add("bet.tiers 为空，已回退默认 [10, 50, 100, 500, 1000, 10000]");
            tierSet.addAll(List.of(10, 50, 100, 500, 1000, 10000));
        }
        tiers = new ArrayList<>(tierSet);
        if (tiers.size() > 8) {
            warnings.add("bet.tiers 有 " + tiers.size() + " 档，控制台界面最多摆 8 档（多余的只能用 /slot bet 设）");
        }

        defaultBet = cfg.getInt("bet.default", defaultBet);
        if (!tiers.contains(defaultBet)) {
            warnings.add("bet.default=" + defaultBet + " 不在 tiers 里，已改成 " + tiers.get(0));
            defaultBet = tiers.get(0);
        }

        dailySpendLimit = cfg.getLong("limits.daily-spend", dailySpendLimit);
        if (dailySpendLimit < 1L) {
            warnings.add("limits.daily-spend=" + dailySpendLimit + " 无效，已恢复为 100000 KU币");
            dailySpendLimit = 100_000L;
        }

        broadcastMin = Math.max(0.0, cfg.getDouble("broadcast.min-multiplier", broadcastMin));
        broadcastMinPay = Math.max(0L, cfg.getLong("broadcast.min-payout", broadcastMinPay));

        rankEnabled = cfg.getBoolean("rank.enabled", rankEnabled);
        rankSize = Math.max(1, Math.min(Ranking.MAX_SIZE, cfg.getInt("rank.size", rankSize)));
        rankNoData = cfg.getString("rank.no-data", rankNoData);

        ledgerEnabled = cfg.getBoolean("ledger.enabled", ledgerEnabled);
        ledgerKeepDays = Math.max(0, cfg.getInt("ledger.keep-days", ledgerKeepDays));

        statsPublic = cfg.getBoolean("stats.public", statsPublic);

        // 只在配置里真写了 stats.ignore 时才覆盖默认名单 —— 服务器上的老 config.yml
        // 没有这一节，不该因此把「已拆机器」的默认排除丢掉
        if (cfg.isSet("stats.ignore")) {
            Set<String> ig = new LinkedHashSet<>();
            for (String s : cfg.getStringList("stats.ignore")) {
                if (s != null && !s.trim().isEmpty()) {
                    ig.add(s.trim());
                }
            }
            statsIgnore = ig;
        }

        renderViewRange = (float) cfg.getDouble("render.view-range", renderViewRange);
        renderKeepLoaded = cfg.getBoolean("render.keep-loaded", renderKeepLoaded);

        pointsEnabled = cfg.getBoolean("points.enabled", pointsEnabled);
        int per = cfg.getInt("points.per", pointsPer);
        if (per < 1) {
            warnings.add("points.per=" + per + " 非法，已改回 10（消费 10 KU币得 1 积分）");
            per = 10;
        }
        pointsPer = per;

        titlesEnabled = cfg.getBoolean("titles.enabled", titlesEnabled);
        titleGodThreshold = Math.max(1L, cfg.getLong("titles.god-threshold", titleGodThreshold));
        titleGodName = cfg.getString("titles.god-name", titleGodName);
        titleGamblerLossThreshold = Math.max(1L,
                cfg.getLong("titles.gambler-loss-threshold", titleGamblerLossThreshold));
        titleGamblerName = cfg.getString("titles.gambler-name", titleGamblerName);

        prefix = cfg.getString("msg.prefix", prefix);
        msgNoMoney = cfg.getString("msg.no-money", msgNoMoney);
        msgSpinning = cfg.getString("msg.spinning", msgSpinning);
        msgBusy = cfg.getString("msg.busy", msgBusy);
        msgWin = cfg.getString("msg.win", msgWin);
        msgLose = cfg.getString("msg.lose", msgLose);
        if (cfg.isConfigurationSection("symbols")) {
            warnings.add("旧版 symbols 配置已忽略；转轴机符号、停位和返还倍率固定按 MineKU 默认规则运行");
        }
    }

    public String coloredLabel() {
        return ChatColor.translateAlternateColorCodes('&', label);
    }

    /** 每类机器头顶的悬浮文字。 */
    public String labelFor(Machine.Kind kind) {
        String raw = switch (kind) {
            case WHEEL -> labelWheel;
            case DERBY -> labelDerby;
            case PLINKO -> labelPlinko;
            case ROULETTE -> labelRoulette;
            case BLACKJACK -> labelBlackjack;
            case POKER -> labelPoker;
            default -> label;
        };
        return ChatColor.translateAlternateColorCodes('&', raw);
    }

    public boolean ready() {
        return true;
    }
}
