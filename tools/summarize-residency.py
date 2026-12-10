"""Join measured phase windows with GPU/ETW telemetry; never estimate display FPS from a multiplier."""
import csv, datetime as dt, json, math, statistics as st, sys
from pathlib import Path

def mean(xs): return st.mean(xs) if xs else None
def summarize(root):
    gpu=list(csv.DictReader((root/'gpu-samples.csv').open())) if (root/'gpu-samples.csv').exists() else []
    mem=list(csv.DictReader((root/'process-gpu-memory.csv').open())) if (root/'process-gpu-memory.csv').exists() else []
    pm=list(csv.DictReader((root/'presentmon.csv').open())) if (root/'presentmon.csv').exists() else []
    out=[]
    for path in root.glob('*.json'):
        j=json.loads(path.read_text(encoding='utf-8-sig'))
        if not isinstance(j,dict) or 'realFps' not in j: continue
        a=dt.datetime.fromisoformat(j['startUtc'].replace('Z','+00:00')).timestamp();b=dt.datetime.fromisoformat(j['endUtc'].replace('Z','+00:00')).timestamp()
        s=[r for r in gpu if a<=dt.datetime.strptime(r['timestamp'],'%Y/%m/%d %H:%M:%S.%f').replace(tzinfo=dt.timezone(dt.timedelta(hours=9))).timestamp()<=b]
        ms=[r for r in mem if a<=dt.datetime.fromisoformat(r['timestampUtc'].replace('Z','+00:00')).timestamp()<=b]
        frames=sorted(float(r['frameIntervalMs']) for r in csv.DictReader(path.with_name(path.stem+'-intervals.csv').open()))
        timings={}
        for line in path.with_name(path.stem+'-gpu.txt').read_text().splitlines():
            if 'MeanMs=' in line:
                key,value=line.split('=',1)
                sample=float(value.split()[0])
                timings[key]=sample if math.isfinite(sample) else None
        record=dict(run=root.name,phase=j['label'],realFps=j['realFps'],p99Ms=frames[max(0,math.ceil(.99*len(frames))-1)],onePercentLow=1000/st.mean(frames[-max(1,math.ceil(.01*len(frames))):]),generatedLastPresent=j['generatedLastPresent'],runtimeFramesLastQuery=j['runtimeFramesLastQuery'],foreground=j['representativeForegroundWindow'],rrResult=j['rrEvaluateResult'],rrCalls=j['rrEvaluateCalls'],realFrames=j['realFrames'],gpu=timings,api=j['nativeApiWallCosts'])
        record['telemetry']={k:mean([float(r[k]) for r in s]) for k in ['memory.used MiB','clocks.gr MHz','power.draw W','temperature.gpu C']}
        record['memory']={k:mean([float(r[k]) for r in ms]) for k in ['dedicatedBytes','sharedBytes']}
        # PresentMon v1 records application presents. Preserve swapchains separately: summing them double-counts.
        chains={}
        for r in pm:
            try: q=float(r['QPCTime'])*1000 if 'QPCTime' in r else float(r['CPUStartQPC'])
            except (KeyError,ValueError): continue
            if not j['startQpcNanos']/1e6<=q<=j['endQpcNanos']/1e6: continue
            key=r.get('SwapChainAddress','unknown');c=chains.setdefault(key,dict(presents=0,displayedEvents=0));c['presents']+=1
            if r.get('Dropped')=='0':c['displayedEvents']+=1
        record['etwSwapchains']=chains
        out.append(record)
    return sorted(out,key=lambda r:r['phase'])
if __name__=='__main__':
    rows=[]
    for arg in sys.argv[1:]:rows.extend(summarize(Path(arg)))
    print(json.dumps(rows,indent=2,allow_nan=False))
