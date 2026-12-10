from pathlib import Path
import json,csv,datetime as dt,math,hashlib,shutil,subprocess
r=Path.cwd(); dest=r/'release/candidates/dlss-candidate.10';dest.mkdir(parents=True,exist_ok=True)
jar=r/'build/libs/Caustica-Enhanced-26.2-fabric-V1.0-dlss-candidate.10.jar';shutil.copy2(jar,dest/jar.name)
check=json.loads((r/'reports/v1-final-audit/candidate10/verification.json').read_text())
run_names=['v1-final-raw-control-j','v1-final-compressed-control-k','v1-final-release-native-matrix-l','v1-final-release-mfg-mirror-m','v1-final-menu-cold-mfg-n']
runs={}
for name in run_names:
 p=r/'reports/integration'/name
 summary=json.loads((p/'measured-summary.json').read_text())
 rows=list(csv.DictReader((p/'process-gpu-memory.csv').open(encoding='utf-8-sig')))
 for s in summary['steps']:
  gpu={}
  f=p/(s['label']+'-gpu.txt')
  if f.exists():
   for line in f.read_text().splitlines():
    if 'MeanMs=' in line:
     k,v=line.split('=',1);n=float(v.split()[0]);gpu[k]=n if math.isfinite(n) else None
  s['gpuTimestampMeansMs']=gpu
  mem=[row for row in rows if s['startUtc']<=row['timestampUtc']<s['endUtc']]
  s['wddmMemorySamples']=len(mem)
  if mem:
   s['wddmMemoryPeakMiB']={k:max(float(row[k]) for row in mem)/1048576 for k in ['dedicatedBytes','sharedBytes']}
  if name=='v1-final-release-mfg-mirror-m' and s['label']=='mfg-3x-0':
   s['excludedFromThreeTimesAcceptance']='Actual request and generated count were 1 (2x); genuine menu test exposed cold-cap admission bug. Corrected in 4e8f8d2 and retested in run n.'
 runs[name]=summary
mods=json.loads((r/'reports/integration/v1-final-menu-cold-mfg-n/loaded-modules.json').read_text(encoding='utf-8-sig'))
selected=[m for m in mods if any(x in m.get('Name','').lower() for x in ['dlss','streamline','rtx40','mfg_agent'])]
data=dict(status='candidate; not stable; performance acceptance failed',codeCommit=subprocess.check_output(['git','rev-parse','HEAD'],text=True).strip(),verification=check,runs=runs,loadedModules=selected,
 unchangedFromCandidate8='All RT renderer classes, native DLLs and 29 SPIR-V modules are byte-identical; full settings matrix was candidate8, cold real-menu MFG was final candidate10.',
 limitations=['70+ real FPS at full current environment not restored.','Continuous SR/RR/fullscreen transitions still leave sustained ~10 real FPS in 90-second soak.','Latest cold MFG n really generated 2/3 extra frames but only 5-8 real FPS; independent ETW confirms low output too.','No optical scanout, input-to-photon latency or complete visual artifact/stability acceptance.','RR finite inputs and invalid projection guards verified; black blocks and reflection sharpness are not conclusively fixed.','WDDM dedicated/shared process counters are sampled memory, not allocator live objects or proof of a leak.','No Vulkan synchronization validation enabled in final performance runs.'],
 notes=['No Computer Use. Game internals performed settings changes and window transitions.','SPP1/bounces4, RR Performance output1920x1080 render960x540, full63 mod jars. Only isolated DynamicFPS background limit was suspended for measurement; restored after test.','ETW event rate is measured count/wall time, not requested multiple times real FPS.','Generated-frame SDK query samples are not per-image optical content validation.','Both DLSS-G providers are preserved for separate legacy/Streamline routes; actual loaded provider is Streamline310.9.16; no legacy provider loaded.','ASI/Core files are user-provided hash-pinned RTX40MFG1.2.0.22, not redistributed. Loader is built from native/mfg_agent/mfg_agent.cpp with tools/build-mfg-agent.ps1.','First external MFG enable needs one restart for safe preLaunch hooks. Subsequent 2x/3x/4x use normal menu callbacks; disabling hooks completely requires process restart.'])
(r/'reports/v1-final-delivery.json').write_text(json.dumps(data,indent=2,ensure_ascii=False,allow_nan=False),encoding='utf-8')
shutil.copy2(r/'reports/v1-final-delivery.json',dest/'validation.json')
for n in ['component-sha256.json','candidate8-renderer-equivalence.json','spirv-validation.json','rr-input-numerics.json','rr-diagnostic.png']:
 shutil.copy2(r/'reports/v1-final-audit/candidate10'/n,dest/n)
(dest/'SHA256SUMS.txt').write_text(check['sha256']+'  '+jar.name+'\n',encoding='utf-8')
print('DELIVERY',dest)
for name in run_names:
 for s in runs[name]['steps']:
  if s['label'] in ['off-a','on-a','off-b','on-b','mfg-3x-0','mfg-4x-1','mfg-3x-3','soak']:
   print(name,s['label'],round(s['seconds'],1),round(s['realFps'],2),round(s['etw']['presentEventsPerSecond'] or 0,2),round(s['realCadence']['onePercentLowFps'],2),round(s['realCadence']['p99Ms'],2),s.get('wddmMemoryPeakMiB'))
