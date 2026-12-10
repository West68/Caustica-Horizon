"""Offline End lighting delivery verification. No Minecraft process or GPU device is created."""
from pathlib import Path
from zipfile import ZipFile
import math,random,hashlib,json,subprocess,xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
OUT=ROOT/'reports/end-light-controls-offline';OUT.mkdir(exist_ok=True)
rng=random.Random(1717)
def matmul(a,b):return [[sum(a[i][k]*b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]
peak=0
for i in range(5000):
    x,y=rng.uniform(-2,2),rng.uniform(-2,2);time=rng.uniform(0,3600);layer=rng.randint(1,16)
    angle=(layer*layer*4321+layer*9)*math.pi/90;c,s=math.cos(angle),math.sin(angle);scale=9-layer*.5
    tx,ty=17/layer,(2+layer/1.5)*(time/1200%1)*1.5
    rotate=[[scale*c,scale*s,0,0],[-scale*s,scale*c,0,0],[0,0,1,0],[0,0,0,1]]
    translate=[[1,0,0,0],[0,1,0,0],[0,0,1,0],[tx,ty,0,1]]
    final=[[.5,0,0,0],[0,.5,0,0],[0,0,1,0],[.25,.25,0,1]]
    matrix=matmul(matmul(rotate,translate),final);v=[x,y,0,1]
    reference=[sum(v[k]*matrix[k][j] for k in range(4)) for j in range(2)]
    actual=[((c*x-s*y)*scale+tx)*.5+.25,((s*x+c*y)*scale+ty)*.5+.25]
    peak=max(peak,max(abs(a-b) for a,b in zip(reference,actual)))
assert peak<1e-13
axis=(.85649968,.27635565,.43593102);assert abs(sum(v*v for v in axis)-1)<1e-6
modules=[]
for p in sorted((ROOT/'build/generated/shaders').rglob('*.spv')):
    r=subprocess.run(['C:/VulkanSDK/1.4.357.0/Bin/spirv-val.exe','--target-env','vulkan1.2',str(p)],capture_output=True,text=True)
    modules.append(dict(file=str(p.relative_to(ROOT)),exitCode=r.returncode,output=r.stdout+r.stderr));assert r.returncode==0
assert len(modules)==21
(OUT/'spirv-validation.json').write_text(json.dumps(modules,indent=2),encoding='utf8')
suites=list((ROOT/'build/test-results/test').glob('TEST-*.xml'))
totals={k:sum(int(ET.parse(p).getroot().get(k,0)) for p in suites) for k in ['tests','failures','errors','skipped']}
assert totals['tests']>=53 and totals['failures']==totals['errors']==totals['skipped']==0
# Primary reference: the actual local Minecraft 26.2 client assets; retain hashes, not copied assets.
client=next((ROOT/'.gradle').rglob('minecraft-merged-*-26.2.jar'))
with ZipFile(client) as z:
    refs={n:hashlib.sha256(z.read(n)).hexdigest() for n in ['assets/minecraft/shaders/core/rendertype_end_portal.fsh','assets/minecraft/shaders/core/rendertype_end_portal.vsh','assets/minecraft/shaders/include/projection.glsl']}
result=dict(minecraftStarted=False,gpuExecuted=False,tests=totals,suites=len(suites),spirvCount=len(modules),
 portalProjectionCpuSamples=5000,portalRowMatrixMaxError=peak,localMinecraftReference=refs,
 endLightAxisNormSquared=sum(v*v for v in axis),worldFrameBytes=800,inlinePushBytes=40,
 limitations='CPU double precision, source contracts and offline compilers only; no visual/FPS/stability acceptance')
(OUT/'verification.json').write_text(json.dumps(result,indent=2),encoding='utf8')
print(json.dumps(result,indent=2))
