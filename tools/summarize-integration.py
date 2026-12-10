import csv,json,math
from pathlib import Path
import numpy as np
root=Path(__file__).resolve().parents[1]
summary=[]
for folder in sorted((root/'reports/integration').iterdir()):
    if not folder.is_dir() or not (folder/'conditions.json').exists(): continue
    condition=json.loads((folder/'conditions.json').read_text())
    status=json.loads((folder/'test-status.json').read_text()) if (folder/'test-status.json').exists() else {}
    for stage,pattern,group_key in [('forest','forest-v*-*.json','variant'),('parallax','parallax-*.json','mode'),('sky-cloud','sky-cloud-*.json','mode')]:
        groups={}
        for f in sorted(folder.glob(pattern)):
            if f.name.endswith('metadata.json'): continue
            data=json.loads(f.read_text())
            if group_key in data: groups.setdefault(str(data[group_key]),[]).append((f,data))
        for group,windows in groups.items():
            rows=[];intervals=[];focus=[]
            for f,d in windows:
                gpu=f.with_name(f.stem+'-gpu.csv'); cadence=f.with_name(f.stem+'-intervals.csv')
                if gpu.exists(): rows+=list(csv.DictReader(gpu.open()))
                ticks=list(csv.DictReader(cadence.open()))[2:] if cadence.exists() else []
                intervals += [float(t['frameIntervalMs']) for t in ticks if math.isfinite(float(t['frameIntervalMs'])) and float(t['frameIntervalMs'])>0]
                focus += [int(t['nativeFocused']) for t in ticks]
            record={'run':folder.name,'stage':stage,'variant':group,**condition,
              'runCompletedSuccessfully':status.get('Success',False),'validationEnabled':status.get('Validation'),
              'acceptance':'measurement-only' if status.get('Success') and not status.get('Validation') else 'diagnostic-only',
              'fullGpuFrameMeasured':False,'actualDisplayFramesMeasured':False,
              'windowFps':[d['fps'] for f,d in windows],
              'averageWindowFps':sum(d['fps']*d['seconds'] for f,d in windows)/sum(d['seconds'] for f,d in windows),
              'windows':len(windows),'timestampSamples':len(rows),'allIntervalsFocused':bool(focus) and all(focus),
              'intervalP50ms':float(np.percentile(intervals,50)) if intervals else None,
              'intervalP95ms':float(np.percentile(intervals,95)) if intervals else None,
              'interval1pctLowFps':float(1000/np.mean(sorted(intervals,reverse=True)[:max(1,math.ceil(.01*len(intervals)))])) if intervals else None}
            for key in ['buildMs','traceMs','rrMs','exposureMs','displayMs','copyMs','compositeGpuMs']:
                values=[float(r[key]) for r in rows if math.isfinite(float(r[key]))]
                record[key]=float(np.mean(values)) if values else None
            summary.append(record)
(root/'reports/integration/performance-summary.json').write_text(json.dumps(summary,indent=2),encoding='utf-8')
for s in summary:
    if s['run'].startswith('fullmod-present8'):
        print(s['run'],s['stage'],s['variant'],s['acceptance'],'FPS',round(s['averageWindowFps'],2),'Trace',s['traceMs'],'RR',s['rrMs'],'Composite',s['compositeGpuMs'])
