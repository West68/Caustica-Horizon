"""Compare the actual post-RR HDR input and GPU display output from the same captured frame.
Screenshot regions are diagnostic only: HUD, capture timing and scaling prevent pixel equivalence.
"""
import argparse,ast,json,re,zipfile
from pathlib import Path
import numpy as np
from PIL import Image
p=argparse.ArgumentParser();p.add_argument('evidence',type=Path);p.add_argument('--pack',type=Path,required=True);a=p.parse_args()
with zipfile.ZipFile(a.pack) as z:
 settings=z.read('shaders/Lib/Settings.glsl').decode('utf-8-sig')
 final=z.read('shaders/Lib/Programs/Final_FS.glsl').decode('utf-8-sig')
constants={}
for name,value in re.findall(r'^\s*#define\s+(\w+)\s+([-+0-9.]+)(?:\s|$)',settings,re.M):
 try:constants[name]=float(value)
 except ValueError:pass
def number(expr):
 def walk(n):
  if isinstance(n,ast.Expression):return walk(n.body)
  if isinstance(n,ast.Constant) and isinstance(n.value,(int,float)):return n.value
  if isinstance(n,ast.Name):return constants[n.id]
  if isinstance(n,ast.UnaryOp) and isinstance(n.op,ast.USub):return -walk(n.operand)
  if isinstance(n,ast.BinOp):
   x,y=walk(n.left),walk(n.right)
   if isinstance(n.op,ast.Add):return x+y
   if isinstance(n.op,ast.Sub):return x-y
   if isinstance(n.op,ast.Mult):return x*y
  raise ValueError('Unsupported reference expression')
 return walk(ast.parse(expr.strip(),mode='eval'))
for name,expr in re.findall(r'const float (coneOverlap\w+)\s*=\s*([^;]+);',final):constants[name]=number(expr)
def matrix(name):
 return np.array([number(t) for t in re.search(r'const mat3 '+name+r'\s*=\s*mat3\(([^;]+)\);',final)[1].split(',')]).reshape((3,3),order='F')
def image(path,dtype,channels):
 meta=json.loads(Path(str(path)+'.json').read_text())
 return np.fromfile(path,dtype=dtype).reshape(meta['height'],meta['width'],channels)
results=[]
for f in sorted(a.evidence.glob('*-rr-hdr.bin')):
 if 'looktrue' not in f.name and not f.name.startswith('normal-'): continue
 name=f.name.removesuffix('-rr-hdr.bin')
 hdr=image(f,'<f2',4)[:,:,:3].astype(np.float64)
 out=image(a.evidence/(name+'-display.bin'),np.uint8,4)[:,:,:3]/255.0
 exposure=float(image(a.evidence/(name+'-exposure.bin'),'<f4',1)[0,0,0])
 h,w=hdr.shape[:2];y,x=np.mgrid[:h,:w]
 vignette=1-np.sqrt(((x+.5)/w-.5)**2+((y+.5)/h-.5)**2)/1.5142
 c=(np.maximum(hdr,0)*(max(exposure,0)*constants['PTGI_POST_EXPOSURE']*vignette[:,:,None]))@matrix('coneOverlapFwd').T
 power=constants['TONE_CURVE_POWER']*2
 shoulder=c**power
 expected=np.clip((shoulder/(1+shoulder))**(1/(constants['GAMMA']*power))@matrix('coneOverlapInv').T,0,1)
 if name=="normal-brightness-changed":
  expected=np.power(np.clip(np.power(expected,2.2)*1.25,0,1),1/2.2)
 err=np.abs(expected-out)
 record={'scene':name,'stage':'post-RR HDR to pre-HUD SDR display','width':w,'height':h,'exposure':exposure,
 'hdrNonFinite':int(np.count_nonzero(~np.isfinite(hdr))),'maxError':float(np.nanmax(err)),
 'meanError':float(np.nanmean(err)),'fractionWithinOneUnormStep':float(np.mean(err<=1.01/255)),
 'visualFidelityAccepted':False}
 screenshot=a.evidence/(name+'.png')
 if screenshot.exists():
  screen=np.asarray(Image.open(screenshot).convert('RGB').resize((w,h),Image.Resampling.BOX))/255.0
  regions=[]
  for left,top,right,bottom in [(.42,.08,.72,.18),(.42,.82,.72,.92)]:
   roi=(slice(int(top*h),int(bottom*h)),slice(int(left*w),int(right*w)))
   observed=screen[roi].mean(axis=(0,1))
   direct=out[roi].mean(axis=(0,1));flipped=out[::-1][roi].mean(axis=(0,1))
   regions.append({'screenshotMean':observed.tolist(),'directMeanError':float(np.abs(direct-observed).mean()),'flippedMeanError':float(np.abs(flipped-observed).mean())})
  record['screenshotDiagnosticRegions']=regions
 results.append(record)
if not results:raise SystemExit('No post-RR captures; pre-RR buffers are not a valid substitute.')
(a.evidence/'display-frame-validation.json').write_text(json.dumps(results,indent=2),encoding='utf8')
for r in results:print(r['scene'],'nonfinite',r['hdrNonFinite'],'mean/max error',r['meanError'],r['maxError'],'one-step fraction',r['fractionWithinOneUnormStep'])
