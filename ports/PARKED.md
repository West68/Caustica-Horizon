# 外挂 Vulkan（OpenGL 路线）

2026-12-01 曾搁置；2026-12-02 恢复，总开关现在是 `false`（开着）。3.2.0-alpha.8 已构建。

**2026-12-03 状态：Forge 1.20.1 实测光追、显示、帧生成、性能正常（jar 9CE6ECE2）。** 当天修了：卡在 10-15 帧（动画贴图改走持久映射像素缓冲 forge/AnimUploads）、选择框穿墙（光追深度＋对准方块和周围实心方块写深度，GlFallback.outlineBlockDepth）、流动岩浆/水贴图发平（1.20.1 的 getU/getV 取 0..16，forge1201.py fluid_uv）、帧生成切换不用重启、游戏不再用 OpenGL 重画地形（GlTerrainSkipMixin，设置可开回）。删掉了粒子/岩浆/选择框调试日志和没证明有用的“只复制动画区域”。

2026-12-02 已完成：forge1201.py 补了 SRG 名；build.py 加了 mixin、插件、nvngx_dlssg.dll 和 MFG 引导；Forge 1.20.1 编译通过，LinkAudit 0 个问题。下面的“还没做”第 1、2 条已完成，只剩实测。

## 总目标（2026-12-02 定）

一句话：低版本 OpenGL 整合包装上就能用硬件光追，画面和 26.2 一样，绝大多数模组不用单独适配就能显示、能进光追。

### 12-02 晚进度（已构建、审计 0 问题，游戏关闭后自动安装，未实测）

- 雨水涟漪跑到水底：水下光线带输入标记 PAYLOAD_SUBMERGED_TRACE（与 STATIC_GLASS 同位，仅输入），命中着色器对水下命中不做雨天潮湿。
- 方块光视差投影：RIS 抽中的灯方向放进 outgoingReliefVisibility 的第二方向（query.f0），一次闭合命中返回两个遮挡值；路径提前结束时单独补一次查询。受原有“视差阴影”开关控制。
- 兼容第 3 层「模组兜底显示」：forge/GlFallback.java。AFTER_BLOCK_ENTITIES 存原版不透明深度，光追画面贴上后，原版深度明显更近（<96 格、比光追近 3%+0.15 格、光追深度 3x3 取最近）的地方放回原版颜色；5x5 开运算去掉摆动草叶等细条。监控：遮挡查询统计像素占比，每 10 秒写日志；连续 90 帧超过一半屏幕自动关闭；任何 GL 错误自动关闭。设置页开关「模组兜底显示」（gl-fallback=on/off）。
- 附魔光效：RenderTypeInfo 加 glint 标记；RtEntityCollector 把光效面按位置匹配到底面，调用 applyModelFoil（物品 8、实体/盔甲 0.16 缩放）；每分钟日志报匹配数和未匹配数。
- 末地传送门：渲染类型无单一贴图，补成 entity/end_portal（PortalMaterials 识别为传送门材质）。信标光柱：不再被“屏幕外渲染”过滤掉（transform.py beam）。
- 模型粒子：捡物品动画、远古守卫者（ItemPickupParticle / MobAppearanceParticle 精确类），通过 legacy/SharedBuffers → forge CaptureBuffers 重定向共享缓冲采集，最多 64 个。
- TaCZ 枪在别的玩家/生物手里不显示：实体采集也加了共享缓冲重定向（forge1201.py）。以前这些几何漏画进真实画面、位置在相机原点附近，可能就是夜里悬空分身。RenderTypeInfo 对模组/无贴图/非标准渲染类型各记一次日志。
- NeoForge 1.21.1 同步编译通过（alpha.8）。
- 机械动力（Flywheel 1.0.x）：forge/FlywheelCompat。光追开着时把 Flywheel 后端设成关闭并重置可视化，机械动力自动退回方块实体渲染器，走原版缓冲、已被光追采集；光追关闭时恢复 Flywheel 自选后端。每 tick 检查一次（读一个字段），反射失败自动停用并写日志。
- 远景 LOD（Distant Horizons 3.3.x）：26.2 的 Dh* 采集和 RtDhLods 已接入移植版（DH 核心类各版本一致，已对照 3.3.3 的 1.20.1 jar 核对字段和方法名）。DH 的贴图图集在这里是 OpenGL 纹理，先用 DH 算好的纯色（DhLodTextures 槽位 0）。没装 DH 时 RtDhLods 完全不运行（DH_PRESENT）。DH 自己的光栅画面仍会画，但被光追画面覆盖，兜底显示只管 96 格内，不受影响。
- GeckoLib、EMF/ETF：已读源码，它们都用传进来的缓冲或共享缓冲画，已被采集，不用单独做。YSM 闭源，没有 jar，自绘部分由兜底显示覆盖。
- 发光描边在 1.20.1 是原版在光追之后画的，应已正常。
- 第四批（12-02 深夜，Forge jar sha256 68f1e629…，NeoForge 6a811931…，26.3 也能编译了）：
  - 兼容第 2/5 层「截获模组绘制」：forge/DirectDraws + BufferUploader / BufferSource.endBatch / VertexBuffer 三个 mixin。采集期间直接画的顶点进采集器；其他模组在世界阶段事件里直接画的按视图空间存下来，光追时回放（无光照贴图格式算自发光）。限制：384 格内、每帧最多 32768 面。新类型的绘制第一次出现时记调用栈，每 10 秒写统计。开关 direct-draws=on/off，立即生效。
  - DH 远景改用 DH 的真实方块贴图图集（DhLodTextures 把 DH 的 GL 纹理注册成 caustica:dh_block_ratios），失败退回纯色。
  - EMF 动画降帧：采集实体期间暂停 EMF 的远处动画跳帧（legacy/EmfLod，反射，没装 EMF 不运行）。
  - HDR10 输出：设置页「HDR 输出」（hdr=on/off，重启生效）。条件：Windows HDR 打开、画面显示选 Vulkan、帧生成关闭，否则自动用普通画面并写日志。光追世界部分用 PQ 高光，界面、手、覆盖物按纸白亮度显示（extvk_hdr.comp 逐像素比较）。
  - F3+G 区块边界等调试渲染、F3+B 碰撞箱：光追画面之后重画（WorldOverlays.debugLines）。
  - 26.3 编译：26.3 自带 SDL 不带 GLFW，build.gradle 给 26.3 加了编译期 lwjgl-glfw（外挂窗口代码在 26.x 不会运行）。
  - 已由现有代码覆盖：名牌、YSM/BPM 原版绘制部分、第一人称身体、FPM、性能日志（ExtVkMonitor）。做不了：FWA、AsyncParticles 没有 Forge 1.20.1 版本。
- 第五批（12-02 更晚，Forge jar sha256 94ef3718…，已装，旧 jar 备份在 backup-instance-RapidOpt-20261202-caustica-a8efore-skyfix-view26）：
  - 夜空残影：DLSS RR 在漆黑天空里留旧轮廓。RR 之后加一步 sky_fixup.comp（RtSkyFixupPipeline）：渲染分辨率 3x3 全是晴空（albedo 引导 alpha≤-0.97）的像素改用光追原始颜色，按夜晚强度混合，白天不动。创建失败自动关闭并写日志。未实测。
  - 视图 26 分层：凹凸像素上方块光为零时显示卡在哪一步（红=附近没灯格子 黄=权重0 橙=朝向/BRDF 为0 青=阴影射线被挡 紫=其他 蓝=RIS 没开）。等用户截图后再修，没有盲改。
  - 麦子静止片段（GlFallback 用地形深度挡住）、硬件光追开关（tracing()）、方块实体顶点乱序跳动（transform.py 关运动矢量）也在这个 jar 里。
- 第六批（jar sha256 86273ece…，已装，旧 jar 在 before-tacz-gun）：TaCZ 第三人称/地上/展示框的枪走它自己的静态网格 VBO（ExternalGunItemVboRenderer→StaticMeshRenderer），光追采不到，GlFallback 把原版枪贴回来又被腐蚀掉细部，所以枪形不对且随位置变。修法：采集期间把 TaCZ 的 DisplayItemRenderContext.depth 加一（forge/TaczStaticGuns，反射，没装 TaCZ 不运行），TaCZ 自己就改用普通模型画进缓冲。未实测。
- 第七批（jar 67a6a7e2…，已装，旧 jar 在 before-view27）：用户实测枪已正常；视图26 大片蓝色（没走灯的分支，推测光照是无效数被丢掉）。视图26 再细分无效数来源（粉=BRDF 浅蓝=阴影射线 绿=权重）。新增视图27=夜空修复范围染紫，视图28=关夜空修复做对比（都保留 RR）。
- 第八批（jar 6a9d2702…，已装，旧 jar 在 before-ghost-clamp）：
  - 视差阴影全蓝的真因：用户配置 lights.mode=0（设置「光源采样：关闭」），方块光不采样，凹凸挡灯那步根本不跑。改成「每区块采样」(1，只主画面 4 个候选) 即可，不是代码 bug。视图26 开着且 mode=0 时日志会警告。
  - 夜空拖影：录像里是物体上沿拖着天空的紫色（边缘），旧修复只管纯天空且判断条件（透明度>0.97）从没满足。新 sky_fixup：纯天空且原始颜色平滑→换原始色；挨着天空的边缘→把 RR 结果夹到当前帧 3x3 原始颜色范围内。视图27=拖影定位（红=被去掉的拖影，蓝=换成原始天空），视图28=关修复对比。未实测。
- 第九批（jar 6f37ea24…，已装，旧 jar 在 before-view26-blocker）：用户开了光源采样后，火把旁木板上视图26 是青（阴影射线被挡）+黄（候选灯全为0），按木纹分行，是真问题。视图26 再细分：被挡时用一次最近命中查询分 深蓝=撞自己/绿=撞灯本身/青=中间有东西/淡紫=两种查询不一致；黄细分 黄=法线背对灯/淡粉=灯面朝别处/黄绿=都有/暗黄=太远。等截图再修。
- 第十批（jar dade8bdf…，已装，旧 jar 在 before-light-dump）：截图是青（中途真被挡）+黄绿（灯面背对+法线背对都有），说明火把旁边被选中的多是别处被挡的灯，火把本身很少被用上。灯是每个发光四边形一盏、只正面发光。视图26 青再分 4 格内/外；开视图26 时灯光网格上传就往日志写附近灯（位置、距离、朝向、面积、亮度，10 秒一次），用来确认火把在不在灯列表、朝向对不对。
- 第十一批（jar 344b3951…，已装，旧 jar 在 before-ghost-wide）：日志确认火把在灯列表里（5 块 1/8 格小面，Le 0.5），周围 7 根火把共 35 面，每像素抽 4 块很少抽中旁边那根；灯笼不在灯列表里。待用户选：时间复用好灯 + 查灯笼。拖影：视图27 录像里红色在物体对天空的边缘，熔炉墙（亮）最多，上沿有被替换掉的亮拖影；清理范围从 1 渲染像素放宽到 3 渲染像素内（仍按本像素 3x3 夹）。未实测。
- 模组 API 下载在 C:\Projects\mc\perf-cut\modapis-20261202（只用来核对类名，没装进游戏）。

### 第零部分（最优先）：方块光也产生视差投影

水反已确认正常（12-02）。现状：太阳、手持光源、弹射光线已经有视差自遮挡；唯独方块光源的直接光照（RIS 抽到的火把、灯等，world.rgen 里 shadeReservoir）没有，所以火把照在凹凸面上没有小阴影。
做法（几乎不加光线）：主画面上已经有一次“视差遮挡查询”（outgoingReliefVisibility，给弹射方向用）。把 RIS 抽中的那盏灯的方向也塞进同一次查询，一次返回两个遮挡值；RIS 的光照先存着，查询完再乘上遮挡加进画面。多出来的只是 4~6 次高度图读取。
只做主画面；远处随视差淡出。验收：夜里火把旁圆石的对比截图，1080p 帧率掉不超过 2%。

### 第一部分：先把已装的验收（不验收不往下做）

1. 夜里悬空分身：12-02 确认不是光追手，原因未明，下一步加日志/调试视图查。
2. 雨天积水凹陷：12-02 用户肉眼确认正常。视差锯齿：12-02 确认基本看不到了。
3. 还没看：3 倍帧生成、雨雪、选中框和名字牌、镜头滚转、光追手：各看一眼。

### 第二部分：OpenGL 模组最大兼容（核心目标）

思路是分层兜底，不一个个模组去适配：
1. 走原版绘制接口的（方块、实体、方块实体、物品，绝大多数模组）：已经自动进光追，继续补漏。
2. 自己管顶点缓冲、但最后还是用原版渲染类型画的：在缓冲提交处截获，转成光追几何。
3. 完全自绘 OpenGL 的（自定义着色器、直接调用绘制）：不进光追，光追画面画完后用共享深度原样叠上去，保证至少看得见、遮挡对。
4. 实例化渲染后端（Flywheel 一类）：读它的实例数据单独接入，这是唯一值得专门做的一类。
5. 日志列出“没进光追、走了叠加兜底”的模组，按反馈决定要不要升到第 2 或第 4 层。

### 第三部分：Caustica 26.2 有、移植版还没有的

画面类：
1. 远景 LOD（Distant Horizons 那套 Dh* 全部）。
2. HDR 输出。
3. 附魔光效（RtGlintTransform）。
4. 发光效果描边（RtGlowOutlineFeature）。
5. 传送门画面（RtPortalCapture）。
6. 模型粒子：捡物品动画、远古守卫者诅咒。

兼容类：
7. 第一人称模型模组兼容（FirstPersonModelCompat）。
8. EMF 实体模型（RtEmfReplayScope），YSM 等模型模组（RtModelCompat）。

调试类（低优先级）：
9. 调试线（RtDebugLinesFeature）、性能日志（CausticaPerfLog）。

### 第四部分：版本覆盖

1. Forge 1.20.1：主力，先做完上面三部分。
2. NeoForge 1.21.1：Forge 稳定后用同一套转换重建。
3. 26.2/26.3 Fabric 外挂版：保持能编译，不主动推进。

### 顺序

视差进光照（第零部分）→ 验收 → 兼容第 1、3、5 层（先让大多数模组看得见）→ 附魔光效、发光描边、传送门、模型粒子 → 兼容第 2、4 层 → EMF/YSM → LOD、HDR → NeoForge。

以下是搁置时的记录。

## 关在哪里

`src/main/java/dev/comfyfluffy/caustica/extvk/ExtVk.java`：

```java
public static final boolean PARKED = false; // true = 搁置
```

只要它是 `true`：
- `ExtVk.start` 直接返回，不读 `caustica-extvk.properties`，也不建设备；
- `ExtVkWindow` 不接管窗口；
- 光追主线（26.2、26.3 的 Vulkan 版）照常运行，不受影响。

想恢复时，把它改成 `false` 即可。

## 搁置时的进度

| 部分 | 状态 |
|---|---|
| 26.2 / 26.3 Fabric 外挂光追 | 3.2.0-alpha.7，已构建，未实测 |
| NeoForge 1.21.1、Forge 1.20.1 移植 | alpha.7 已构建，未实测（`ports/neoforge-1.21.1`、`ports/forge-1.20.1`） |
| 深度共享给 OpenGL（alpha.7） | 已写。之后发现深度不该上下翻转，源码已改，但没重新构建 |
| Forge 1.20.1 的 Caustica 自有 Vulkan 显示、DLSS 帧生成、Reflex | 写了一半，见下文 |

### Vulkan 显示（`present=vulkan`）：已写的部分

- `extvk/ExtVkPresenter.java`：显示层主体，包括三帧轮换、独立显示线程和显示队列、生成帧均匀错开、交换链重建、Reflex 等待和标记、监控（PRESENT / FRAMEGEN / REFLEX）
- `extvk/ExtVkWindow.java`：隐藏的 OpenGL 窗口，窗口交给 Vulkan；失败时退回 OpenGL 窗口
- `extvk/ExtVkSettings.java`：新增 `present`、`frame-generation`、`reflex` 三项设置
- `extvk/ExtVkDevice.java`：窗口显示所需的扩展、低延迟扩展、独立显示队列
- `rt/host/ExternalFrameGeneration.java`：直接调用 NGX 的 DLSS-G，参数照抄 26.2 测过的 Streamline 那套
- `rt/host/ExternalMfg.java`：3 倍 / 4 倍多帧生成的加载器
- `rt/RtComposite.externalFgInputs`：给帧生成提供深度、运动向量和矩阵
- `ports/forge-1.20.1/src/.../mixin/Present*.java`、`WindowAccessor.java`，以及 `forge/PresentHooks.java`、`forge/PresentMixinPlugin.java`

26.2 能编译通过（2026-12-01 核对过）。Forge 移植的部分从没编译过。

### 还没做

1. `ports/legacy/forge1201.py`：给新的 mixin 补 SRG 名，涉及 `RenderSystem.flipFrame`、`RenderTarget.blitToScreen`、`Minecraft.runTick`、`Window.updateVsync`，以及 `Window.window` 的访问器。
2. `ports/forge-1.20.1/build.py`：
   - 在 mixin 配置里加上 `Present*` 和 `WindowAccessor`，并设置 `"plugin": "dev.comfyfluffy.caustica.forge.PresentMixinPlugin"`；
   - jar 里要带上 `nvngx_dlssg.dll`（目前的过滤条件 `"dlssg" not in n` 把它排除了）和 `caustica/bootstrap/windows-x64/caustica_mfg_agent.dll`。
3. 编译、跑 LinkAudit、进游戏实测。
4. 和 Super Resolution 不能同时用：装着它时，插件会跳过这套接管。
