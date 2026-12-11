package com.minevegascasino.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Presentation-only math derived from the settlement tables, without random draws or live state. */
final class OddsDisclosure {
    record Outcome(String label, double probability, double multiplier, long payout) {}
    record Card(String title, List<String> lines) {
        Card { lines = List.copyOf(lines); }
    }
    record Page(String title, List<String> rules, List<Outcome> outcomes, List<Card> cards) {
        Page {
            rules = List.copyOf(rules);
            outcomes = List.copyOf(outcomes);
            cards = List.copyOf(cards);
        }
    }

    private OddsDisclosure() {}

    static Page page(Machine.Kind kind, SlotConfig cfg, int amount) {
        int bet = Math.max(1, amount);
        List<String> rules = new ArrayList<>();
        rules.add("参与条件：KUAccount 账号等级达到 " + AccountLevelGate.REQUIRED_LEVEL
                + " 级；/account 查看等级，规则公示不受限制。");
        List<Outcome> outcomes = new ArrayList<>();
        List<Card> cards = new ArrayList<>();
        switch (kind) {
            case SLOT -> {
                rules.add("选择投入额后点开始，三轴停稳后按最终图案结算。");
                rules.add("三轴各从 8 个停位独立抽取，再按顺序匹配一条结果。");
                rules.add("777 保留系数 " + percent(cfg.slotJackpotChance)
                        + "；其他奖励保留系数 " + percent(cfg.slotPrizeChance) + "。");
                rules.add("下表已计入保留系数；未保留的结果转为空转。");
                rules.add("单/双樱桃指左起连续匹配；优先匹配的高档结果不重复计入。");
                for (SlotMachineGame.Row row : SlotMachineGame.PAYTABLE) {
                    outcomes.add(new Outcome(row.label(), SlotMachineGame.probability(row,
                            cfg.slotJackpotChance, cfg.slotPrizeChance), row.multiplier(),
                            Math.round((double) bet * row.multiplier())));
                }
                outcomes.add(new Outcome("空转", 1 - SlotMachineGame.hitRate(
                        cfg.slotJackpotChance, cfg.slotPrizeChance), 0, 0));
            }
            case WHEEL -> {
                rules.add("选择投入额后点开转，停在哪个扇区就按该扇区结算。");
                rules.add("16 个扇区按权重抽取，扇区面积不代表概率。");
                rules.add("每格概率 = 权重 / " + WheelTable.TOTAL_WEIGHT + "，不等概率。");
                rules.add("返还 = 向下取整(投入 × 扇区值 / " + cfg.wheelDivisor + ")。");
                rules.add("以本页当前配置倍率为准；除数为 4 时与盘面一致。");
                for (int s = 0; s < WheelTable.SEGMENTS; s++) {
                    outcomes.add(new Outcome("扇区 " + (s + 1),
                            WheelTable.weight(s) / (double) WheelTable.TOTAL_WEIGHT,
                            WheelTable.quarters(s) / (double) cfg.wheelDivisor,
                            WheelTable.payout(bet, s, cfg.wheelDivisor)));
                }
            }
            case DERBY -> {
                rules.add("先选一条跑道；冠军从四条跑道等概率抽取。");
                rules.add("其他名次随机生成；单条跑道冠军/亚军各 25%。");
                rules.add("动画用于展示比赛，不改变已生成的结果。");
                rules.add("返还 = 向下取整(投入 × 对应名次百分比 / 100)。");
                outcomes.add(new Outcome("冠军", 0.25, cfg.derbyChampion / 100.0,
                        (long) bet * cfg.derbyChampion / 100));
                outcomes.add(new Outcome("亚军", 0.25, cfg.derbySecond / 100.0,
                        (long) bet * cfg.derbySecond / 100));
                outcomes.add(new Outcome("第三/第四名", 0.5, 0, 0));
            }
            case PLINKO -> {
                rules.add("选择投入额后点放球，按最终落入的口袋结算。");
                rules.add("8 次弹向，每次左/右各 50%；共 256 条等概率路径。");
                rules.add("第 k+1 格概率 = C(8,k)/256，左右口袋分别列出。");
                rules.add("返还 = 四舍五入(投入 × 落袋倍率)。");
                rules.add("每个口袋均有返还，但低于投入时仍有净亏损。");
                for (int k = 0; k < PlinkoTable.POCKETS; k++) {
                    outcomes.add(new Outcome("第 " + (k + 1) + " 格（从左到右）",
                            PlinkoTable.probability(k), PlinkoTable.multiplier(k),
                            PlinkoTable.payout(bet, k)));
                }
            }
            case ROULETTE -> {
                rules.add("选择颜色和投入额后点开转，按球最终落点的颜色结算。");
                rules.add("37 个落点等概率，每个落点概率为 1/37。");
                rules.add("先选一个颜色，仅该颜色命中时返还；未命中返还 0。");
                rules.add("红/黑各 " + RouletteTable.count(RouletteTable.RED)
                        + " 格，绿 " + RouletteTable.count(RouletteTable.GREEN) + " 格。");
                rules.add("下表是三种可选方案，不是同一局的三个奖励。");
                for (int color = 0; color < 3; color++) {
                    double p = RouletteTable.probability(color);
                    double m = RouletteTable.multiplier(color);
                    cards.add(new Card("选择" + RouletteTable.colorName(color), List.of(
                            "命中概率 " + percent(p) + "；未命中 " + percent(1 - p),
                            "命中返还 ×" + number(m) + " = " + Math.round(bet * m) + " KU币",
                            "未命中返还 0 KU币",
                            "理论返还率 " + percent(p * Math.round(bet * m) / bet))));
                }
            }
            case BLACKJACK -> {
                rules.add("6 副牌共 312 张，洗牌后不放回发牌；余牌不足 24 张重洗。");
                rules.add("新洗牌第一张指定花色和点数的牌概率 6/312；后续依余牌变化。");
                rules.add("新洗牌首手两张 21 点出现率 " + percent(2.0 * 24 * 96 / (312 * 311)) + "。");
                rules.add("上述为牌型出现率，不是胜率；双方两张 21 点为和局。");
                rules.add("胜率和理论返还率依赖余牌、要牌/停牌/加倍，无统一固定值。");
                rules.add("系统方软/硬 17 点停；无分牌、保险；60 秒超时自动停牌。");
                rules.add("加倍仅前两张可用：追加相同投入，只补一张后停牌。");
                cards.add(new Card("结算规则（按本局实际总投入）", List.of(
                        "胜出 ×" + number(BlackjackTable.MULT_WIN),
                        "两张 21 点且对方不是两张 21 点 ×" + number(BlackjackTable.MULT_NATURAL),
                        "和局 ×" + number(BlackjackTable.MULT_PUSH) + "；失利/爆牌 ×0",
                        "返还四舍五入到整数 KU币；加倍后按翻倍总投入计算")));
            }
            case POKER -> {
                rules.add("标准 52 张牌，不放回发牌；新洗牌第一张指定花色和点数的牌概率 1/52。");
                rules.add("多人每局新洗牌；单人沿用余牌，不足 9 张重洗。");
                rules.add("胜率受底牌、公共牌、人数与选择影响，无统一固定胜率。");
                rules.add("牌型出现率不等于胜率；多人返还比例也不是个人获胜概率。");
                cards.add(new Card("多人对战", List.of(
                        "至少两人入座后由房主开局；入座免费，开局每人扣 1 份基础投入",
                        "各自两张底牌与五张公共牌中，选最好的五张比大小",
                        "轮到自己可跟进（再投入 1 份）或弃牌",
                        "30 秒超时/离线自动弃牌；弃牌不返还已投入",
                        "胜者分配公共池的 " + percent(PokerTable.MULTI_PAYOUT)
                                + "，其余 " + percent(1 - PokerTable.MULTI_PAYOUT) + " 为结算扣除",
                        "先向下取整再均分；余数给结算顺序第一位胜者",
                        "无额外牌型奖励；总返还比例不等于个人理论返还率")));
                cards.add(new Card("单人挑战", List.of(
                        "开局扣 1 份基础投入；继续追加 2 份，总投入 3 份",
                        "自己与系统方各有两张底牌，共用五张公共牌，取最好的五张比大小",
                        "弃牌/30 秒超时返还 0，仅损失已经扣除的基础投入",
                        "胜出返还 " + number(PokerTable.UNITS_WIN) + " 份 + 牌型奖励",
                        "系统方不足一对4：返还 " + number(PokerTable.UNITS_NO_QUALIFY) + " 份 + 牌型奖励",
                        "和局返还 " + PokerTable.UNITS_PUSH + " 份；失利返还 0",
                        "均按基础投入计算，四舍五入到整数 KU币")));
                List<String> bonus = new ArrayList<>();
                for (int cat = PokerTable.ROYAL_FLUSH; cat >= PokerTable.FLUSH; cat--) {
                    bonus.add(PokerTable.CATEGORY_NAME[cat] + "：+"
                            + PokerTable.antePaysByCategory(cat) + " 份基础投入");
                }
                bonus.add("仅单人胜出/系统方不够牌时增加；顺子及以下不增加");
                cards.add(new Card("单人牌型奖励", bonus));
            }
        }
        if (!outcomes.isEmpty()) {
            rules.add("当前投入 " + bet + " KU币的理论返还率 " + percent(returnRate(outcomes, bet)) + "。");
            rules.add("返还超过投入的概率 " + percent(profitRate(outcomes, bet)) + "。");
        }
        return new Page(MachineManager.kindName(kind), rules, outcomes, cards);
    }

    static double returnRate(List<Outcome> outcomes, int bet) {
        return outcomes.stream().mapToDouble(o -> o.probability * o.payout).sum() / bet;
    }

    static double profitRate(List<Outcome> outcomes, int bet) {
        return outcomes.stream().filter(o -> o.payout > bet).mapToDouble(Outcome::probability).sum();
    }

    static String percent(double value) {
        return String.format(Locale.ROOT, "%.4f%%", value * 100);
    }

    static String number(double value) {
        return String.format(Locale.ROOT, "%.6f", value).replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
