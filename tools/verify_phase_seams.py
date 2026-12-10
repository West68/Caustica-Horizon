"""Check touched Mixin invoke seams against the installed 26.2 class bytecode, without launching MC."""
import json,re,subprocess
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
JAR=next((ROOT/'.gradle/loom-cache/minecraftMaven/net/minecraft').glob('minecraft-merged-*/26.2/*.jar'))
JAVAP=Path('C:/Program Files/Eclipse Adoptium/jdk-25.0.4.101-hotspot/bin/javap.exe')
NAMES=['VulkanBackendMixin','VulkanInstanceMixin','VulkanGpuSurfaceMixin','VulkanDeviceMixin','MinecraftMixin','GameRendererMixin','GuiRendererMixin']
cache={}; rows=[];errors=[];redirects={}
def methods(owner):
 if owner in cache:return cache[owner]
 text=subprocess.check_output([str(JAVAP),'-classpath',str(JAR),'-c','-p','-s',owner],text=True,encoding='utf8',errors='replace')
 result={};name=None;active=None
 for line in text.splitlines():
  if line.startswith('  ') and not line.startswith('   ') and '(' in line and line.rstrip().endswith(';'):
   n=line.split('(',1)[0].split()[-1];name='<init>' if n==owner else n
  elif line.strip()=='static {};':name='<clinit>'
  elif line.strip().startswith('descriptor:') and name:
   active=(name,line.split('descriptor:',1)[1].strip());result[active]=[]
  elif active and re.search(r'\b(invokevirtual|invokestatic|invokespecial|invokeinterface)\b',line):
   m=re.search(r'// (?:InterfaceMethod|Method) (\S+)',line)
   if m:
    v=m[1].replace('"','')
    if '.' not in v.split(':')[0]:v=owner.replace('.','/')+'.'+v
    result[active].append(v)
 cache[owner]=result;return result
def annotations(text):
 for m in re.finditer(r'@(Redirect|WrapOperation|Inject|ModifyArg|ModifyArgs|ModifyVariable|WrapMethod)\s*\(',text):
  start=m.end();depth=1;quote=False;escape=False;i=start
  while depth and i<len(text):
   c=text[i]
   if escape:escape=False
   elif c=='\\' and quote:escape=True
   elif c=='"':quote=not quote
   elif not quote:
    if c=='(':depth+=1
    elif c==')':depth-=1
   i+=1
  yield m[1],text[start:i-1]
for name in NAMES:
 s=(ROOT/'src/main/java/dev/comfyfluffy/caustica/mixin'/f'{name}.java').read_text(encoding='utf8')
 simple=re.search(r'@Mixin\((?:value\s*=\s*)?(\w+)\.class',s)[1]
 owner=re.search(r'import ([\w.]+\.'+simple+r');',s)[1]
 ms=methods(owner)
 for kind,a in annotations(s):
  selector=re.search(r'method\s*=\s*"([^"]+)"',a)
  if not selector:continue
  selector=selector[1];nm=selector.split('(')[0];desc=selector[len(nm):]
  matches=[k for k in ms if k[0]==nm and (not desc or k[1]==desc)]
  row={'mixin':name,'injection':kind,'selector':selector,'methodMatches':len(matches)}
  if not matches:errors.append(row|{'error':'method selector absent'})
  target=re.search(r'target\s*=\s*"L([^;]+);([^"(]+)(\([^"]+)"',a)
  if target:
   expected=target[1]+'.'+target[2]+':'+target[3]
   hits=sum(ms[k].count(expected) for k in matches)
   ordinal=re.search(r'ordinal\s*=\s*(\d+)',a)
   ordinal=int(ordinal[1]) if ordinal else 0
   row|={'target':expected,'invokeMatches':hits,'ordinal':ordinal}
   if hits<=ordinal:errors.append(row|{'error':'invoke target or ordinal absent'})
   if kind=='Redirect':
    key=(owner,selector,expected,ordinal)
    if key in redirects:errors.append(row|{'error':'duplicate redirect','previous':redirects[key]})
    redirects[key]=name
  rows.append(row)
report={'gameLaunched':False,'checkedInjections':len(rows),'errors':errors,'seams':rows}
out=ROOT/'reports/phase-next-offline';out.mkdir(parents=True,exist_ok=True)
(out/'mixin-seams.json').write_text(json.dumps(report,indent=2,ensure_ascii=False),encoding='utf8')
print(json.dumps({'checked':len(rows),'errors':errors},ensure_ascii=False))
raise SystemExit(bool(errors))
