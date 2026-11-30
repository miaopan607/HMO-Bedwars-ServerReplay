# HMO-Bedwars-ServerReplay

面向 **HMO-Bedwars** 的独立服务端回放录制插件（Minecraft **1.8.8 / `v1_8_R3`**），参考 [ServerReplay](https://github.com/senseiwells/ServerReplay) 的服务端区块录制思路实现。

开启录制开关后，插件会在每一局 BedWars 比赛进入 `playing` 状态时自动启动一个虚拟全局旁观者录制器，将整局比赛录制成标准 [ReplayMod](https://www.replaymod.com/) `.mcpr` 文件（Protocol 47，`fileFormatVersion = 14`），支持在 1.8.9 ReplayMod 客户端中自由飞镜、纵览全局。

## 核心特性

- **全局旁观者视角**：不加入真实在线玩家列表，不干扰 BedWars 对局逻辑与 GrimAC 反作弊；突破服务端视距与实体追踪距离限制，全图玩家、商店 NPC、铁傀儡、蠹虫、末影龙、火球、TNT、掉落物与全息字完整可见。
- **全图区块无闪烁**：开局按竞技场关键坐标自动计算区块包围盒并附加外扩边距一次性下发，支持玩家向虚空搭桥时动态补发新区块，且录制期间永不发送卸载包。
- **零阻塞异步落盘**：数据包在捕获瞬间同步编码为不可变字节流，由单线程后台写入 `recording.tmcpr` 并实时计算 `CRC32`，对局清场/重置时原子打包为 `.mcpr`。
- **自动事件书签（`markers.json`）**：自动记录开局、拆床、最终击杀、队伍团灭、钻石/绿宝石升级、床自毁、末影龙降临及胜负节点。
- **中立旁观者计分板**：依据 BedWars 队伍状态合成无单人偏置的队伍配色与可选右侧状态栏。
- **崩溃恢复与过期清理**：服务器异常关闭时，下次启动自动扫描 `.staging/` 截断残帧并打包到 `recordings/recovered/`；支持按保留小时数定时清理旧录像。

## 运行要求

- **服务端**：Spigot / Paper / PandaSpigot **1.8.8（`v1_8_R3`）**
- **Java**：Java 11+
- **前置插件**：`HMO-Bedwars`（同版本）

## 构建与安装

先在 `HMO-Bedwars` 主仓库安装公共 API 到本地 Maven 仓库：

```bash
mvn -o clean install -DskipTests
```

随后在本目录执行离线构建（缺少本地依赖时去掉 `-o`）：

```bash
mvn -o clean install -DskipTests
```

- 构建产物：`target/HMO-Bedwars-ServerReplay-0.2.5-beta.jar`（无额外外部运行时依赖）。
- 若已设置环境变量 `BED_WARS_SERVER_DIR`，构建钩子会自动将 JAR 复制到 `$BED_WARS_SERVER_DIR/plugins/update/`。
- **首次安装**请手动将 JAR 放入服务器的 `plugins/` 目录后重启（后续重构建可直接通过 `plugins/update/` 覆盖更新）。

## 命令与权限

主命令为 `/serverreplay`，提供别名 `/bwrec`、`/sr`；所需权限为 `bw.serverreplay.admin`（默认 `op`）。

| 命令 | 说明 |
|---|---|
| `/serverreplay on` | 开启自动按局 `.mcpr` 录制并保存到 `config.yml` |
| `/serverreplay off` | 关闭自动录制（不影响已开始的当前对局） |
| `/serverreplay toggle` | 切换自动录制开关 |
| `/serverreplay status` | 查看开关状态、录像目录、最近保存记录与所有活跃录制详情 |
| `/serverreplay stop <竞技场名\|all> [true\|false]` | 手动停止指定或全部活跃录制，末尾参数控制是否保存（默认 `true`） |
| `/serverreplay reload` | 热重载 `config.yml` |

## 配置说明

首次启动会生成 `plugins/HMO-Bedwars-ServerReplay/config.yml`，主要配置如下：

- `enabled`：是否开启自动按局录制（默认 `false`）。
- `notify-admins`：是否向有权限的在线管理员和控制台播报开始/保存/异常通知。
- `storage.*`：录像目录（`recordings-dir`）、文件名模板（`file-name-pattern`）、最大时长/原始体积保护、崩溃恢复（`recover-unsaved-replays`）与过期清理小时数（`delete-replays-after-hours`）。
- `recording.*`：服务器显示名、`mc-version`（默认 `"1.8.9"` 适配 1.8.9 ReplayMod 客户端）、区块外扩边距（`chunk-padding`）、最大区块半径（`max-chunk-radius`）、固定日光时间（`fixed-daylight-cycle`）、隐藏已淘汰/复活中旁观者（`hide-spectators`）、中立侧边栏（`record-sidebar`）与时间轴书签开关。
- `filters.*`：按需屏蔽聊天、ActionBar、Title、音效、粒子、爆炸方块数组优化，以及聊天/标题采集策略（`reference` / `broadcast` / `none`）。

## 客户端回放

对局结束后，录像默认保存在：

```text
plugins/HMO-Bedwars-ServerReplay/recordings/<竞技场名>/<日期时间>_<竞技场名>.mcpr
```

将 `.mcpr` 文件放入 Minecraft **1.8.9**（安装 ReplayMod）客户端的 `replay_recordings/` 目录即可打开观看。

## 目录结构

- `com.andrei1058.bedwars.serverreplay`：插件主类入口
- `config`：强类型配置加载与持久化
- `command`：`/serverreplay` 命令执行与 Tab 补全
- `manager`：对局录制调度器与 `HMO-Bedwars` / Bukkit 事件监听
- `recorder`：单局全局旁观者录制器与中立计分板合成器
- `nms`：1.8.8 协议编码器、虚拟观察者、`EntityTracker` 桥接、`IWorldAccess` 世界钩子与只读去重 Netty 旁路监听
- `io`：`.mcpr` 异步写入打包、`metaData.json` / `markers.json` 模型、崩溃恢复与过期清理

## 致谢与许可证

- 录制架构参考了 [senseiwells/ServerReplay](https://github.com/senseiwells/ServerReplay)。
- 本项目基于 [MIT License](LICENSE) 开源。
