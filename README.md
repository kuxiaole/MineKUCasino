# MineKU Casino

MineKU Casino 是面向 Folia/Paper 26.2 的赌场玩法插件，使用 Vault Economy 结算 KU币，支持 CraftEngine 机台物品。

## 功能

- `slot`：三轴老虎机、赔付线和动画结算
- `wheel`：财富轮盘
- `derby`：鸭赛
- `plinko`：弹珠台
- `roulette`：轮盘赌
- `blackjack`：二十一点
- `poker`：多人德州扑克
- KU币下注、退款、派奖、流水和排行榜
- Folia 区域调度、机台管理、全服高额中奖播报
- CraftEngine 自定义机台物品支持

## 构建

需要 JDK 25、Maven 3.9+，并确保 Vault 与经济插件已提供 Economy 服务。

```text
python build.py
```

构建产物位于 `target/MineKUCasino-1.5.2.jar`。

## 部署

1. 将 JAR 放入服务器的 `plugins/`。
2. 安装 Vault 和 XConomy（或其他 Vault Economy 提供方）。
3. 如使用 CraftEngine，将 CE 资源包中的资源按服务器约定放入 CraftEngine 资源目录并执行 `/ce reload config`。
4. 如需自动称号，安装兼容 PlayerTitle API 的版本；未安装时赌场仍可正常运行。
5. 使用 `/slot help` 查看玩家命令，使用 `/slot help admin` 查看管理命令。

## 主要权限

- `minevegascasino.use`：使用玩法、查看个人数据
- `minevegascasino.admin`：机台管理、配置、统计和调试

## 主要配置

配置文件生成在 `plugins/MineKUCasino/config.yml`：

- `broadcast.min-multiplier`：高额中奖全服播报的最低倍率
- `broadcast.min-payout`：高额中奖全服播报的最低派彩金额
- `slot.jackpot-chance`：普通 slot 的 777 最高奖保留概率，默认 `0.3333333333`（原始概率的三分之一）
- `bet.tiers`：下注档位，默认包含 `10000` KU币
- `titles`：可选 PlayerTitle 联动；累计净赚 500,000 KU币授予 `赌神`，累计净亏 100,000 KU币授予 `赌徒`
- `render-distance-multiplier`：展示实体的可视距离

## 第三方署名

本项目的玩法实现依据 MineVegas Casino（作者 byMehd）的素材及玩法数据制作，并按其附加署名条件发布：
[MineVegas Casino 原项目（CurseForge）](https://www.curseforge.com/minecraft/mc-mods/minevegas-casino)。
许可全文见 [`LICENSE-MineVegas.txt`](LICENSE-MineVegas.txt)，说明见 [`NOTICE.md`](NOTICE.md)。
