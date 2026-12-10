"""Validate real GPU palette output against defaults parsed from the user-owned reference ZIP.
This checks display math only, not equivalence of scene lighting, exposure metering or cloud appearance.
"""
import argparse, ast, hashlib, json, re, zipfile
from pathlib import Path
import numpy as np
parser=argparse.ArgumentParser();parser.add_argument('evidence',type=Path);parser.add_argument('--pack',required=True,type=Path);a=parser.parse_args()
with zipfile.ZipFile(a.pack) as z:
    settings=z.read('shaders/Lib/Settings.glsl').decode('utf-8-sig')
    final=z.read('shaders/Lib/Programs/Final_FS.glsl').decode('utf-8-sig')
constants={}
for line in settings.splitlines():
    m=re.match(r'^\s*#define\s+(\w+)\s+([-+0-9.]+)(?:\s|$)',line)
    if m:
        try:constants[m[1]]=float(m[2])
        except ValueError:pass

def number(expr):
    def visit(n):
        if isinstance(n,ast.Expression):return visit(n.body)
        if isinstance(n,ast.Constant) and isinstance(n.value,(float,int)):return n.value
        if isinstance(n,ast.Name):return constants[n.id]
        if isinstance(n,ast.UnaryOp) and isinstance(n.op,ast.USub):return -visit(n.operand)
        if isinstance(n,ast.BinOp):
            x,y=visit(n.left),visit(n.right)
            if isinstance(n.op,ast.Add):return x+y
            if isinstance(n.op,ast.Sub):return x-y
            if isinstance(n.op,ast.Mult):return x*y
        raise ValueError('Unsupported arithmetic in reference')
    return visit(ast.parse(expr.strip(),mode='eval'))
for name,expr in re.findall(r'const float (coneOverlap\w+)\s*=\s*([^;]+);',final):constants[name]=number(expr)
def matrix(name):
    values=re.search(r'const mat3 '+name+r'\s*=\s*mat3\(([^;]+)\);',final)[1]
    return np.array([number(x) for x in values.split(',')]).reshape((3,3),order='F')
values=np.array(json.loads((a.evidence/'palette.json').read_text()),dtype=np.float16).astype(np.float64)
uv=np.column_stack(((np.arange(len(values))+.5)/len(values),np.full(len(values),.5)))
vignette=1-np.linalg.norm(uv-.5,axis=1)/1.5142
x=(np.maximum(values,0)*constants['PTGI_POST_EXPOSURE']*vignette[:,None])@matrix('coneOverlapFwd').T
p=x**(constants['TONE_CURVE_POWER']*2)
x=(p/(1+p))**(1/(constants['GAMMA']*constants['TONE_CURVE_POWER']*2))
expected=np.clip(x@matrix('coneOverlapInv').T,0,1)
actual=np.fromfile(a.evidence/'palette-sdr.bin',dtype=np.uint8).reshape(-1,4)[:,:3]/255
pq=np.fromfile(a.evidence/'palette-pq.bin',dtype='<f2').reshape(-1,4)
error=np.abs(actual-expected)
report={'scope':'Production GPU display pass versus reference ZIP matrix/defaults; does not establish scene visual fidelity','referenceFinalSha256':hashlib.sha256(final.encode()).hexdigest(),'maxSdrError':float(error.max()),'meanSdrError':float(error.mean()),'withinOneUnormStep':bool(error.max()<=1.01/255),'pqAllFinite':bool(np.isfinite(pq).all()),'expected':expected.tolist(),'actual':actual.tolist()}
(a.evidence/'color-validation.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
print(json.dumps({k:v for k,v in report.items() if k not in ('actual','expected')},indent=2))
