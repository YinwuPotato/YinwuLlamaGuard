# YinwuLlamaGuard · 羊驼防卫

**v1.1.1** · [下载 YinwuLlamaGuard-1.1.1.jar](https://github.com/YinwuPotato/YinwuLlamaGuard/releases/download/v1.1.1/YinwuLlamaGuard-1.1.1.jar) · [最新发布](https://github.com/YinwuPotato/YinwuLlamaGuard/releases/latest) · Java 21 · Paper / Folia 1.21.8 · [LGPL-3.0](LICENSE)

玩家附近的羊驼会主动攻击幻翼。每只羊驼根据目标速度、重力和空气阻力选择可命中的目标，无解时停止补发。

## v1.1.1 更新 · 防卫范围与统计保护

- 玩家周围的羊驼按自己的位置搜索幻翼。即使幻翼位于玩家扫描范围之外，只要仍在羊驼的搜索范围内，就会继续计算弹道。
- 同一轮中，多名玩家附近的同一只羊驼只处理一次。不同区域同时补发口水时，共享同一个全局额度。
- 重载配置时优先保留尚未保存的统计。关闭统计或数据读取失败时拒绝清理，避免覆盖已有 `data.yml`。

建议先备份 `data.yml`。如需手动编辑统计，先停服再修改。文件读取失败时请根据日志修复后执行 `/ylg reload`。

## 安装

将 `YinwuLlamaGuard-1.1.1.jar` 放入服务器的 `plugins/` 目录，然后重启服务器。发布包内含 [YinwuPluginLib 1.0.4](https://github.com/YinwuPotato/YinwuPluginLib)，无需单独安装共享库。

默认每 5 tick 检查一次，玩家 32 格内的羊驼可参战。使用 `/ylg info` 检查防卫状态。[默认配置](src/main/resources/config.yml)。

从 1.0.0 升级时请备份旧配置，对照默认配置更新 `combat.extra-spit`。新版以弹道计算取代原来的固定 `lead-ticks` 预判，默认初速为每 tick 2.5 格。

> 默认参数按每 tick 先位移、再乘 `0.99` 空气阻力、最后向下加速 `0.06` 的顺序计算。调低初速时，平射和高抛的解会逐渐接近，低于可达速度后插件停止补发。

## 行为规则

| 规则 | 说明 |
|---|---|
| **谁参战** | 位于玩家周围每轴 **32 格** 内（`player-radius`）的羊驼 —— 野生 / 已驯服 / 商队羊驼**全都算** |
| **打谁** | 以**羊驼自己**为中心，水平 **24** 格、垂直 **48** 格内，选**最早可命中**的那只幻翼 |
| **多只羊驼** | **各自独立**选目标，不共享、不统一分配（可能出现几只打同一只，属预期） |
| **怎么打** | ① 原版 `setTarget` + `RangedAttackGoal` 照常工作；② 插件按 **0.25 秒**冷却额外补发 `LlamaSpit`，按速度、重力和阻力解算预瞄点 |
| **伤害** | **改动为 0** —— 默认与原版完全一致（约 1 点），插件不缩放、不附加 |
| **没有解时** | 目标超出弹道包线就清掉幻翼目标并停火；不会“先吐出去再说” |
| **没有幻翼时** | 跳过后续弹道计算和发射 |
| **玩家走远** | 超过 32 格后该羊驼退出防卫模式 |
| **原版行为** | 不影响羊驼回击狼/玩家、不影响商队跟随、不改原版攻击间隔（40 tick） |

### 参战和搜索的中心

```
玩家 ──32 格──> 羊驼 是否参战          （中心 = 玩家）
羊驼 ──水平24/垂直48──> 幻翼 打哪只     （中心 = 羊驼）  ← 不是玩家！
```

垂直半径单独放大到 48 是**搜索范围**，避免高处目标根本不进入候选。
真正能不能打到由口水速度、重力、阻力和最长飞行时间共同决定；搜索范围内但弹道无解时仍会停火。

## 命令与权限

| 命令 | 说明 | 权限 | 默认 |
|---|---|---|---|
| `/yinwullama help`（别名 `/ylg`） | 查看帮助 | — | — |
| `/ylg stats` | **看着一只羊驼**执行：查看它的战绩（吐出次数 / 击杀幻翼数） | `yinwu.llamaguard.use` | 所有人 |
| `/ylg toggle` | **看着一只羊驼**执行：开关它的自动防卫（启用统计并成功保存后写入 `data.yml`） | `yinwu.llamaguard.use` | 所有人 |
| `/ylg info` | 运行状态：弹道速度/重力/阻力、最近解算、无解停火次数、本秒发射数、限流与派发耗时 | `yinwu.llamaguard.admin` | OP |
| `/ylg reload` | 重载 `config.yml`。若统计有未保存的改动则优先保留，否则重读 `data.yml` | `yinwu.llamaguard.admin` | OP |
| `/ylg purge [天数]` | 清理超过 N 天没再出现的记录（默认取 `stats.purge-after-days`） | `yinwu.llamaguard.admin` | OP |

> "看着"= 准星 10 格内的羊驼（`getTargetEntity`）。

## 配置（`plugins/YinwuLlamaGuard/config.yml`）

### 参战与搜索

| 键 | 默认 | 说明 |
|---|---|---|
| `defense.check-interval-ticks` | `5` | 扫描间隔，最少 1 tick。未配置时使用默认值。 |
| `defense.player-radius` | `32.0` | **以玩家为中心**：羊驼进入防卫模式的距离 |
| `defense.use-sphere-check` | `false` | `false` = 立方体判定（Bukkit 原生，快）；`true` = 再按真实距离过滤（球体） |
| `defense.target-radius-horizontal` | `24.0` | **以羊驼为中心**：搜索幻翼的水平半径 |
| `defense.target-radius-vertical` | `48.0` | 同上，垂直半径（幻翼在高空，建议别调小） |
| `defense.only-tamed` | `false` | 设为 true 时只允许驯服的羊驼参战 |
| `defense.include-trader-llamas` | `true` | 商队羊驼是否参战 |
| `defense.keep-vanilla-targets` | `true` | 羊驼正忙着打狼时不抢它的目标 |
| `defense.max-llamas-per-player` | `0` | 每个玩家最多带动多少只羊驼（`0` = 不限，性能保护用） |

### 战斗

| 键 | 默认 | 说明 |
|---|---|---|
| `combat.mode` | `hybrid` | `hybrid` = 原版 + 额外补发（推荐）；`vanilla-ai` = 只走原版；`extra-spit` = 只由插件发射 |
| `combat.clear-unreachable-targets` | `true` | 弹道无解时清空当前幻翼目标，连原版 AI 也一起停火 |
| `combat.extra-spit.cooldown-ticks` | `5` | **额外发射冷却 = 0.25 秒**（原版羊驼是 40 tick） |
| `combat.extra-spit.speed` | `2.5` | 插件补发的口水初速（格/tick）；原版是 `1.5`，但带重力后打不了太高。`vanilla-ai` 模式仍按原版 1.5 计算 |
| `combat.extra-spit.inaccuracy` | `0.0` | 散布；`0` = 精准瞄准，原版是 `10` |
| `combat.extra-spit.gravity` | `0.06` | 每 tick 下坠格数（26.3 服务端实测值） |
| `combat.extra-spit.drag` | `0.99` | 每 tick 空气阻力倍率（26.3 服务端实测值） |
| `combat.extra-spit.max-flight-ticks` | `100` | 最长飞行时间；超过仍无解就判定为攻击范围外 |
| `combat.extra-spit.trajectory` | `flat` | `flat` = 平射（最早命中解，推荐）；`high` = 高抛（较晚解） |
| `combat.extra-spit.max-distance` | `24.0` | 超过这个水平距离不发射 |
| `combat.extra-spit.play-sound` | `true` | 补播原版吐口水音效 |
| `combat.max-spits-per-second` | `200` | **全局限流**：所有羊驼合计每秒最多发射多少发（`0` = 不限） |
| `combat.spit-damage-multiplier` | `1.0` | **默认不动原版伤害**；只有你改它才会生效 |
| `combat.bonus-damage` / `combat.fire-ticks` | `0.0` / `0` | 同上，默认都不介入 |

> ⚠️ **`max-spits-per-second` 别删**：0.25 秒一发 × 50 只羊驼 = 200 发/秒，
> 没有这道闸门投射物会把 TPS 拖下来。被限流时 `/ylg info` 会显示累计限流次数。

### 统计

| 键 | 默认 | 说明 |
|---|---|---|
| `stats.enabled` | `true` | 是否记录并持久化战绩 |
| `stats.notify-owner` | `false` | 击杀幻翼时是否提示羊驼主人 |
| `stats.save-interval-seconds` | `300` | 定时异步落盘 |
| `stats.purge-after-days` | `30` | 不指定天数时 `/ylg purge` 使用的默认天数。设为 `0` 时需显式指定正数。 |

消息全部在 `messages:` 段，支持 `&` 颜色代码。

## 工作原理与线程模型（Folia 关键）

```
全局定时器（初始延迟 1 tick，默认周期 5 tick）
  └─ 只取在线玩家快照并派发
     └─ atEntity(玩家)                       ← 玩家所属区域线程
        ├─ 筛出附近符合条件的羊驼
        ├─ 同一轮按羊驼 UUID 去重，避免多人附近重复扫描
        └─ atEntity(羊驼)                    ← 羊驼所属区域线程
           ├─ 在羊驼自己的线程里取附近实体 → 逐只解算弹道
           ├─ 选出最早可命中的幻翼与平射/高抛解
           ├─ 有解才 setTarget(幻翼)          ← 原版机制照常
           └─ 冷却到了就 launchProjectile(LlamaSpit, 解算出的初速)
                ├─ 检查本秒全局发射额度
                ├─ 补播 ENTITY_LLAMA_SPIT 音效
                └─ 统计由 ProjectileLaunchEvent 统一计数
```

实体操作由各自的区域线程处理，`data.yml` 使用异步调度器保存。插件通过 `launchProjectile` 补发投射物，保留原版 40 tick 的攻击间隔。

**弹道解算**：把目标速度外推到每个候选命中时刻，计算固定初速在重力/阻力下能否到达；
`f(t) = 目标到发射点的必需速度曲面距离 - 当前速度可达距离` 的两个零点就是平射和高抛。
没有零点 = 打不到 = 停火。

## 在服务器上验证

| # | 操作 | 期望 |
|---|---|---|
| 1 | 在羊驼旁召唤幻翼（距离/高度在弹道包线内） | 下一轮扫描后，符合条件的羊驼开始吐口水；`/ylg info` 显示参战羊驼 ≥ 1 |
| 2 | 观察吐口水频率 | 约 **每 0.25 秒**一发（叠加原版机制后更密） |
| 3 | 打幻翼看掉血 | 与原版 spit 一致（约 1 点）—— 插件没改伤害 |
| 4 | 玩家与羊驼相距 28 格，幻翼在同一方向再向外 11 格 | 幻翼距离玩家 39 格，羊驼在弹道有解时仍会攻击 |
| 5 | 幻翼在羊驼正上方 12–20 格内 | 有解时会吐；`/ylg info` 显示平射/高抛与实际飞行 tick |
| 6 | 把 `max-spits-per-second` 临时改成 `20`，放 20 只羊驼 | `/ylg info` 的"本秒已发射"被压到 ~20，限流计数增长 |
| 7 | `/ylg toggle` 关掉一只 | 启用统计后，它停止防卫，正常停服保存并重启后仍然关闭（`data.yml`） |
| 8 | 击杀幻翼后 `/ylg stats` | 击杀数加 1，保存后 `plugins/YinwuLlamaGuard/data.yml` 有记录 |
| 9 | 狼去咬羊驼 | 羊驼仍能正常回击狼（`keep-vanilla-targets` 生效，插件不去抢） |
| 10 | 把 `speed` 临时改成 `1.5`，用高空目标测试 | 目标超出 1.5 格/tick 的包线时不吐，`/ylg info` 的“无解停火”增长 |
| 11 | 50 只羊驼 + 20 只幻翼 | 记录负载变化，并检查日志有无区域线程错误 |

## 已知限制

- **羊驼不会飞**：它只对范围内的幻翼吐口水；幻翼飞出 24/48 范围就不再打。想扩大范围改配置即可。
- **命中靠弹道解算**：目标在飞行途中改变方向仍会空发；这是抛体预测的固有限制。
  无解时插件会停火，不会为了观感强行空吐。
- **速度决定攻击包线**：`1.5` 是原版速度，但带重力后打不了太高；想覆盖常见空战高度建议 `2.5`–`3.0`。
- **多只羊驼可能打同一只幻翼**：各自独立选择最早可命中的目标。
- **`extra-spit` 模式**（只由插件发射、不用原版 AI）会改变观感，除非有特殊需求，建议保持 `hybrid`。
- **不处理跨世界/跨区域追踪**：离开范围即停手。

## 排查

| 现象 | 检查点 |
|---|---|
| 完全不吐 | 确认使用完整的发布包，`enabled` 是否为 true；`/ylg info` 里"上轮参战羊驼"是否为 0 |
| 参战数为 0 | 玩家 32 格内到底有没有羊驼（注意是**以玩家为中心**）；`only-tamed` 是否被改成 true |
| 有参战但不吐 | `combat.mode` 是否被改成 `vanilla-ai`；冷却是否被改得很大；`max-spits-per-second` 是否为 0 以外的极小值 |
| 投射物太多/卡 | 调大 `combat.extra-spit.cooldown-ticks`，或调小 `combat.max-spits-per-second`、`defense.max-llamas-per-player` |
| 打不到高空的幻翼 | 先看 `/ylg info` 的“无解停火”是否增长；提高 `combat.extra-spit.speed`（例如 `3.0`），或确认目标在 `target-radius-*` 内 |
| 明明在范围内却不吐 | `max-distance` 是否小于实际水平距离；`max-flight-ticks` 是否太小；`trajectory` 是否设成了不合适的高抛 |
| 记录的羊驼不是你想的 | `/ylg info` 看记录数；`data.yml` 里 key 是羊驼 UUID |

## 从源码构建

使用 JDK 21 和 Maven 3.9，按 Paper API 1.21.8 编译。仓库内的 [父 POM](parent/pom.xml) 管理编译和打包配置。

首次构建，请先将 [YinwuPluginLib 1.0.4](https://github.com/YinwuPotato/YinwuPluginLib) 和它的父 POM 安装到本地 Maven 仓库。已有对应版本时可直接执行第二组命令。

```bash
git clone --branch v1.0.4 --depth 1 https://github.com/YinwuPotato/YinwuPluginLib.git
cd YinwuPluginLib
mvn -N -f parent/pom.xml install
mvn clean install
cd ..

git clone --branch v1.1.1 --depth 1 https://github.com/YinwuPotato/YinwuLlamaGuard.git
cd YinwuLlamaGuard
mvn clean package
```

生成的文件为 `target/YinwuLlamaGuard-1.1.1.jar`。请使用完整 JAR，`original-` 开头的文件不包含运行库。

## 相关链接

- 组织：[github.com/YinwuPotato](https://github.com/YinwuPotato)
- 构建依赖：[YinwuPluginLib](https://github.com/YinwuPotato/YinwuPluginLib)
- 作者：Qumingjam

## 许可证

本项目采用 [GNU LGPL v3](LICENSE)。配套的 GNU GPL v3 全文见 [COPYING](COPYING)。
