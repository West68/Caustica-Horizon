"""Summarize measured real-frame cadence and independently captured Windows present events."""
import argparse,csv,json,math,statistics
from pathlib import Path

def number(value):
    try:
        v=float(value)
        return v if math.isfinite(v) else None
    except (ValueError,TypeError):return None

def cadence(values):
    values=sorted(v for v in values if v is not None and v>0)
    if not values:return None
    k=max(1,math.ceil(len(values)*.01))
    return {'samples':len(values),'p99Ms':values[math.ceil(len(values)*.99)-1],
            'slowestOnePercentMeanMs':sum(values[-k:])/k,
            'onePercentLowFps':1000*k/sum(values[-k:]),'maxMs':values[-1]}

def summarize(root):
    status=json.loads((root/'test-status.json').read_text(encoding='utf-8-sig'))
    steps=[]
    for path in root.glob('*.json'):
        if path.stat().st_size>65536:continue
        m=json.loads(path.read_text(encoding='utf-8-sig'))
        if not isinstance(m,dict) or 'startQpcNanos' not in m:continue
        label=m['label']
        with (root/(label+'-intervals.csv')).open(encoding='utf-8') as intervals:
            m['realCadence']=cadence([number(r['frameIntervalMs']) for r in csv.DictReader(intervals)])
        m['etw']={'presentEvents':0,'displayTimingEvents':0,'swapchains':set(),'displayIntervals':[],'displayLatencies':[],'firstQpcMs':None,'lastQpcMs':None}
        steps.append(m)
    steps.sort(key=lambda m:m['startQpcNanos'])
    csvpath=root/'presentmon.csv'
    pid=json.loads((root/'process.json').read_text())['ProcessId']
    if csvpath.is_file():
        with csvpath.open('rb') as prefix: encoding='utf-16' if prefix.read(2)==b'\xff\xfe' else 'utf-8-sig'
        with csvpath.open(encoding=encoding,newline='') as f:
            for r in csv.DictReader(f):
                if str(r.get('ProcessID'))!=str(pid):continue
                stamp=number(r.get('CPUStartQPCTimeInMs'))
                if stamp is None and r.get('QPCTime'):
                    qpc=number(r['QPCTime']);stamp=qpc*1000 if qpc is not None else None
                if stamp is None:continue
                for m in steps:
                    if not m['startQpcNanos']/1e6<=stamp<m['endQpcNanos']/1e6:continue
                    e=m['etw'];e['presentEvents']+=1;e['swapchains'].add(r['SwapChainAddress']);e['firstQpcMs']=stamp if e['firstQpcMs'] is None else min(e['firstQpcMs'],stamp);e['lastQpcMs']=stamp if e['lastQpcMs'] is None else max(e['lastQpcMs'],stamp)
                    latency=number(r.get('MsUntilDisplayed',r.get('msUntilDisplayed')));interval=number(r.get('MsBetweenDisplayChange',r.get('msBetweenDisplayChange')))
                    if latency is not None and latency>=0 and r.get('Dropped','0') not in ('1','true'):
                        e['displayTimingEvents']+=1;e['displayLatencies'].append(latency)
                        if interval is not None and interval>0:e['displayIntervals'].append(interval)
                    break
    for m in steps:
        e=m['etw'];e['swapchains']=sorted(e['swapchains'])
        e['presentEventsPerSecond']=e['presentEvents']/m['seconds'] if e['presentEvents'] else None
        e['displayTimingEventsPerSecond']=e['displayTimingEvents']/m['seconds'] if e['displayTimingEvents'] else None
        e['captureCoverage']=('no-events' if e['presentEvents']==0 else 'events-captured; inspect capture start against step bounds')
        e['displayCadence']=cadence(e.pop('displayIntervals'))
        v=sorted(e.pop('displayLatencies'));e['presentToDisplayMedianMs']=statistics.median(v) if v else None
        e['presentToDisplayP95Ms']=v[math.ceil(len(v)*.95)-1] if v else None
        e['captureSpanFraction']=(e['lastQpcMs']-e['firstQpcMs'])/(m['seconds']*1000) if e['presentEvents']>1 else 0
    result={'testStatus':status,'measurementNotes':['Real FPS is completed RT application frames / measured wall time.',
        'ETW event rates are independently counted, never real FPS multiplied by the requested multiplier.',
        'Display timing comes from Windows ETW, not an optical scanout or input-to-photon measurement.',
        '1% Low is the reciprocal of the slowest ceil(N/100) mean frame time; P99 is a separate statistic.',
        'GPU composite includes its subspans; incomplete query tail is excluded.'],'steps':steps}
    (root/'measured-summary.json').write_text(json.dumps(result,indent=2,allow_nan=False),encoding='utf-8')
    for m in steps:print(m['label'],round(m['realFps'],2),m['etw']['presentEventsPerSecond'],round(m['realCadence']['onePercentLowFps'],2),m['activeSamples'],m['observations'])

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('directory',type=Path);args=parser.parse_args();summarize(args.directory)
