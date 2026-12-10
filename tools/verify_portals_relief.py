"""Offline CPU, source/asset audit and SPIR-V validation; never starts a game or Vulkan device."""
import hashlib, io, json, math, subprocess, xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile
from PIL import Image
ROOT=Path(__file__).resolve().parents[1]
OUT=ROOT/'reports/portals-relief-offline';OUT.mkdir(exist_ok=True)
# Independent range/boundary checks, not appearance acceptance.
checks={}
for density in (.008,.009,.010,.012):
    factors=[(-math.expm1(-math.log(2)*d*density))**2 for d in range(4097)]
    assert factors==sorted(factors) and factors[0]==0 and 0<=factors[-1]<=1
checks['netherFogExp2SquaredMonotonic']=True
phase_integrals={}
for g in (0,.4,.8):
    n=20000
    integral=sum(.1193662*(1-g*g)*(1+c*c)/((2+g*g)*(1+g*g-2*g*c)**1.5)
                 for c in (-1+(i+.5)*2/n for i in range(n)))*2/n*2*math.pi
    assert abs(integral-1)<2e-6
    phase_integrals[str(g)]=integral
checks['cornetteShanksSphereIntegral']=phase_integrals
for temp in range(1667,25001,13):
    u=1/temp
    x=((-.2661293e9*u-.2343589e6)*u+.8776956e3)*u+.179910 if temp<4000 else ((-3.0258469e9*u+2.1070479e6)*u+.2226347e3)*u+.240390
    y=((-1.1063814*x-1.34811020)*x+2.18555832)*x-.20219683 if temp<2222 else ((-.9549476*x-1.37418593)*x+2.09137015)*x-.16748867 if temp<4000 else ((3.0817580*x-5.87338670)*x+3.75112997)*x-.37001483
    assert 0<x<1 and 0<y<1 and x+y<1
    X,Z=x/y,(1-x-y)/y
    rgb=[max(0,3.24097*X-1.53738-.49861*Z),max(0,-.96924*X+1.87597+.04156*Z),max(0,.05563*X-.20398+1.05697*Z)]
    assert all(math.isfinite(c) and c>=0 for c in rgb)
checks['blackbody1667To25000Finite']=True
assert (4100+128*128)*4==81936
checks['externalNoiseAddressMaximumByteExclusive']=81936
# Read the actual user pack, without copying its resources into this repository or JAR.
pack_audit=[]
for pack in (ROOT/'test-instances/user-replica/resourcepacks').glob('*05RD*.zip'):
    with ZipFile(pack) as z:
        state='assets/minecraft/blockstates/bedrock.json'
        records=[]
        for name in z.namelist():
            if '05rd_clearblock_bedrock_' in name and name.endswith('_s.png'):
                image=Image.open(io.BytesIO(z.read(name))).convert('RGBA')
                ranges=image.getextrema();assert ranges[1]==(0,0)
                records.append(dict(entry=name,rgbaRanges=ranges,sha256=hashlib.sha256(z.read(name)).hexdigest()))
        pack_audit.append(dict(file=str(pack.relative_to(ROOT)),bedrockBlockstate=json.loads(z.read(state)),specularTextures=records))
assert pack_audit and all(len(p['specularTextures'])>=4 for p in pack_audit)
(OUT/'05rd-material-audit.json').write_text(json.dumps(pack_audit,ensure_ascii=False,indent=2),encoding='utf8')
# Existing user-owned external noise: dimensions and repeat-index bound.
reference=Path.home()/'Downloads/itrp-ptgi/iterationRP-0.8.31-ptgi.zip'
with ZipFile(reference) as z:
    raw=z.read('shaders/texture/noise.png');im=Image.open(io.BytesIO(raw));assert im.size==(128,128)
    checks['externalEndNoise']=dict(size=im.size,sha256=hashlib.sha256(raw).hexdigest())
for x in range(-1024,1025):
    assert 4100<=4100+((x%128+128)%128)*128+(((-x)%128+128)%128)<20484
# Compile products and tests. spirv-val is a CPU validator, not a GPU execution.
validator=Path('C:/VulkanSDK/1.4.357.0/Bin/spirv-val.exe')
validation=[]
for spv in sorted((ROOT/'build/generated/shaders').rglob('*.spv')):
    r=subprocess.run([str(validator),'--target-env','vulkan1.2',str(spv)],capture_output=True,text=True)
    validation.append(dict(file=str(spv.relative_to(ROOT)),returncode=r.returncode,output=r.stdout+r.stderr))
    assert r.returncode==0,validation[-1]
assert len(validation)==21
(OUT/'spirv-validation.json').write_text(json.dumps(validation,indent=2),encoding='utf8')
suites=list((ROOT/'build/test-results/test').glob('TEST-*.xml'))
totals={key:sum(int(ET.parse(p).getroot().get(key,0)) for p in suites) for key in ('tests','failures','errors','skipped')}
assert totals['failures']==totals['errors']==totals['skipped']==0
checks.update(testSuites=len(suites),tests=totals,spirvModules=len(validation),minecraftStarted=False,gpuExecuted=False,
              limitations='CPU doubles, source contracts and offline compiler validation only; no visual, FPS or GPU stability acceptance')
(OUT/'verification.json').write_text(json.dumps(checks,ensure_ascii=False,indent=2),encoding='utf8')
print(json.dumps(checks,ensure_ascii=False,indent=2))
