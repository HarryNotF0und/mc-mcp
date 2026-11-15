# Minecraft（MC-MCP）

把 MC-MCP bridge 接入智能体。工具名以 `mcp__minecraft__` 开头：读取方块和区域、可撤销的建造、蓝图、脚本、截图，以及能走路、挖掘、放置方块的助手玩家。

## 使用前

1. 为 Minecraft 1.21.1 安装 Fabric Loader，把 `mcmcp-0.1.0.jar` 和 Fabric API 放进游戏的 `mods` 文件夹（发布包里的安装脚本会做这一步）。
2. 启动游戏并打开一个世界。模组会写入 `~/.mcmcp/connection.json`，bridge 据此连接，不需要手动复制 token。
3. 新建会话，让智能体检查一下连接。

## 限制

- 只能修改游戏 `config/mcmcp.json` 中允许的区域（默认是主世界 x、z 在 -256 到 256 之间）。
- 同时开了多个游戏时，连接的是最后打开世界的那个。
- 本插件包只支持 Windows。bridge 必须位于 `%USERPROFILE%\.mcmcp\bin\mc-mcp-bridge.exe`，或在启动 Harness 前设置环境变量 `MCMCP_BRIDGE`。

---

# Minecraft (MC-MCP)

Connects the MC-MCP bridge to the agent. Tools appear as `mcp__minecraft__*`: reading blocks and areas, building with undo, blueprints, scripts, screenshots, and a helper player that walks, mines and places.

## Before you use it

1. Install Fabric Loader for Minecraft 1.21.1, then put `mcmcp-0.1.0.jar` and Fabric API in the game's `mods` folder (the installer in the release zip does this).
2. Start the game and open a world. The mod writes `~/.mcmcp/connection.json`, which tells the bridge where to connect. No token needs to be copied.
3. Start a new session and ask the agent to check the connection.

## Limits

- Writes are limited to the allowed regions in the game's `config/mcmcp.json` (by default x and z from -256 to 256 in the overworld).
- With several games open, the bridge connects to the one that opened a world last.
- Windows only in this package. The bridge must be at `%USERPROFILE%\.mcmcp\bin\mc-mcp-bridge.exe`, or set `MCMCP_BRIDGE` before starting Harness.
