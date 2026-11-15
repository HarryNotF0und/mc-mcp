MC-MCP for DeepSeek Harness（Windows）
=====================================

让 DeepSeek Harness 里的智能体操作你正在玩的 Minecraft 1.21.1 世界：
读取地形、建造（可撤销）、蓝图、截图，以及会走路挖方块的助手玩家。

需要先准备
----------
- Minecraft Java 版 1.21.1，已安装 Fabric Loader
  （没有的话用 https://fabricmc.net/use/installer/ 安装，版本选 1.21.1）
- DeepSeek Harness 桌面版

安装
----
1. 解压整个 zip，双击 install.cmd。
   它会：
   - 把 bridge 放到 %USERPROFILE%\.mcmcp\bin\
   - 把 Harness 插件放到 %USERPROFILE%\.mcmcp\dsh-plugin-mc-mcp\
   - 让你选择 mods 文件夹，并复制 MC-MCP 模组和 Fabric API
2. 打开 DeepSeek Harness -> 插件 -> 添加插件，
   粘贴 %USERPROFILE%\.mcmcp\dsh-plugin-mc-mcp 的完整路径（安装程序已复制到剪贴板），点"安装"。
3. 启动游戏，进入一个世界。
4. 在 Harness 里新建会话，说"检查一下 Minecraft 连接"。

不需要复制 token：模组在世界打开时会写入 %USERPROFILE%\.mcmcp\connection.json，
插件里的 bridge 自动读取它。

zip 里的内容
-----------
install.cmd / install.ps1   安装程序
mods\                       MC-MCP 模组和 Fabric API（也可以自己手动放进 mods 文件夹）
bridge\mc-mcp-bridge.exe    MCP 服务（Harness 通过它和游戏通信）
dsh-plugin-mc-mcp\          DeepSeek Harness 插件

常见问题
--------
- 工具调用报 "no running Minecraft found"：游戏没开，或者还没进入世界。
- 报 "Minecraft rejected the token"：重新进一次世界即可（会刷新 connection.json）。
- 只能在允许的区域内建造：默认是主世界 x、z 从 -256 到 256。
  在游戏目录 config\mcmcp.json 的 allowedRegions 里修改，重进世界生效。
- 升级：完全退出 Harness 后重新运行 install.cmd。
- 卸载：在 Harness 插件页移除"Minecraft（MC-MCP）"，删除 %USERPROFILE%\.mcmcp 文件夹，
  再从 mods 文件夹删除 mcmcp-*.jar。
