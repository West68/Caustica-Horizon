"""Deterministic offline math checks, not GPU or visual acceptance."""
import math, random, json
from pathlib import Path

def ripple_cell(p,center,age):
    x,y=p[0]-center[0],p[1]-center[1];d=math.hypot(x,y);ring=d-age*.7
    t=max(0,min(1,(age-.02)/.10));fade=t*t*(3-2*t)
    e=math.exp(-ring*ring*24)*(1-age)**2*fade
    edge=max(0,min(1,(d-.8)*5));support=1-edge*edge*(3-2*edge)
    ds=-30*edge*(1-edge) if .8<d<1 else 0
    h=e*math.sin(ring*22)*support*.004
    slope=e*((22*math.cos(ring*22)-48*ring*math.sin(ring*22))*support+math.sin(ring*22)*ds)*.004
    return h,(x/max(d,.03)*slope,y/max(d,.03)*slope)

rng=random.Random(260217);error=0;finite_samples=0
for i in range(4000):
    p=(rng.uniform(-1.2,1.2),rng.uniform(-1.2,1.2));age=rng.random()
    if math.hypot(*p)<.04:continue
    h,g=ripple_cell(p,(0,0),age);eps=1e-6
    dx=(ripple_cell((p[0]+eps,p[1]),(0,0),age)[0]-ripple_cell((p[0]-eps,p[1]),(0,0),age)[0])/(2*eps)
    dy=(ripple_cell((p[0],p[1]+eps),(0,0),age)[0]-ripple_cell((p[0],p[1]-eps),(0,0),age)[0])/(2*eps)
    error=max(error,abs(dx-g[0]),abs(dy-g[1]));assert all(math.isfinite(v) for v in [h,*g]);finite_samples+=1
assert error<1e-7,error
assert ripple_cell((1.01,0),(0,0),.9)==(0,(0,0))
assert ripple_cell((.5,.1),(0,0),0)[0]==0
assert ripple_cell((.5,.1),(0,0),1)[0]==0
# Offset-source/rebase invariance: use double subtraction before uploading local float coordinates.
for base in [0,4096,10000000,-10000000]:
    eye=base+2.25;receiver=base+8.5
    assert abs(((eye-base)+.27)-(receiver-base)-(eye+.27-receiver))<1e-8
result={"gpuExecuted":False,"minecraftStarted":False,"finiteRippleSamples":finite_samples,
        "rippleGradientVsFiniteDifferenceMaxError":error,"rippleCompactSupport":True,
        "rippleBirthDeathContinuity":True,"localLightRebaseDistanceInvariant":True,
        "limitations":"CPU double-precision mathematics only; does not measure shader floating-point error, appearance, runtime stability or FPS"}
out=Path('reports/OFFLINE_ENVIRONMENT_MATH.json');out.write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8');print(json.dumps(result,indent=2))
