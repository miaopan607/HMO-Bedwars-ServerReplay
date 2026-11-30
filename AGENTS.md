# 仓库开发规范

## 项目与代码入口

- `HMO-Bedwars-ServerReplay` 是面向 `HMO-Bedwars` 的独立 1.8.8 插件，仅支持 Spigot / Paper / PandaSpigot `1.8.8-R0.1-SNAPSHOT`（NMS `v1_8_R3`，Protocol 47）。
- `BedWarsServerReplayPlugin.java`：插件入口，负责环境校验、配置加载、启动异步崩溃恢复/过期清理及关服安全收尾。
- `manager/ReplayManager.java`、`manager/BedWarsEventListener.java`：按竞技场世界管理活跃录制器，监听 `HMO-Bedwars` 对局生命周期与书签事件。
- `recorder/ArenaReplayRecorder.java`、`recorder/SpectatorScoreboardSynth.java`：单局全局旁观者录制器、全图区块快照与中立旁观者计分板合成。
- `nms/*`：`v1_8_R3` 原生协议编码（`PacketSerializer18`）、虚拟观察者（`ReplayCameraEntity` / `ReplayPlayerConnection`）、实体追踪注入（`EntityTrackerBridge`）、全局世界监听（`ArenaWorldAccess`）及只读去重 Netty 广播采集（`ArenaBroadcastTap`）。
- `io/*`：`.mcpr` 单线程异步写入与原子打包（`McprAsyncWriter`）、ReplayMod 元数据/书签模型、启动崩溃恢复与过期清理。

## 修改约定

- 沿用现有包名 `com.andrei1058.bedwars.serverreplay.*`、四空格缩进和邻近代码风格，添加简洁必要的中文注释。
- 保持与 `HMO-Bedwars` 主插件解耦，仅依赖 `bedwars-api` 公共接口，不侵入主插件内部实现。
- 虚拟观察者 `ReplayCameraEntity` 严禁注册进 `PlayerList.players`、`World.players` 或 `Bukkit` 在线玩家列表，避免干扰对局统计、旁观逻辑及 GrimAC 反作弊。
- 兼容原生 Spigot 与 PandaSpigot/Paper：操作 `EntityTrackerEntry` 追踪集合必须经过 `EntityTrackerBridge`（适配 `trackedPlayerMap`），切勿直接调用 `trackedPlayers.add(...)`。
- 线程安全铁律：
  - 世界、区块、实体、玩家与 `EntityTracker` / `IWorldAccess` 挂载/卸载必须在 Bukkit 主线程执行。
  - NMS `Packet` 必须在捕获瞬间同步编码为不可变 `byte[]`，禁止将可变 NMS 数据包对象直接丢给异步写盘线程。
  - 磁盘写入、CRC32 计算、ZIP 打包、崩溃恢复与过期文件清理必须在异步线程执行。
- 1.8.8 区块协议注意：全空虚空区块（所有 `ChunkSection` 为空）不得发送 `groundUp=true` 的 `PacketPlayOutMapChunk`（`bitmask=0` 会被客户端当作卸载区块），须等该区块首次出现方块后再补发完整区块包。
- 任何退出路径（正常清场、竞技场重置/停用、世界卸载、手动停止、关服）都必须完整解除 `ArenaBroadcastTap`、`ArenaWorldAccess` 与 `EntityTrackerBridge` 中的虚拟观察者，防止内存泄漏或残留钩子。
- 未经要求不改变命令名、别名、权限节点（`bw.serverreplay.admin`）和已有 `config.yml` 键名。

## 构建与提交

使用 Java 11+ 和 Maven，优先离线构建；缺少本地依赖时去掉 `-o`：

```bash
mvn -o clean install -DskipTests
```

- 保留 `BED_WARS_SERVER_DIR` 构建钩子，自动将产物复制到目标服务器的 `plugins/update` 目录；未经要求不要绕过。
- 保持零额外运行时外部依赖（利用 Spigot 1.8.8 内置 Netty、Gson、NMS），避免无必要 shade。
- 默认不新增永久测试，不要测试。
- 未经要求，不重启真实服务器、不迁移或删除真实数据。
- 提交信息遵循 Conventional Commits：`type(scope): description`，描述使用中文。
