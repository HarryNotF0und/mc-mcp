# 模组 <-> Bridge 协议规范

本文件是协议的唯一权威来源。修改协议时必须同时更新本文件、模组端（`mod/`）和 bridge 端（`bridge/`）。

## 传输与认证

- WebSocket，模组默认监听 `ws://127.0.0.1:25580`（`config/mcmcp.json` 中的 `host` / `port`）。
- 模组随服务器启动（`SERVER_STARTED`）开启监听，随服务器关闭（`SERVER_STOPPING`）停止。单人游戏中即"进入世界时开启，退出世界时关闭"。
- 连接后第一条消息必须是 `auth` 请求，否则模组返回 `-32001` 错误并关闭连接（close code 1008）。
- 消息格式为 JSON-RPC 2.0，每条 WebSocket 文本帧一条消息，不使用批量请求。

### 连接发现文件（D33）

- 端口开始监听后，模组写入 `~/.mcmcp/connection.json`（Windows 为 `%USERPROFILE%\.mcmcp\connection.json`），先写临时文件再原子替换：
  `{"format": "mcmcp.connection/1", "url": "ws://127.0.0.1:25580", "token": "...", "gameDir": "...", "pid": 1234}`。
  `host` 为 `0.0.0.0` / `::` / 空时，`url` 用 `127.0.0.1`。
- 服务器关闭时，若文件中的 `token` 仍是本服务器的，则删除该文件（被另一个游戏覆盖时不删）。
- `config/mcmcp.json` 的 `publishConnectionFile: false` 关闭此行为。GameTest 不监听端口，也不写此文件。
- bridge：未设置 `MCMCP_TOKEN` 时，每次（重新）连接都读取该文件（路径可用 `MCMCP_CONNECTION_FILE` 覆盖），用其中的 `token`；未设置 `MCMCP_URL` 时也用其中的 `url`。设置了 `MCMCP_TOKEN` 则完全不读该文件。

## 消息

请求：

```json
{"jsonrpc":"2.0","id":1,"method":"world.getInfo","params":{}}
```

成功响应：`{"jsonrpc":"2.0","id":1,"result":{...}}`

错误响应：`{"jsonrpc":"2.0","id":1,"error":{"code":1001,"message":"...","data":{...}}}`（`data` 可选）

服务端推送（无 `id`）：`{"jsonrpc":"2.0","method":"job.finished","params":{...}}`，发给所有已认证的连接：

- `job.progress`：运行中的任务约每秒一次，params 为任务对象（见下文"任务对象"）。
- `job.finished`：任务结束（`done` / `failed` / `cancelled`）时一次，params 为任务对象。
- `log`：保留，阶段 3 起用于脚本输出。

`params` 省略时视为 `{}`。

## 错误码

| code | 含义 |
|---|---|
| `-32700` | JSON 解析失败 |
| `-32600` | 请求格式错误（例如缺少 `method`） |
| `-32601` | 未知方法 |
| `-32602` | 参数错误 |
| `-32603` | 模组内部错误 |
| `-32001` | 未认证或 token 错误 |
| `1001` | 区域超出白名单 |
| `1002` | 体积超出上限 |
| `1003` | 未知方块 ID 或方块状态 |
| `1004` | 区块未加载 |
| `1005` | 任务不存在 |
| `1006` | 脚本执行错误（`data` 附带行号和消息） |
| `1007` | 建筑方案校验未通过（`data` 为校验结果），见 `arch.validate` |

## 数据约定

- 坐标：整数世界坐标数组 `[x, y, z]`，y 向上；北为 -z，东为 +x。
- 区域：`{"min":[x,y,z],"max":[x,y,z]}`，两端都包含；两个角的顺序任意，模组会归一化。
- 维度：参数 `dimension`，带命名空间的 ID，默认 `minecraft:overworld`。
- 方块：游戏原生方块状态字符串，例如 `minecraft:oak_stairs[facing=north,half=bottom]`；未写的属性取默认值。整个字符串必须是一个方块，多余文本报 `1003`。
- 图案（需要服务器装有 WorldEdit）：`world.fillRegion` 的 `block` 与脚本 `b.*` 的方块参数也可以是 WorldEdit 图案，例如 `50%minecraft:stone,50%minecraft:andesite`。图案逐块求值，每个结果都过黑名单检查；执行中遇到黑名单方块时任务 `failed`。
- `loadChunks`（读写方法通用，默认 `false`）：为 `false` 时区域内有未加载区块则返回 `1004`；为 `true` 时同步加载（必要时生成）这些区块。
- 脚本、蓝图和建筑的稀疏方块列表只检查/加载实际涉及的区块，包围盒中未修改的空白区不会被自动加载。区域扫描/填充仍覆盖整个请求区域。
- 分层格式（感知输出与阶段 3 蓝图输入共用）：

```json
{
  "origin": [100, 64, 200],
  "size": [5, 3, 5],
  "palette": { ".": "minecraft:air", "S": "minecraft:stone_bricks" },
  "layers": [["SSSSS", "S...S", "S...S", "S...S", "SSSSS"], ...]
}
```

`layers[i]` 对应 `y = origin.y + i`；每层第 `j` 个字符串对应 `z = origin.z + j`；其中第 `k` 个字符对应 `x = origin.x + k`。空气固定为 `.`；其他方块状态按出现次数从多到少分配字符，优先用名称各单词首字母（大写再小写），然后是名称中的其他字母、其余字母、数字、符号。

## 安全限制（`config/mcmcp.json`）

- `allowedRegions`：写操作的整个区域必须落在同一维度的某个允许区域内，否则 `1001`。列表为空则禁止一切写操作。读操作不受此限制。
- `maxVolumePerOp`（默认 262144）：单次写操作或 `getAreaSummary` 的体积上限，超出返回 `1002`。
- `blockBlacklist`：写入这些方块返回 `1003`。
- 所有区域的 y 必须在维度建筑高度内，否则 `-32602`。

## 写入语义

- 所有写操作进入任务队列，按提交顺序逐个执行，每 tick 最多处理 `blocksPerTick`（默认 2000）个方块。
- 写入不触发方块更新（沙子不下落、红石不响应、水不流入），也不改变区域外的任何方块。
- 同一任务内放置的方块之间会互相更新形状（栅栏、墙、玻璃板相连，楼梯拐角），放置的方块也会根据已有邻居计算形状；但区域外的邻居不会改变。
- 被替换的容器内容不掉落。
- 每个写任务生成一个 ChangeSet，记录每个方块修改前后的状态与方块实体 NBT，可撤销。

## 任务对象

```json
{
  "jobId": 3, "kind": "fillRegion", "description": "fill hollow 7x5x7 at 100, 64, 200 with minecraft:stone_bricks",
  "state": "done", "done": 245, "total": 245, "elapsedMs": 12,
  "changed": 170, "changeSetId": 2
}
```

- `state`：`queued` / `running` / `done` / `failed` / `cancelled`。
- `changed`：实际写入的记录条数（与原状态相同的方块会跳过）。仅写任务有此字段。
- `changeSetId`：仅在有修改时出现；撤销/重做任务还会带 `changeSetDescription`。
- `error`：仅 `failed` 时出现。
- `warning`：游戏暂停时，提交的任务对象和未结束任务的 `job.status` 会带上提示文字。
- 模组保留最近 100 个已结束的任务。

## 方法

### `auth`

连接后的第一条消息。

- params：`{"token": string}`
- result：`{"ok": true}`
- 错误：`-32001`（token 错误，随后断开）

### `system.ping`

在网络线程上直接响应，不等待服务器 tick。

- params：`{}`
- result：

```json
{"pong": true, "modVersion": "0.1.0", "serverTimeMs": 1760000000000}
```

### `world.getInfo`

在服务器主线程执行。

- params：`{}`
- result：

```json
{
  "minecraftVersion": "1.21.1",
  "modVersion": "0.1.0",
  "dedicated": false,
  "dimensions": ["minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"],
  "players": [
    {"name": "Dev", "uuid": "…", "dimension": "minecraft:overworld", "pos": [12, 64, -5]}
  ],
  "gameTime": 123456,
  "dayTime": 6000,
  "difficulty": "normal"
}
```

`gameTime` / `dayTime` 取自主世界，单位为 tick。`difficulty` 为 `peaceful` / `easy` / `normal` / `hard`。`mspt` 为最近 100 tick 的平均 tick 耗时（毫秒），≥ 50 表示服务器卡顿。`paused` 为 `true` 表示单人游戏已暂停（暂停菜单打开或窗口失焦），此时任务不推进。

### `world.getPlayerState`

- params：`{"name"?: string}`，省略时取第一个在线玩家。
- result：

```json
{
  "name": "Dev", "dimension": "minecraft:overworld",
  "pos": [12.5, 64.0, -4.3], "blockPos": [12, 64, -5],
  "yaw": 90.0, "pitch": 15.5, "facing": "west", "gameMode": "creative",
  "health": 20.0, "food": 20,
  "mainHand": {"item": "minecraft:stone", "count": 64}, "offHand": {"item": "minecraft:air", "count": 0},
  "lookingAt": {"pos": [9, 63, -5], "face": "up", "block": "minecraft:grass_block[snowy=false]"}
}
```

`lookingAt` 为准星指向的方块（64 格内），没有则省略。错误：`-32602`（玩家不在线 / 无人在线）。

### `world.getBlock`

- params：`{"pos": [x,y,z], "dimension"?, "loadChunks"?}`
- result：`{"pos": [x,y,z], "block": "minecraft:chest[facing=north,type=single,waterlogged=false]", "nbt"?: "{Items:[...]}"}`（`nbt` 为 SNBT 字符串，仅方块实体有）

### `world.getAreaSummary`

- params：`{"region": {...}, "top"?: 10, "dimension"?, "loadChunks"?}`；体积上限 `maxVolumePerOp`。
- result：

```json
{
  "region": {...}, "volume": 4096, "air": 2000,
  "blocks": [{"block": "minecraft:stone", "count": 1500}, ...],
  "otherBlocks": 12,
  "heightmap": {"step": 1, "originXZ": [0, 0], "layout": "...", "rows": [[64, 64, 65], ...]},
  "fluids": {"water": {"count": 30, "sources": 20, "sample": [[1,62,3], ...]}, "lava": {"count": 0, "sources": 0}},
  "entities": {"total": 2, "list": [{"type": "minecraft:cow", "pos": [3,64,4]}, {"type": "minecraft:player", "name": "Dev", "pos": [...]}]}
}
```

- `blocks`：前 `top` 种非空气方块（按方块，不区分状态）；其余合计在 `otherBlocks`。
- `heightmap.rows[j][k]`：`x = originXZ[0] + k*step`、`z = originXZ[1] + j*step` 处最高非空气方块的 y，与区域的 y 范围无关；网格最多 32 × 32。
- `fluids.*.sample`：最多 32 个位置（按扫描顺序，自下而上）。
- `entities.list`：最多 50 个；玩家和有自定义名字的实体带 `name`。

### `world.getLayerSlices`

- params：`{"region": {...}, "dimension"?, "loadChunks"?}`；每个轴最多 32 格，超出返回 `1002`。
- result：分层格式（见"数据约定"）。

### `world.placeBlocks`

- params：`{"blocks": [[x,y,z,"block"] | {"pos":[x,y,z],"block":"..."}, ...], "dimension"?, "loadChunks"?}`；1–4096 项。
- 每个位置都要通过白名单检查。同一位置出现多次时按顺序执行。
- result：任务对象（`state` 为 `queued`）。

### `world.fillRegion`

- params：`{"region": {...}, "block": "...", "mode"?: "solid" | "hollow" | "outline", "dimension"?, "loadChunks"?}`
  - `solid`（默认）：全部填充。
  - `hollow`：外壳填充，内部设为空气。
  - `outline`：只填外壳，内部不动。
- 执行顺序：自下而上（y），再 z，再 x。
- result：任务对象。

### `world.clearRegion`

- params：`{"region": {...}, "dimension"?, "loadChunks"?}`，等同于用 `minecraft:air` 实心填充。
- result：任务对象。

### `job.status`

- params：`{"jobId"?: int}`
- result：带 `jobId` 时返回该任务对象，否则返回 `{"jobs": [任务对象, ...]}`（按提交顺序）。错误：`1005`。

### `job.cancel`

并行的假玩家任务在未开始时取消也会立刻释放 busy 状态，并从执行列表移除，不会在后续 tick 继续运行。

- params：`{"jobId": int}`
- 排队中的任务直接取消；运行中的任务停止，已写入的部分作为一个 ChangeSet 记入历史，可撤销。已结束的任务不受影响。
- result：任务对象。错误：`1005`。

### `history.list`

- params：`{}`
- result：`{"undo": [ChangeSet, ...], "redo": [ChangeSet, ...]}`，最近的在前；ChangeSet 为 `{"id", "description", "dimension", "blocks", "bounds": {...}, "createdAt"}`。

### `history.undo` / `history.redo`

- params：`{}`
- 作为任务进入队列；任务**开始执行时**才选取要撤销/重做的 ChangeSet，所以排在某个写任务后面的 undo 撤销的就是那个写任务。
- 撤销按记录的逆序精确恢复修改前的方块状态和 NBT；重做按顺序恢复修改后的状态。新的写操作会清空重做栈。最多保留 `historySize`（默认 50）个 ChangeSet；历史只保存在内存中，服务器关闭后清空。
- 无可撤销/重做内容时任务以 `failed` 结束，`error` 为 `nothing to undo` / `nothing to redo`。
- result：任务对象。

### `build.runScript`

在独立的脚本线程上用 Rhino 执行 JavaScript（API 见 `docs/script-api.md`），完成后回到主线程把结果作为一个写任务提交。

- params：`{"source": string, "origin": [x,y,z], "dryRun"?: false, "dimension"?, "loadChunks"?}`
- 脚本内坐标相对于 `origin`。`b.get` 读取世界时，每个区块第一次读取会在主线程复制该区块的方块调色板。
- 限制：`scriptTimeoutMs`（默认 5000）、最多 `maxVolumePerOp` 个方块、`ClassShutter` 拒绝所有 Java 类、不提供 LiveConnect；循环体内的 `const` 在执行前被拒绝（见 decisions D11）。
- result：
  - `dryRun = true`：`{"dryRun": true, "blocks": n, "bounds": {...}, "counts": [{"block","count"}...], "otherStates"?, "logs": [...], "scriptMs": n}`（`counts` 按方块状态统计，前 20 种）。
  - 否则：任务对象，另带 `"script": {同上统计}`。
- 错误：`1006`，`data` 为 `{"line"?: n, "message": string, "logs"?: [...]}`；结果超出白名单/体积/黑名单时为 `1001` / `1002` / `1003`；脚本未产生任何方块时 `-32602`。

### `build.placeBlueprint`

- params：`{"blueprint"?: 分层格式 | "name"?: string | "schematic"?: string, "origin"?: [x,y,z], "rotation"?: 0|90|180|270, "mirror"?: "none"|"x"|"z", "skipAir"?: false, "dryRun"?: false, "dimension"?, "loadChunks"?}`
  - `blueprint`、`name`（`build.saveRegionAsBlueprint` 保存的名字）、`schematic`（WorldEdit 原理图目录中的文件名，可省略扩展名；需要 WorldEdit）三选一。
  - `origin` 默认取蓝图自带的 `origin`；放置后变换后包围盒的最小角落在 `origin`。
  - 先镜像再旋转。`rotation` 为俯视顺时针（90 度时北变东）：`(x, z) -> (sz-1-z, x)`；180：`(sx-1-x, sz-1-z)`；270：`(z, sx-1-x)`。`mirror: "x"` 翻转 x（东西互换），`"z"` 翻转 z（南北互换）。
  - 方块状态用游戏的 `BlockState.mirror/rotate` 同步变换（`facing`、`axis`、`rotation`、铁轨形状等）。
  - `skipAir = true` 时不放置蓝图中的空气。
- result：`dryRun` 时为统计信息（同 `runScript` 的统计，无 `logs`），否则为任务对象。
- 错误：`-32602`（格式错误：调色板键不是单字符、行长度不一致、未知字符、`size` 不符、名字不存在等）、`1003`、`1001`、`1002`、`1004`。

### `build.saveRegionAsBlueprint`

- params：`{"region": {...}, "name"?: string, "format"?: "json" | "schem", "dimension"?, "loadChunks"?}`；体积上限 `maxVolumePerOp`。
- `format: "schem"`（需要 WorldEdit 和 `name`）：写出 Sponge v3 原理图到 WorldEdit 原理图目录，result 为 `{"schematic": 文件名, "path", "size"}`。
- 无 `name`：result 为分层格式（`origin` 为区域最小角）。
- 有 `name`（`[a-z0-9_-]{1,64}`）：保存到 `<游戏目录>/mcmcp/blueprints/<name>.json`，result 为 `{"name", "path", "origin", "size", "paletteSize"}`。
- 方块实体 NBT 不导出。

### `build.preview`

只向该维度内所有玩家发送方块更新包（`ClientboundSectionBlocksUpdatePacket`，每个区块 section 一个），世界本身不变。客户端重新加载区块后看到的是原始世界。

- params：与 `build.runScript`（有 `source` 时）或 `build.placeBlueprint`（否则）相同，不含 `dryRun`。
- 预览前执行与真实写入相同的检查（`1001` / `1002` / `1003` / `1004`）。
- 最多同时保留 5 个预览，超出时最旧的自动丢弃（向客户端恢复原方块）。
- 重叠位置以最近创建的活动预览为准；丢弃/更新旧预览不会抹掉其上方仍有效的预览。
- 之后加入的玩家看不到预览。
- result：`{"previewId": n, "players": n, ...统计信息}`（统计同 `dryRun`）。

### `build.confirmPreview`

确认会重新校验当前条件，但使用已经预览的方块列表；预览之后的地形变化不会偷偷增加地基或清理范围。

- params：`{"previewId": n, "ignoreValidation"?: false}`
- 把预览的方块作为一个写任务真正放置（一个 ChangeSet）。
- 建筑方案的校验有错误时返回 `1007`（`data` 为校验结果），需先修改预览；显式传 `ignoreValidation: true` 可覆盖建筑校验，但不能覆盖区域、体积、高度、区块限制。
- 确认失败时预览仍然有效，可修改或重试。只有成功提交任务后才移除预览。
- result：任务对象。错误：`-32602`（预览不存在）、`1007`、以及写入安全检查的错误码。

### `build.discardPreview`

- params：`{"previewId": n}`
- 向客户端重新发送这些位置的真实方块。
- result：`{"discarded": true}`。错误：`-32602`。

### `view.screenshot`

仅当游戏客户端与服务器在同一进程（单人游戏 / 开放局域网的主机）时可用，否则返回 `-32603`。在渲染线程把世界（不含 HUD、手、方块选框）渲染到主帧缓冲后截取。

- params：`{"pos"?: [x,y,z], "lookAt"?: [x,y,z], "yaw"?: deg, "pitch"?: deg, "width"?: 854, "height"?: 480, "fov"?: 70, "daylight"?: true}`
  - `pos` 为相机（眼睛）位置，可为小数；省略时取第一个玩家的眼睛位置，且 `yaw`/`pitch` 默认取该玩家的朝向。
  - `yaw`：0 朝南（+z），90 朝西，180 朝北，270 朝东；`pitch` 正值向下。`lookAt` 优先于 `yaw`/`pitch`。
  - 分辨率最大 1920 × 1080，`fov` 30–110。
  - `daylight`：渲染时把客户端的时间临时设为正午（只影响这次渲染，服务器时间不变）。
- 只绘制客户端已加载的区块（玩家渲染距离内）。预览的假方块可见。
- result：`{"width", "height", "shots": [{"label": "screenshot", "pos", "yaw", "pitch", "png": base64}]}`

### `view.orbitShots`

- params：`{"region": {...}, "count"?: 4, "pitch"?: 30, "distance"?, "width"?, "height"?, "fov"?, "daylight"?}`；`count` 1–8。
- 相机围绕区域中心等角度分布、俯角 `pitch`，默认距离使整个包围盒落在视野内。`count = 4` 时依次为 `from north` / `from east` / `from south` / `from west`。
- result：同 `view.screenshot`，`shots` 有 `count` 项。

### `build.listBlueprints`

- params：`{}`
- result：`{"blueprints": [名字...], "schematics"?: [文件名...], "worldEdit": bool}`（`schematics` 仅在装有 WorldEdit 时出现）。

`world.getInfo` 在装有 WorldEdit 时额外返回 `"worldEdit": 版本号`。

## 具身模式（阶段 5）：`agent.*`

假玩家（`AgentPlayer`，带假网络连接的 `ServerPlayer`）像普通玩家一样加入游戏：可见、受伤、拾取物品、背包按玩家数据保存。所有方法都接受 `agent`（名字，默认 `"Agent"`）。耗时动作作为**并行任务**运行（与建造队列并行，不占方块预算），返回任务对象，可用 `job.status` / `job.cancel`，结束时推送 `job.finished`；每个假玩家同一时间只能有一个任务（否则 `-32602`）。任务对象额外带 `agent`、`agentPos` 和 `result`（动作结果，见各方法）。

失败原因写在任务的 `error` 中，例如：`no path to ...`、`could not reach ...: stuck ...`、`agent died at ... (原因); agent_spawn brings it back`、`agent left the game`、`timed out after N s`。

假玩家不受 `allowedRegions` 限制（它和真实玩家一样只能做生存模式能做的事），但放置仍检查方块黑名单。

| 方法 | params | 说明 |
|---|---|---|
| `agent.spawn` | `{agent?, pos?: [x,y,z], dimension?, gameMode?: "survival"}` | 生成；已存在则移动到 `pos`；死亡状态则以同名复活（原版死后玩家实体留在玩家列表中、20 tick 后从世界移除；复活时把它移出再重新加入，满血满饱食）。未给 `pos` 时：复活且睡过床的回到床边，否则出现在第一个真实玩家旁边。位置会移到附近安全的站立点（先向下找地面，再向上；默认位置不算树冠）。返回状态。名字 3–16 位字母数字下划线，不能与在线真实玩家重名。 |
| `agent.despawn` | `{agent?}` | 离开游戏（背包保存）。 |
| `agent.getState` | `{agent?}` | `{agent, dimension, pos, blockPos, dead, health, food, gameMode, mainHand, inventory: [{item,count}]（只含主背包）, equipment: {slot: item}（盔甲与副手）, reflexes: {autoDefend, autoEat, eatBelow, stopJobsBelowHealth, doing?, kills?, lastGaveUp?}, recentEvents: ["Ns ago: ..."], lastDeath?: {cause, by, message, pos, dimension, keepInventory, recentEvents}, busyWithJob?}`。死亡时也可调用。其他 `agent.*` 方法在假玩家死亡时返回 `-32602`："agent X is dead (死因 at 位置); agent_spawn brings it back"。 |
| `agent.goto` | `{agent?, pos, range?: 1, dig?: false}` | A* 寻路（加权 1.5）：行走、跳上 1 格、下落（3 格起，健康时更多：`3 + clamp((health−6)/2.5, 0, 5)`，满血 8 格）、开关木门和栅栏门（走过后关上）、穿过树叶（不需要 `dig`）；`dig` 时可挖穿方块，包括向下挖并掉进下面的空洞。门、栅栏门、活板门、床、工作台永远不挖。搜索未到达目标时走到离目标最近的点再重新规划（这类重新规划不计入失败次数），`result.partialPathTo`。任务 5 分钟超时。`result: {reached, blocksDug?, doorsOpened?}`；无路时错误包含 "closest reachable: x, y, z" 和当前可下落高度。 |
| `agent.mineBlock` | `{agent?, pos, dig?: true}` | 走到触及范围（4.5 格）内，用背包中最合适的工具按原版耗时挖掘。`result: {block, tool, ticks, warning?}`（无合适工具不掉落时给出警告）。 |
| `agent.collectItems` | `{agent?, radius?: 8, dig?: false}` | 走到附近掉落物处拾取；`dig` 时可挖出通往掉落物的路。`result.collected: {item: count}`、`unreachableItems?`。 |
| `agent.placeBlock` | `{agent?, pos, block}` | 像玩家一样放置：手持物品、潜行（不打开相邻的箱子或门），右键相邻方块的一个面，由物品自身的代码放置（消耗物品、床和门两格一起放、触发进度）。点击的面和朝向从各候选里挑出能得到所请求状态的那一个；仍有细节不同（例如门铰链）时把同一方块转成请求的状态。床头 / 上半部分会改为从床尾 / 下半部分放置；第二格必须可替换。立着的火把下面没有支撑时改放到相邻墙上。需要可替换的目标、相邻有实心方块可点击、方块能存活。 |
| `agent.craft` | `{agent?, item, count?: 1}` | 同步。按配方表合成直到产出 ≥ `count`；超过 2×2 的配方需要 4.5 格内有工作台。结果 `{item, crafted, have, warning?, inventory}`；缺料时 `-32602`，`data.inventory` 为当前背包。容器类返还物（桶）不返还。 |
| `agent.equip` | `{agent?, item, slot?: "mainhand"}` | 同步。`slot`：`mainhand` / `offhand` / `head` / `chest` / `legs` / `feet`。 |
| `agent.gather` | `{agent?, item, count?: 1, radius?: 24}` | 反复：找最近的、暴露在外、按战利品表（以背包最佳工具）会掉落该物品且当前工具能采集的方块 → 挖掘 → 拾取，直到背包中有 `count` 个。任务 20 分钟超时。`result: {item, have, gained, blocksMined}`（运行中也实时更新）。 |
| `agent.buildBlueprint` | 同 `build.placeBlueprint`（`blueprint` / `name` / `schematic`、`origin`、`rotation`、`mirror`），加 `agent?`、`clearAir?: false`、`fillBelow?: 方块`、`fillDepth?: 8 (≤16)` | 自下而上逐块放置（同 `agent.placeBlock`，床和门的第二半跟随第一半），挡路的方块先挖掉（包括床头 / 门上半所在格）。蓝图中的空气默认跳过；`clearAir` 时先自上而下挖掉蓝图空气处的方块（`result.cleared`）。`fillBelow` 时在蓝图每列最低方块下面往下填该方块直到地面（最多 `fillDepth` 格，`result.foundationBlocks`），计入材料检查。开始前检查材料：缺料时 `-32602`，`data.missing: [{item, missing}]`。`result: {placed, alreadyThere, errors?}`。 |


### 生存能力（v2）

| 方法 | params | 说明 |
|---|---|---|
| `agent.attack` | `{agent?, target?: "hostile", entityId?, count?: 1, radius?: 16, collect?: true}` | 任务。`target` 为实体类型 id（如 `minecraft:cow`）或 `"hostile"`（任意敌对生物）；`entityId`（来自 `agent.look`）指定单个实体。只选视线内的；寻路接近（目标移动时重新规划），在 3 格触及范围内按攻击冷却（≥ 0.95）用伤害最高的武器近战，靠近点燃的苦力怕时后退。不攻击玩家。完成后默认在 8 格内拾取掉落物。`result: {killed: [{type, at}], collected?, note?}`。单个目标 30 秒打不到就换下一个。 |
| `agent.eat` | `{agent?, item?, max?: 16}` | 任务。按原版方式吃（拿在手上使用，大多数食物 1.6 秒）直到饱食度 20、吃满 `max` 个或吃完。不指定 `item` 时只选没有副作用的食物（腐肉、蜘蛛眼、生鸡肉等除外），选补充量最接近缺口的。`result: {eaten, food, saturation, health, note?}`。 |
| `agent.sleep` | `{agent?, pos?}` | 任务。走到床边（`pos` 为任意半格，默认 16 格内最近的空床）并躺下（同时设置重生点），醒来时完成：`result: {bed, sleeping, woke, timeOfDay}`。白天（且无雷暴）、附近有怪物、床被占用、下界/末地会以原因失败。多人时要足够多的玩家睡觉夜晚才会过去；旁观模式的玩家（例如正在 `agent.watch` 的玩家）不计入。任务 3 分钟超时。 |
| `agent.container` | `{agent?, pos, action?: "list", items?, all?}` | 任务。走到容器触及范围内后 `list` / `deposit` / `withdraw`。容器：箱子（大箱子视为一个）、木桶、潜影盒、熔炉类、漏斗等方块实体容器。`items`：`[{item, count?}]` 或物品 id 字符串（不写数量 = 全部）；`all: true` 时存入除工具、武器、盔甲、食物外的全部，取出时取全部。`result: {moved: {item: n}, contents: [{slot,item,count}], inventory, short?, warning?}`。从熔炉产出槽取出时给予经验。 |
| `agent.smelt` | `{agent?, pos, item, count?: 1 (≤64), fuel?, wait?: true}` | 任务。熔炉 / 烟熏炉 / 高炉：先取走已完成的产出，放入原料和刚好够用的燃料（正在燃烧的剩余时间也计入；`wait` 期间燃料槽空了、火快灭了而原料还有时自动补燃料，`result.fuelAdded` 累计）（默认优先煤/木炭，否则燃烧时间最长的非工具燃料），`wait` 时等待并取出全部产出（含经验）。输入槽有别的物品、配方不适用、没有燃料时以原因失败。`result: {input, inserted, output, fuel?, fuelAdded?, seconds, smelted?, warning?}`。任务 15 分钟超时。 |
| `agent.useItem` | `{agent?, item?, pos?, face?: "up", entityId?, entity?, sneak?: false}` | 任务。像玩家右键：先把 `item` 拿到手上（默认手上的），走到触及范围内。给 `pos` 时对方块的 `face` 面使用（原版 `useItemOn`：锄头耕地、打火石、骨粉、种子、剪刀、拉杆等）；没有效果时用物品自身的射线（`useItem`：桶装水 / 岩浆、倒水、船等），会在该面（或流体表面）上找一个射线确实能照到的点去看，看不到时再走近（2.2 格内）一次。`entityId`（来自 `agent.look`）或 `entity`（类型，16 格内最近的，优先能繁殖的成年动物）时对实体使用（`interactOn`：喂食繁殖、剪羊毛、挤奶、拴绳、命名牌）。都没有时对空气使用。`result: {held, heldAfter, outcome, pos?, face?, blocks?: {before, after, frontBefore, frontAfter}, entity?}`。没有任何效果时失败并给出提示。任务 1 分钟超时。 |
| `agent.tunnel` | `{agent?, direction, length?: 8 (≤64), mode?: "level", fill?: true, mineOres?: true}` | 任务。从脚下沿 `direction`（东南西北）挖 1×2 的直隧道（`level`），或每步下 / 上一格的阶梯（`down` / `up`），每步用最好的工具挖开、走进去；沙砾掉下来就再挖。地面有洞时（`fill`）用背包里的圆石、圆石深板岩、泥土、下界岩等填上。即将挖开的格子或其相邻格有水 / 岩浆、洞填不上、方块挖不动时提前结束（不算失败），`stopped` 说明原因。`mineOres` 时每步把身体周围（当前与下一步的脚、头、头上一格）相邻的矿挖掉（走已挖好的隧道往回时也一样），挖掉后继续检查相邻的同矿脉（在触及范围内），并在 4 格内捡掉落物；脚下踩着的、相邻有水 / 岩浆的、背包里没有能采集它的镐的、够不着的不挖，`oresSeen[].left` 说明原因。`result: {steps, blocksDug, floorFilled?, pos, stopped?, oresMined?: {block: count}, oresSeen: [{block, pos, left?}]}`（`oresSeen` 只列还在的矿）。超时 60 秒 + 每步 30 秒。 |
| `agent.look` | `{agent?, radius?: 16 (4–32), blocks?: [id...]}` | 同步。假玩家自己能看到的（无透视）：`self {blockPos, facing, health, food, standingOn, inWater, light, skyLight, biome}`、`world {timeOfDay, day, raining, thundering}`、`entities`（视线内，近到远：`{id, type, pos, distance, health?, hostile?, targetingAgent?, item?, count?, name?}`，掉落物最多 12 个）、`threats`（实体 id）、`blocks`（至少一面暴露且从眼睛的射线确实能照到的方块，按类型：`{block, visible, nearest: [[x,y,z]...]（最多 6 个）, more?}`；默认报告矿石、原木、床、工作台、熔炉、箱子、木桶、水源、岩浆、沙、砂砾、黏土、甘蔗、小麦、甜浆果；`blocks` 指定时只报告这些）、`around`（东南西北相邻格：`flat` / `step up (...)` / `wall (...)` / `drop N` / `fluid (...)`）。每种方块最多做 256 次射线检测、最多计 64 个，此时带 `more: true`。 |
| `agent.setReflexes` | `{agent?, autoDefend?, autoEat?, eatBelow?, stopJobsBelowHealth?}` | 同步。按名字保存（复活后保留，随假玩家名单一起在服务器重启后恢复；从未设置时默认：都开启，`eatBelow` 14，`stopJobsBelowHealth` 6）。返回设置。 |
| `agent.watch` | `{agent?, player?, stop?: false}` | 同步。`stop` 时若该玩家不是由 `agent.watch` 开始观看、但处于旁观模式，则恢复其上一个游戏模式（`getPreviousGameModeForPlayer`，没有则服务器默认模式，仍是旁观则生存），并移到当前位置附近的安全站立点，`restored: true`；不是旁观模式则 `restored: false`。其余：把真实玩家（默认第一个非假玩家；也可以是另一个假玩家）切换为旁观模式并附身到假玩家视角（原版 `setCamera`，与 `/spectate` 相同），记录原游戏模式和位置。`stop: true` 恢复游戏模式和位置，`result.restored` 表示之前是否在观察。玩家按 Shift 只离开视角，仍是旁观模式，需要 `stop` 恢复。服务器重启后不会自动恢复。返回 `{player, watching, note}`。 |

**反射（reflexes）**：每个 tick 在假玩家自身更新之前执行，仅生存/冒险模式、未睡觉时生效。`autoDefend` 还包括躲避：6 格内有苦力怕正在点燃时（即使之前放弃了它）朝远离方向跑（直线不通时最多转 90°），直到它停止点燃且距离 ≥ 4 或距离 > 9；放弃一个能看到假玩家的远程怪（骷髅等）后跑到它看不见的地方（最多 6 秒）。远程怪从 4 格外射中不会取消对它的忽略。`autoEat` 除饱食度 ≤ `eatBelow` 外，受伤且饱食度 < 18（无法自然回血）时也吃。

**观看画面（模组 → 客户端，Fabric 自定义包 `mcmcp:agent_view`）**：服务器每 4 tick 给"相机实体是假玩家"的真实玩家（`agent.watch` 或原版 `/spectate`）发送一次 `{entityId, name, health, maxHealth, food, selected, items[41]（0–8 快捷栏、9–35 背包、36–39 盔甲脚→头、40 副手）, job（任务描述，有 `result.step` 时附上）, activity: [{seq, text（Component，可翻译）}]（最近 12 条）}`。客户端没装本模组时不发送（`canSend`）。活动记录：任务开始 / 完成 / 失败、合成（产物与用料）、放入 / 取出容器（含熔炉放料、取产出）、装备、右键使用，以及所有事件（灰色）。客户端 HUD：左上角"正在观看 / 正在做"和最近 8 条动态（含客户端比较背包得出的 "+4 橡木木板 −1 橡木原木"），15 秒淡出；底部假玩家的快捷栏（选中格）、副手、生命、饱食；右侧完整背包与盔甲（默认显示，按键 I 切换，可在按键设置里改）。

**持久化**：服务器停止时把在线假玩家的名字、游戏模式和反射设置写入世界目录 `mcmcp-agents.json`（位置、背包、生命等由原版玩家存档保存）；下次启动时自动以原名重新加入（死着的会复活，睡过床的回到床边），事件记录 "back after the server restarted"。`agent.despawn` 的不会回来。

**耐久**：`agent.getState.durability: [{item, usesLeft, max}]` 列出背包、盔甲、副手中有耐久的物品；剩余 ≤ 10%（3–10 次）时记录事件 "... is almost worn out"。

**寻路与水**：脚下是水、头部在水面上的格子可以走（浅水涉水，深水表面游泳，代价更高）；头不会进水，不潜水。

**采集随机掉落**：`agent.gather` 判断方块是否掉落目标物品时把战利品表掷 48 次（草丛掉小麦种子只有 1/8）。
- `autoDefend`：8 格内、视线内、正把假玩家当目标（`Mob.getTarget()`）或 10 秒内打过它的生物（非玩家），选最近的，换上伤害最高的武器，直线靠近（不走向坠落或危险方块）并按冷却攻击；目标死亡计入 `reflexes.kills`。放弃条件：失去视线 2 秒、或 8 秒内既没打中也不在触及范围内、或距离超过 12 格；放弃的生物 30 秒内不再理会（除非它又打中假玩家），记入 `reflexes.lastGaveUp`。
- `autoEat`：饱食度 ≤ `eatBelow`，或生命值 ≤ 一半且饱食度 < 20 时，吃无副作用的食物（饱食度 ≤ 6 时也吃有副作用的）。战斗优先，战斗开始时打断进食。
- 反射在行动时（`reflexes.doing`），假玩家当前的任务暂停（不推进、不计时），反射结束后继续。
- 低血量保护：任务运行中若生命值 ≤ `stopJobsBelowHealth` 且 6 格内有能看见它的敌对/攻击中的生物，任务以 "stopped: health is low ..." 失败。

**事件与死因**：假玩家记录最近 32 条事件（受伤及来源、工具耗尽、反射开始/放弃战斗、击杀、进食、死亡），合并 1 秒内的重复。任务对象带 `agentHealth` 和 `events`（本任务开始后的，最多 10 条）。死亡时在 `die()` 中记录 `lastDeath`（此后原版会重置战斗记录，所以不能事后再取）：`cause` 是伤害类型的 msgId（`mob`、`fall`、`lava`、`inFire`、`drown`、`genericKill`…），`by` 为 "minecraft:zombie (mob)" 这类与游戏语言无关的描述。任务失败信息："agent died at x, y, z (minecraft:zombie (mob)); its items dropped there; agent_spawn brings it back; agent_state shows lastDeath"。

寻路细节：只在已加载区块内搜索，最多 30000 个节点、水平 96 格。不进入水、岩浆、火、仙人掌、甜浆果丛、蜘蛛网、细雪等。挖掘时不挖与流体相邻的方块、会下落的方块（沙、砂砾）及其下方、带方块实体的方块、基岩，以及用最佳工具需要超过 5 秒才能挖掉的方块。

## 建筑规划（v2 阶段 1）

建筑方案格式（`mcmcp.building/1`）的完整说明见 `docs/building-plan.md`。

### `site.analyze`

在主线程上逐列扫描（有界：半径 4–48）。

- params：`{"center"?: [x,y,z]（默认第一个真实玩家）, "radius"?: 24, "footprint"?: [width, depth]（默认 [9, 7]）, "margin"?: 2, "facing"?: 方向, "top"?: 3, "dimension"?, "loadChunks"?}`
- 每列：地面高度（自上而下跳过树木、植物、雪，遇到天然地面或人造方块为止，最多 40 格）、表面类型（ground / water / lava / tree / built / void）、是否道路（土径、圆石、石砖、平滑石头、磨制安山岩）。
- result：

```json
{
  "area": {"min": [...], "max": [...]},
  "summary": {"columns": 2401, "groundMin": 61, "groundMax": 71, "meanSlope": 0.98, "maxStep": 5, "buildableFraction": 0.25,
              "surfaces": {"ground": 1014, "water": 330, "lava": 0, "tree": 1880, "built": 15, "road": 0}},
  "map": {"step": 2, "originXZ": [x, z], "legend": "...", "rows": [".TT~#=..."], "heights": [[64, 65, ...]]},
  "candidates": [
    {"origin": [14, 65, 8], "facing": "east", "footprint": [11, 9], "worldSizeXZ": [9, 11], "score": 118.2,
     "stats": {"floorY": 65, "groundMin": 61, "groundMax": 67, "cut": 16, "fill": 34, "maxFoundationDepth": 4,
               "treeColumns": 31, "waterColumns"?: n, "builtColumns"?: n, "lavaColumns"?: n,
               "entranceAccessCost": {"east": 4.1, "west": 9.7}, "distanceFromCenter": 22}}
  ]
}
```

- 候选位置：两种朝向（宽沿 x 或沿 z）在区域内滑动；地板高度取足迹内地面高度中位数；`cut` = 高出地板的方块数，`fill` = 地板下需要填的方块数；评分 = cut + 0.6·fill + 40·水 + 1000·岩浆 + 100·人造 + 2·树 + 0.3·距中心 + 2·入口可达代价（+5 若未采用请求的朝向）。不在允许区域内的位置被跳过。返回互不重叠的前 `top` 个。
- `facing`：在该朝向可选的两侧中，选择墙外 `margin` 范围内与地板高差最小、无水/人造、靠近道路的一侧；若请求的 `facing` 不比最优差 2 以上则采用请求的。
- 参数在加载区块前校验：radius 4–48，footprint 恰好两个整数（各 3–48 且不超过 2×radius），margin 0–6，top 1–10，facing 仅四个水平方向；非法参数返回 `-32602`。
- `origin` / `facing` 可直接用作建筑方案的 `origin` / `facing`。

### `arch.validate`

- params：`{"building": 方案, "dimension"?, "loadChunks"?}`
- 编译（只读世界：地基深度、需要清除的地形）并校验，不放置。
- result：`{"blocks", "bounds", "counts", ..., "building", "facing", "origin", "floors", "terrain": {"foundationMaxDepth"}, "validation": {...}, "components": [{"id", "role", "blocks", "bounds"}]}`
- `validation`：`{"ok": bool, "errors": [问题], "warnings": [问题], "reachable": {"floors": {id: bool}, "rooms": {id: bool}}}`；问题为 `{"code", "message", "components": [...], "positions"?: [世界坐标], "localPositions"?: [方案局部坐标]}`。错误码表见 `docs/building-plan.md`。

### 方案作为放置来源

`build.placeBlueprint` 与 `build.preview` 接受 `"building": 方案`（代替 `blueprint` / `name` / `schematic` / `source`），以及 `"ignoreValidation"?: false`。

- `build.preview`：总是允许，结果中带 `validation`。
- `build.placeBlueprint`：校验有错误时返回 `1007`（`data` 为校验结果），除非 `ignoreValidation: true`；`dryRun` 返回统计和校验结果。
- 放置的方块包括地基、平台、清除的地形（空气），作为一个 ChangeSet 可撤销。

## 迭代修改（v2 阶段 2）

以 `building` 预览或放置的方案按 `name` 登记（`<存档目录>/mcmcp/buildings/<name>.json` 持久化，格式 `mcmcp.registry/1`）。保存维度、完整编译结果、已执行基准、原始方块状态/NBT、轮数与状态；普通关闭时等待后台写入完成。列表也会发现尚未读取的存盘记录。旧 `<游戏目录>/mcmcp/buildings/` 纯方案作为未绑定世界/维度的 planned 设计导入，不推断它已建成。

同名的新预览替换旧预览，但保留已执行基准。丢弃已建成建筑的预览恢复原设计；确认按已执行基准应用差分，包括完整恢复删除位置的原始 NBT。同一个世界中的已执行建筑不能通过复用名字更换维度；请使用另一个名字。

预览被丢弃、确认或自动淘汰时清除登记表中的 `previewId`；新预览校验失败不会删除旧预览。

### `arch.get`

- params：`{"name"?}`；无 `name` 时返回 `{"buildings": [状态]}`。
- result：`{"status": {"name", "state": "planned"|"previewing"|"building"|"built"|"incomplete", "built": bool, "incomplete": bool, "dimension"?, "jobId"?, "previewId"?, "revision", "roundsSinceApproval", "blocks"}, "building": 方案}`
- building 表示排队或执行中（`jobId` 可轮询）；成功后才显示 built。中途取消/失败显示 incomplete，未开始就取消则恢复原状态。`built` 表示有已执行基准（可含不完整建筑），以 `state` 和 `incomplete` 判断是否全部完成。同名建筑写任务进行中拒绝新的放置/预览/修改。
- 撤销/重做完成时同步恢复对应的设计与执行基准；修订/批准计数保持单调，不通过 undo 返还次数。撤销/重做中途被取消时也标记 incomplete。

### `arch.inspect`（异步）

- params：`{"name", "views"?: ["front","back","left","right","elevated","interior"], "images"?: true, "width"?: 640, "height"?: 400, "fov"?: 70, "daylight"?: true}`
- result：`{"status", "validation", "design": {"facades", "windows", "roof", "proportions", "issues": [{"code", "message"}], "requirements": [{"name", "pass", "value"?}]}, "verification"?: {"blocks", "matching", "mismatchesByComponent", "samples"}, "views"|"shots": [{"view", "label", "pos", "yaw", "pitch", "shows", "png"?}], "width"?, "height"?, "fov"?, "note"?}`
- `verification` 仅对已建成建筑；忽略 open/powered/occupied/lit，以及玻璃板、栅栏等按邻居连接的形状属性。
- `verification` 使用保存的完整编译结果，包括深地基和地形清理位置。修改/设计校验用保存的原始地形重新编译，避免把建筑自身的地基当成天然地面。
- 活动预览的 design/validation 和图片描述预览方案，verification 核对已执行的建筑；二者可以不同。包含 interior 时规划和截图统一使用至少 85° 的 fov，图片结果带实际 fov。
- 无客户端（专用服务器）时没有图片，带 `note`。

### `arch.revise`

- params：`{"name", "ops"?: [操作], "building"?: 完整方案, "confirm"?: false, "userApproved"?: false, "ignoreValidation"?: false}`
- 操作：`update {id, set}`、`remove {id}`、`add {to, value}`、`set {field, value, merge?}`（见 `PlanOps`）。
- 通过完整方案或 ops 修改时，建筑 name 必须保持不变。
- 应用：有活动预览 → 只更新预览中变化的方块（`applied: "preview"`）；已建成 → 需要 `confirm: true`，否则 `applied: "nothing"` 并说明会改多少方块；确认后差异作为一个可撤销任务放置（`applied: "world"`, `job`）；否则只改方案（`"plan"`）。
- 每次修改 `revision` 和 `roundsSinceApproval` 加 1；达到 `config.maxRevisionRounds`（默认 3）后返回 `-32602 revision limit reached`，直到用户同意（`userApproved: true` 归零）。
- 更新预览也必须通过写入安全检查；失败时保留方案、预览和计数器。`userApproved` 只在修改成功时重置计数；对已建成建筑的未确认建议不修改计数。
- result：`{"building", "diff": {"changed", "removed", "unchanged", "components": [...]}, "validation", "applied", "job"?, "revision", "roundsLeft"}`
- 写任务进行中拒绝继续修改（`-32602`，带任务说明）；incomplete 建筑应先 undo 或通过完整方案再次放置修复。无方块变化时不创建写任务。Bridge 会等待嵌套 job，超时仍返回原报告和当前 job 状态；随后用 job.status 等待完成再核对。

## 使用反馈修复（2026-10-14）

### 通用

- `loadChunks` 的默认值来自配置 `loadChunksByDefault`（默认 `true`）：未加载的区块（只会在允许区域内）会被加载/生成。显式 `false` 时仍返回 `1004`。例外：`site.findFlat` 默认 `false`。
- `1001` 的 `data` 增加 `nearestAllowed: {min, max}`（同尺寸盒子移动最少即可放进某个允许区域的位置；放不进任何区域时没有），消息里也写出该位置。

### `world.fillRegion` / `world.clearRegion`

- 新增 `split?: false`。体积超过 `maxVolumePerOp` 且 `split: true` 时，按层（一层太大则按行）拆成若干任务依次提交（每个一个 ChangeSet / 撤销步），总体积上限 `maxSplitVolume`。返回最后一个任务对象，外加 `jobIds: [...]` 和 `note`。未拆分时 `1002` 消息提示 `split: true`。

### `build.runScript`（以及脚本形式的 `build.preview`）

- 新增 `libraries?: [{"name", "source"}]`：在脚本之前按顺序于同一作用域执行。其中的错误返回 `1006`，`message` 以文件名开头，`data.file` 为该名字。bridge 的 `includeFiles: [路径]` 读取文件并转为 `libraries`。
- 新增 `keepExisting?: false`：只在世界中为空气或可替换方块（草、花、雪层……）的位置写入，其余跳过并计入结果的 `skippedExisting`。脚本中可用 `b.keepExisting(bool)` 切换。
- 源码中的 `const` 按 `let` 执行（D31）；不再拒绝循环内的 const。

### `site.findFlat`

- params：`{"size": [w, d], "center"?: 玩家位置, "radius"?: 128 (8–256), "maxHeightDiff"?: 3, "allowWater"?: false, "rotate"?: true, "top"?: 5 (1–10), "dimension"?, "loadChunks"?: false}`，`size` 每边 3–256。
- 在网格上采样地面高度（忽略树），只返回完全位于允许区域内、没有（>2%）建筑、默认不含水的候选，按平整度、土方量排序且互不重叠。
- result：`{"surface": {"ground"|"trees"|"water"|"built"|"void"|"unloaded": 采样数}, "sampleStep", "sampledColumns", "chunks", "coverage", "note"?, "candidates": [{"min", "max", "sizeXZ", "rotated", "groundY", "groundMin", "groundMax", "cut", "fill", "trees", "water", "score"}], "hint"?, "allowedRegions"}`。`min`/`max` 的 y 为 `groundY`（地面顶层方块，可直接作为建筑方案 origin 的 y）。

### `world.blockInfo`

- params：`{"block": "minecraft:oak_trapdoor[...]"}`
- result：`{"id", "state", "defaultState", "properties": {名: [取值]}, "notes": [朝向等含义说明], "solid", "fullBlock"}`

### `view.refresh`

- params：`{"region", "dimension"?}`（体积上限 `maxVolumePerOp`）。把区域内玩家应看到的方块（真实方块，或活动预览的假方块）重新发给客户端，不改世界。result：`{"players", "blocks"}`。

### `view.screenshot` / `view.orbitShots` / `arch.inspect`

- 截图期间客户端关闭地形雾（D32）。
- 目标（`lookAt`/相机位置、区域或建筑范围）超出客户端渲染距离时，结果带 `warning`（说明距离和应靠近的位置）。
- `view.orbitShots`：`region` 可省略，改传 `building`（已登记建筑名，使用其编译方块的包围盒）。

### 建筑校验

- 新错误 `STAIRS_HEADROOM`：楼梯每级上方需三格空（最上一级两格，含第一级前的地面格）。编译器自动在上层楼板开相应的洞。寻路上下一级时要求较低一列有第三格空。
- 新警告 `TOWER_HIDDEN`：塔高出周围屋顶不足 4 格。
- 门的错误消息说明更宽/更高的入口用 `arch`。
