package com.minevegascasino.plugin;

import org.bukkit.configuration.file.FileConfiguration;

/** Upgrade presentation strings only; configuration keys and persisted game data stay stable. */
final class Wording {
    private static final String[][] REPLACEMENTS = {
            {"轮盘赌桌", "色彩转盘"}, {"轮盘赌", "色彩转盘"}, {"德州扑克", "扑克对战"},
            {"财富轮盘", "幸运转盘"}, {"老虎机", "转轴机"}, {"摇奖机", "转轴机"},
            {"赌场", "游艺中心"}, {"赌神", "游艺之星"}, {"赌徒", "历练者"},
            {"豪客榜", "参与榜"}, {"下注", "投入"}, {"投注", "投入"}, {"押注", "参与"},
            {"注额", "投入额"}, {"底注", "基础投入"}, {"跟注", "跟进"}, {"加注", "追加投入"},
            {"赔付", "返还"}, {"派彩", "返还"}, {"派奖", "发放奖励"}, {"赔率", "返还倍率"},
            {"中奖率", "奖励命中率"}, {"中奖", "命中"}, {"庄家", "系统方"},
            {"抽水", "结算扣除"}, {"回奖", "返还"}, {"返奖", "返还"}, {"赢回", "返还"},
            {"押中", "选中"}, {"再押", "追加"}, {"先押", "先投入"}, {"要押", "需投入"},
            {"押的", "选择的"}, {"你押", "你选"}, {"押一条", "选一条"}, {"押这条", "选这条"},
            {"押颜色", "选颜色"}, {"押红", "选红"}, {"押 &", "投入 &"}, {"押 ", "选择 "},
            {"下过注", "参与过"}
    };
    private static final String[] PATHS = {
            "machine.label", "machine.label-wheel", "machine.label-derby", "machine.label-plinko",
            "machine.label-roulette", "machine.label-blackjack", "machine.label-poker", "rank.no-data",
            "titles.god-name", "titles.gambler-name", "msg.prefix", "msg.no-money", "msg.spinning",
            "msg.busy", "msg.win", "msg.lose"
    };

    private Wording() {}

    static String neutral(String value) {
        if (value == null) return null;
        for (String[] pair : REPLACEMENTS) value = value.replace(pair[0], pair[1]);
        return value;
    }

    static boolean migrate(FileConfiguration config) {
        boolean changed = false;
        for (String path : PATHS) {
            if (!config.isString(path)) continue;
            String before = config.getString(path);
            String after = neutral(before);
            if (!after.equals(before)) {
                config.set(path, after);
                changed = true;
            }
        }
        return changed;
    }
}
