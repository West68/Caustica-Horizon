// A glass texture authors one slab tint. Two geometric boundaries must not apply it twice.
// Stained glass is a coloured filter: its hue passes almost whole while other wavelengths are absorbed.
// Lerping the raw linear texel by alpha left red glass at about 1.5:1 red-to-cyan, so sunlight and lamps
// behind a pane barely changed colour. Keep the hue at full chroma and let darkness come from the texel's
// brightness (black glass still blocks, clear glass stays neutral); alpha sets how much of it applies.
public float3 glassSlabTint(float3 linearColor,float alpha) {
    float3 c=saturate(linearColor);
    float peak=max(max(c.r,c.g),max(c.b,1.0e-4));
    float3 filter=c/peak*pow(peak,0.35);
    return lerp(float3(1.0),filter,sqrt(saturate(alpha)));
}
public float3 glassBoundaryTransmission(float3 slabTint,float transmission) {
    return sqrt(saturate(slabTint)*saturate(transmission));
}
// 投色色度指数：1 = 旧版（红玻璃投影仍漏约 25% 绿/蓝光），2 = 每块玻璃副通道按比例平方衰减。
static const float GLASS_SHADOW_CHROMA = 2.0;
// 阴影专用滤色：最亮通道保持不变，其余通道按与它的比值再乘方。白/灰/黑/透明玻璃比值都为 1，
// 结果不变（不泛灰、不死黑、清玻璃照样通透）；只有彩色玻璃的投色更纯。视线穿透颜色不受影响。
public float3 glassShadowFilter(float3 slabTint) {
    float3 t=saturate(slabTint);
    float peak=max(max(t.r,t.g),max(t.b,1.0e-4));
    return peak*pow(t/peak,float3(GLASS_SHADOW_CHROMA));
}
// Straight shadow traversal cannot generate focusing caustics. Use the same color filtering
// and normal-incidence Fresnel loss instead of unrelated fixed 0.15 extinction per glass face.
public float3 glassShadowBoundary(float3 slabTint,float ior,float transmission) {
    float index=max(ior,1.0e-3);
    float f0=(index-1.0)/(index+1.0);f0*=f0;
    return glassBoundaryTransmission(glassShadowFilter(slabTint),transmission)*(1.0-f0);
}
