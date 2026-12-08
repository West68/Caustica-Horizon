import world_common;
import dh_geometry;
[[vk::push_constant]] WorldPushConstants pc;
[[vk::binding(0, 1)]] Sampler2D entityAlbedoTex[];
[shader("intersection")]
void main(){
    EntityGeom g=ConstPtr<EntityGeom>(pc.entityTableAddr)[InstanceID()&IDX_MASK];
    DhPackedQuad q=ConstPtr<DhPackedQuad>(g.primAddr)[PrimitiveIndex()];
    float3 lo=float3(q.minX,q.minY,q.minZ),hi=float3(q.maxX,q.maxY,q.maxZ);
    uint d=(q.meta>>16)&7u;uint axis=d<2u?1u:d<4u?2u:0u;
    float3 origin=ObjectRayOrigin(),direction=ObjectRayDirection();
    if(direction[axis]==0.0)return;
    // Boxes bound rectangles, not volumes. Intersect the exact original DH face once.
    float plane=(lo[axis]+hi[axis])*.5;
    float t=(plane-origin[axis])/direction[axis];
    if(t<RayTMin()||t>RayTCurrent())return;
    float3 hit=origin+direction*t;
    uint a=(axis+1u)%3u,b=(axis+2u)%3u;
    if(hit[a]<lo[a]||hit[a]>hi[a]||hit[b]<lo[b]||hit[b]>hi[b])return;
    // Coverage rejection here, not only in any-hit: rays traced with RAY_FLAG_FORCE_OPAQUE (every path
    // continuation after a diffuse bounce) never run any-hit, so LOD boxes overlapping published terrain
    // occluded GI and sky light inside real canopies — dark blocks in trees that vanished with DH off.
    uint64_t coverage=uint64_t(asuint(g.rigidDisp.x))|(uint64_t(asuint(g.rigidDisp.y))<<32);
    float3 worldHit=WorldRayOrigin()+WorldRayDirection()*t;
    if(dhCovered(coverage,worldHit,dhPrimitive(q).normal.xyz))return;
    // DH 3.4 block-model face (flower, fence, pane): clear texels of its tile are holes, as in DH's own shader.
    uint tile=q.meta&65535u;
    if((q.meta&(1u<<29))!=0u && tile!=0u && g.reserved.x!=0u){
        float2 faceUv=dhFaceUv(d,frac(hit));
        int2 texel=int2(tile%256u,tile/256u)*16+clamp(int2(floor(faceUv*16.0)),int2(0),int2(15));
        if(entityAlbedoTex[NonUniformResourceIndex(g.reserved.x)].Load(int3(texel,0)).a==0.0)return;
    }
    ReportHit(t,0u,float2(0));
}
