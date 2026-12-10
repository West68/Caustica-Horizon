# MFG 驻留与等待专项

保持现有倍率解锁、SDK 上限判定、SPP/反弹/材质纹理和所有 DH 效果。现有慢样本 GPU PT/RR 同时变慢，GPU 约99%利用率、2550MHz且低功耗，VRAM接近满并有预算警告。不能先归因Pacer。

方案：新增仅诊断开启的 Native API CPU累计计时，测量Acquire/Present/Reflex/GetState/输入退休；不将API墙钟时间当GPU耗时。对现有RGBA8材质页逐mip检测常量0/255和完全相同分量，仅在最多2个独立分量时使用R8/RG8及VkImageView swizzle，保证每texel、每mip和过滤结果等价。其余保留RGBA8。测试开关保留原RGBA8路径，用同一JAR做严格AB。

验证：随机逐位重建/常量/非连续mip/不获益fallback测试、构建、ABI、SPIRV；隔离完整环境同场景Off/2x/3x/4x，每窗30秒，记录真实生成、ETW、GPU、API等待与WDDM显存。若压缩无收益或存在不兼容则保留原格式，不牺牲画质。确认瓶颈后再处理切换持续回退和RR视觉。用户已明确授权自主实现和隔离测试，不再增加确认流程。
