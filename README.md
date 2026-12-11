# MineKU Casino

MineKU Casino 面向 Folia/Paper 26.2 与 26.4 API，使用 Vault Economy 结算 KU币，支持 CraftEngine 机台物品。

## 功能

- `slot`：三轴转轴机、返还线和动画结算
- `wheel`：幸运转盘
- `derby`：鸭赛
- `plinko`：弹珠台
- `roulette`：色彩转盘
- `blackjack`：二十一点
- `poker`：多人扑克对战
- KU币投入、退款、发放奖励、流水和排行榜
- KUAccount 账号等级达到 3 级才能参与全部玩法与追加投入
- Folia 区域调度、机台管理、全服高额命中播报
- CraftEngine 自定义机台物品支持

## 构建

需要 JDK 25、Maven 3.9+，并确保 Vault 与经济插件已提供 Economy 服务。源码通过 Paper API 26.2 与 26.4 编译；当前 26.4 API 版本仍为预发布版。
编译前先在 KUAccount 项目根目录执行 `mvn -pl api -am install -DskipTests`，将其官方 API 安装到本机 Maven 仓库；API 使用 provided 依赖，不打入本插件 JAR。

```text
python build.py
```

构建产物位于 `target/MineKUCasino-1.5.13.jar`。

## 部署

1. 将 JAR 放入服务器的 `plugins/`。
2. 安装 Vault 和 XConomy（或其他 Vault Economy 提供方）。
   同服安装并配置好 KUAccount 玩家账号系统，玩家账号等级需达到 3 级；使用 `/account` 查看等级。这里指账号等级，不是原版经验等级。
3. 如使用 CraftEngine，将 CE 资源包中的资源按服务器约定放入 CraftEngine 资源目录并执行 `/ce reload config`。
4. 如需自动称号，安装兼容 PlayerTitle API 的版本；未安装时游艺中心仍可正常运行。
5. 使用 `/slot help` 查看玩家命令，使用 `/slot help admin` 查看管理命令。

## 主要权限

- `minevegascasino.use`：使用玩法、查看个人数据
- `minevegascasino.admin`：机台管理、配置、统计和调试

## 主要配置

配置文件生成在 `plugins/MineKUCasino/config.yml`：

- `broadcast.min-multiplier`：高额命中全服播报的最低倍率
- `broadcast.min-payout`：高额命中全服播报的最低返还金额
- `slot.jackpot-chance`：普通 slot 的 777 最高奖保留概率，默认 `0.3333333333`（原始概率的三分之一）
- `slot.prize-chance`：普通 slot 除 777 外各档奖的保留概率，默认 `0.75`（命中概率下调 25%，返还倍率不变）；旧配置缺少此项时自动使用新默认值，无需删除配置。777 仍单独使用 `slot.jackpot-chance`。
- `bet.tiers`：投入档位，默认包含 `10000` KU币
- `limits.daily-spend`：每位玩家每日累计游戏投入上限，默认 `100000` KU币；按服务器本地日期 00:00 重置，中奖返还不恢复额度。旧配置启动时自动补上此项。
- `titles`：可选 PlayerTitle 联动；累计净赚 500,000 KU币授予 `游艺之星`，累计净亏 100,000 KU币授予 `历练者`
- `render-distance-multiplier`：展示实体的可视距离

称号进度与联动状态：`/slot titles`。所有七类玩法及多人扑克合计计算净收益（总返还减总投入），每局结算后立即异步同步称号：当前累计净赚至少 500,000 KU币持有 `游艺之星`，当前累计净亏至少 100,000 KU币持有 `历练者`，中间区间不持有这两个称号。跌出门槛自动收回，再次达标重新授予，使用 `/plt open` 佩戴。重启、配置重载会重新核对旧版已发称号；净收益和其他称号不受影响。管理员可用 `/slot admin titles retry` 重新初始化并复查称号持有状态；失败会显示原因并每 30 秒自动重试，不需要删除 `player-titles.yml`。

1.5.8 优化称号联动：成功核对后的持有状态短时复用，未跨门槛的连续结算不重复查询 PlayerTitle；跨门槛仍立即同步，初始化、重载和手动重试始终重新核对。玩家继续游玩时，每隔至少 30 秒重新检查实际持有状态，因此管理员手动更改称号后也会恢复；需要立即复查可用 `/slot admin titles retry`。称号存档先捕获数据快照，再在结算锁外序列化和写盘。转轴机概率展示使用预计算权重，结果提示复用已有玩家线程回调。

## 规则与概率公示

所有玩家可用 `/slot odds [slot|wheel|derby|plinko|roulette|blackjack|poker]` 打开公示界面，支持 Tab 补全；不填玩法默认查看转轴机。每种机台准备界面的左上角均有「规则与概率」书本，可切换查看七种玩法。控制台运行同一命令输出文字公示，旧命令 `/slot admin odds` 继续可用。

公示读取服务器当前配置及玩家所选投入额，列出结果概率、返还倍率、实际返还 KU币及取整后的理论返还率。红/黑/绿按三种可选方案分别展示，牌类明确说明余牌、人数与决策的影响，不声称有统一固定胜率。配置更新后重新打开公示即可刷新。

返还总额已包含可退回的投入；净盈亏 = 返还总额 − 实际已扣总投入。有返还不一定净赚，长期理论值不保证单局结果或短期收益，积分和称号价值不计入 KU币返还率。管理员强制测试结果不属于正常概率分布。完整默认表及计算方法见 [概率公示](docs/概率公示.md)，实际运行以游戏内当前配置公示为准。

1.5.9 将玩家界面、命令教程、悬浮文字与默认称号改为游艺用语。启动或配置重载会迁移旧配置中的相关展示词；称号改名沿用原 ID、玩家进度和 PlayerTitle 默认 `[]` 包裹。配置键、历史数据、命令兼容别名、KU币经济及结算概率保持不变。

1.5.10 每位玩家每日最多投入 100,000 KU币，统一计算七种玩法的基础投入及二十一点/扑克追加投入；额度状态存入 `plugins/MineKUCasino/daily-spend.yml`，服务器重启后继续生效。使用 `/slot limit` 查看今日已用与剩余额度。超过额度时，普通局无法开始；多人扑克某位玩家额度不足时，该桌基础扣款整体回滚。已结算的返还或奖励不冲减当日累计投入，服务器日期 00:00 重置。

1.5.11 对接 KUAccount 官方 `KUAccountService.cachedProfile(UUID)`：账号等级达到 3 级才可开始任意玩法、加入多人扑克或追加投入，管理员也遵循相同门槛。入座与开局重新校验，实际扣款前再次校验；未达标、账号资料加载中或账号服务不可用时，不预留每日额度、不扣 KU币。账号服务恢复或升级后，随下一次操作重新读取服务缓存，无需重启 Casino。已投入局的正常结算和退款继续处理；`/slot help`、概率公示、账目、称号及额度查询仍可用。等级更新以 KUAccount 自身缓存刷新为准。

1.5.12 修复 Folia 区域线程读取旧版强制加载区块标记的问题：插件票据仍在机器所属区域更新，旧强制加载标记改在全局线程清理，并使重载前排队的旧回调失效。

1.5.13 将编译基线更新到 Paper API 26.4。插件仍使用 26.2 的最低 API 声明，保留旧服务器兼容范围；26.4 Shiroha 核心尚未进行真实服务器启动验证。

## 第三方署名

本项目的玩法实现依据 MineVegas Casino（作者 byMehd）的素材及玩法数据制作，并按其附加署名条件发布：
[MineVegas Casino 原项目（CurseForge）](https://www.curseforge.com/minecraft/mc-mods/minevegas-casino)。
许可全文见 [`LICENSE-MineVegas.txt`](LICENSE-MineVegas.txt)，说明见 [`NOTICE.md`](NOTICE.md)。
