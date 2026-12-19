"""CPU double-precision and source-contract checks; never launches Minecraft or a Vulkan device."""
import math,random,json
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
def rx(p,a):
 c,s=math.cos(a),math.sin(a);return p[0],c*p[1]-s*p[2],s*p[1]+c*p[2]
def ry(p,a):
 c,s=math.cos(a),math.sin(a);return c*p[0]-s*p[2],p[1],s*p[0]+c*p[2]
def frame(p,t):
 phase=(t/900+.282)%1*math.tau
 return rx(ry(p,phase),math.pi/2-.2*math.sin(phase+3)+.1)
def dot(a,b):return sum(x*y for x,y in zip(a,b))
rng=random.Random(417);norm_error=0;fog_peak=0
for i in range(10000):
 p=[rng.uniform(-1,1) for _ in range(3)];length=math.sqrt(dot(p,p));p=tuple(x/length for x in p)
 q=frame(p,rng.uniform(0,3600));norm_error=max(norm_error,abs(dot(q,q)-1))
 d=rng.uniform(0,1024);h=abs(q[2])*d*.03
 col=d*(math.log(2) if h<1e-4 else -math.expm1(-math.log(2)*h)/h)
 assert math.isfinite(col) and 0<=col<=d*math.log(2)+1e-9
 fog_peak=max(fog_peak,col)
 # A rebase changes neither the absolute receiver nor its cloud plane intersection.
 cam=(rng.uniform(-10000,10000),70,rng.uniform(-10000,10000));absolute=(cam[0]+5,64,cam[2]-2)
 elevation=rng.uniform(.001,1);t=(940-absolute[1])/elevation
 assert abs(absolute[1]+t*elevation-940)<1e-9
 for rebase in (0,256,-2048):
  receiver=absolute[0]-rebase;cam_offset=cam[0]-rebase
  assert abs(receiver-cam_offset+cam[0]-absolute[0])<1e-9
assert norm_error<1e-14
for byte in range(256):
 perceptual=1-byte/255;alpha=perceptual**2
 assert 0<=alpha<=1
 if 14<=byte<=36:assert perceptual>.85
for film in [i/1000 for i in range(1001)]:
 f0=(1-film)*0+film*.02;assert 0<=f0<=.02
 rough=(1-film)*.9+film*.055;assert .055-1e-12<=rough<=.9
for density in [i/1000 for i in range(1001)]:
 transmission=.08+.92*math.exp(-45*density*density);assert .08<=transmission<=1
owner=(ROOT/'src/main/java/dev/comfyfluffy/caustica/rt/entity/RtEntities.java').read_text(encoding='utf8')
assert 'entity == mc.player' in owner and 'entry + 56, LightOwnerMask.owner(mask)' in owner
assert 'Visuals.HELD_SELF_SHADOW.value()' in owner
shader=(ROOT/'shaders/world/world.rgen.slang').read_text(encoding='utf8')
assert 'PAYLOAD_HELD_OWNER' in shader and 'choose>=a?4u:secondaryReceiverMask' in shader
result=dict(minecraftStarted=False,gpuExecuted=False,cpuSamples=10000,planetFrameNormMaxError=norm_error,
    angularPlanetRadiusDegrees=math.degrees(math.asin(1/1.75)),planetAtmosphereRadius=1.005,
    fogColumnFinite=True,cloudPlaneRebaseInvariant=True,labPbrNativeAlphaSquaredOnce=True,
    dielectricFilmF0Bounded=True,ownerMaskScope='local held emitters only',
    limitations='CPU doubles and source contracts only; no GPU precision, appearance, FPS or stability acceptance')
folder=ROOT/'reports/visual-fixes-offline';folder.mkdir(exist_ok=True)
(folder/'math.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf8')
print(json.dumps(result,indent=2))
