# Caustica Horizon `3.2.0-alpha.11`

**支持版本 / Supported versions：**
- Minecraft **26.2 / 26.3 / 26.4 / 26.4.1**（Fabric Loader 0.20.1+）
- Minecraft **1.20.1**（Forge）

## 中文更新日志

### 新增
- **ITRP 暗角开关**：可以完全关掉画面四周变暗的效果，默认开启。

### 修复与改进
- **修复室内墙角漏光**：开着凹凸贴图时，墙角、天花板接缝处不该再透出外面天空的亮青色。水面后的墙和雨丝后的墙也用了同样的处理。
- **改进 Distant Horizons 远景**：
  - 显存预算紧张时，一块放不下不再让更远的全部缺失。
  - 显存短暂波动不再马上丢弃远景，恢复也更快；开帧生成时不再重复预留显存。
  - 重新加载的相同区块不再重建。
  - 修复 Forge 上远景材质（粗糙度、金属度、发光亮度）读取失败。
- **修复部分资源包的植物变成实心条纹**（26.x）：贴图里有几个几乎透明的杂点时，整面会被画实，例如盆栽绯红菌索。
- **Forge 1.20.1**：修复 Vulkan 显示的窗口初始化，兼容 Mixin 0.8.5 和 Embeddium。外挂 Vulkan 的 `test` 模式已移除，旧配置会自动改用完整光追。

### 说明
这是测试版。以上改动目前只做过编译、单元测试和打包检查，**还没有在游戏里逐项验证**，欢迎反馈。更新前请备份旧的 jar。

## English

### Added
- **ITRP vignette switch**: turns the darkening at the screen edges off completely. On by default.

### Fixed and improved
- **Light leaks at indoor corners**: with normal maps on, wall and ceiling corners should no longer show the bright cyan of the sky outside. Walls right behind water surfaces and rain streaks get the same treatment.
- **Distant Horizons LODs**:
  - When the VRAM budget is tight, one section that does not fit no longer hides everything farther away.
  - Short VRAM spikes no longer drop distant terrain, and the budget recovers sooner. Frame generation memory is no longer reserved twice.
  - Reloaded sections with identical geometry are not rebuilt.
  - LOD materials (roughness, metalness, light strength) load again on Forge.
- **Plants drawn as solid stripes with some resource packs** (26.x): a few almost transparent pixels made the whole face solid, for example on potted crimson roots.
- **Forge 1.20.1**: fixed the window setup for Vulkan presenting with Mixin 0.8.5 and Embeddium. The external Vulkan `test` mode is gone; old configs now use the full renderer.

### Note
This is a test version. These changes have been compiled, unit tested and packaged, but **not yet checked one by one in game**. Feedback is welcome. Please back up your old jar before updating.
