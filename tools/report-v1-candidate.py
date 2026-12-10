from pathlib import Path
import json, hashlib, zipfile, subprocess, xml.etree.ElementTree as ET
import numpy as np
from PIL import Image, ImageDraw
root=Path.cwd(); out=root/'reports/v1-final-audit/candidate10';out.mkdir(parents=True,exist_ok=True)
jar=root/'build/libs/Caustica-Enhanced-26.2-fabric-V1.0-dlss-candidate.10.jar'
base=root/'release/candidates/dh-exact-rectangles.12/Caustica-Enhanced-26.2-fabric-V1.0-dh-exact-rectangles.12.jar'
prev=root/'build/libs/Caustica-Enhanced-26.2-fabric-V1.0-dlss-candidate.8.jar'
sha=lambda b:hashlib.sha256(b).hexdigest()
manifest=[]; validation=[]; equivalence=[]
with zipfile.ZipFile(jar) as z,zipfile.ZipFile(base) as b,zipfile.ZipFile(prev) as p:
 for n in z.namelist():
  if n.endswith(('.dll','.spv')):
   data=z.read(n);manifest.append(dict(name=n,sha256=sha(data),size=len(data),unchangedFromBaseline=n in b.namelist() and data==b.read(n)))
  if n.endswith(('.dll','.spv')) or (n.startswith('dev/comfyfluffy/caustica/rt/') and n.endswith('.class')):
   equivalence.append(dict(name=n,unchangedFromCandidate8=n in p.namelist() and z.read(n)==p.read(n)))
  if n.endswith('.spv'):
   path=out/n.replace('/','_');path.write_bytes(z.read(n))
   r=subprocess.run(['C:/VulkanSDK/1.4.357.0/Bin/spirv-val.exe','--target-env','vulkan1.4','--scalar-block-layout',str(path)],capture_output=True,text=True)
   validation.append(dict(name=n,result=r.returncode,message=r.stdout+r.stderr))
   assert r.returncode==0,(n,r.stderr)
(out/'component-sha256.json').write_text(json.dumps(manifest,indent=2),encoding='utf-8')
(out/'candidate8-renderer-equivalence.json').write_text(json.dumps(equivalence,indent=2),encoding='utf-8')
(out/'spirv-validation.json').write_text(json.dumps(validation,indent=2),encoding='utf-8')
counts={k:0 for k in ['tests','failures','errors','skipped']}
for f in (root/'build/test-results/test').glob('TEST-*.xml'):
 el=ET.parse(f).getroot()
 for k in counts:counts[k]+=int(el.attrib.get(k,0))
result=dict(jar=str(jar),sha256=sha(jar.read_bytes()),tests=counts,shaderCount=len(validation),allRendererNativeShadersIdenticalToCandidate8=all(e['unchangedFromCandidate8'] for e in equivalence),changed=[e['name'] for e in equivalence if not e['unchangedFromCandidate8']])
(out/'verification.json').write_text(json.dumps(result,indent=2),encoding='utf-8');print(json.dumps(result))
# GPU diagnostic data only: shared logarithmic mapping for raw total noisy HDR and RR output.
src=root/'reports/integration/v1-final-release-mfg-mirror-m';stats={}
for label in ['mirror-reference-a','mirror-fast-a','mirror-fast-b','mirror-reference-b']:
 meta=json.loads((src/(label+'-guides.json')).read_text()); s={}; images={}
 for name,desc in meta.items():
  channels={97:4,100:1,83:2}[desc['format']]; dtype='<f4' if desc['format']==100 else '<f2'
  a=np.fromfile(src/(label+'-'+name+'.bin'),dtype=dtype).astype(np.float32).reshape(desc['height'],desc['width'],channels);images[name]=a
  s[name]=dict(finite=bool(np.isfinite(a).all()),minimum=float(np.nanmin(a)),maximum=float(np.nanmax(a)))
 n=images['gNormal'];length=np.linalg.norm(n[:,:,:3],axis=2);valid=length>.1
 s['normalizedNormals']=dict(validPixels=int(valid.sum()),minLength=float(length[valid].min()),maxLength=float(length[valid].max()),roughFractionLE05=float((n[:,:,3]<=.5).mean()))
 hdr=[]
 for suffix in ['hdr','rr-hdr']:
  d=json.loads((src/(label+'-'+suffix+'.bin.json')).read_text());a=np.fromfile(src/(label+'-'+suffix+'.bin'),dtype='<f2').astype(np.float32).reshape(d['height'],d['width'],4)
  s[suffix]=dict(finite=bool(np.isfinite(a).all()),negativeRGB=int((a[:,:,:3]<0).sum()),maxRGB=float(np.nanmax(a[:,:,:3])));hdr.append(a[:,:,:3])
 if label=='mirror-fast-b':
  scale=max(float(np.quantile(np.concatenate([a.ravel() for a in hdr]),.99)),1)
  panes=[('Raw total noisy HDR (log)',np.log1p(np.maximum(hdr[0],0))/np.log1p(scale)),('RR output (same log)',np.log1p(np.maximum(hdr[1],0))/np.log1p(scale)),('World normal xyz',n[:,:,:3]*.5+.5),('Linear roughness',np.repeat(n[:,:,3:4],3,axis=2)),('Specular albedo',images['gSpecAlbedo'][:,:,:3]),('Reversed-Z depth (log)',np.repeat(np.log1p(np.maximum(images['gDepth'],0))/np.log1p(max(float(np.quantile(images['gDepth'],.99)),1)),3,axis=2))]
  canvas=Image.new('RGB',(1440,600),(15,15,15));draw=ImageDraw.Draw(canvas)
  for i,(title,a) in enumerate(panes):
   im=Image.fromarray((np.clip(a,0,1)*255).astype('uint8')).resize((480,270));x=(i%3)*480;y=(i//3)*300;canvas.paste(im,(x,y+25));draw.text((x+8,y+5),title,fill='white')
  canvas.save(out/'rr-diagnostic.png')
 stats[label]=s
(out/'rr-input-numerics.json').write_text(json.dumps(stats,indent=2,allow_nan=False),encoding='utf-8')

