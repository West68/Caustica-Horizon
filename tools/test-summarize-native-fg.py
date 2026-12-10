"""Offline regression for legacy/modern PresentMon timestamps and dropped display events."""
import csv,importlib.util,json,tempfile,unittest
from pathlib import Path
spec=importlib.util.spec_from_file_location('fg_summary',Path(__file__).with_name('summarize-native-fg.py'))
summary=importlib.util.module_from_spec(spec);spec.loader.exec_module(summary)
class EvidenceTest(unittest.TestCase):
 def test_timestamp_units_and_display_drop_are_independent(self):
  for legacy in (False,True):
   with self.subTest(legacy=legacy),tempfile.TemporaryDirectory() as d:
    r=Path(d);(r/'test-status.json').write_text('{"Success":true}');(r/'process.json').write_text('{"ProcessId":42}')
    m={'label':'on-a','startQpcNanos':100_000_000_000,'endQpcNanos':101_000_000_000,'seconds':1,'realFps':1,'activeSamples':1,'observations':1}
    (r/'on-a.json').write_text(json.dumps(m));(r/'on-a-intervals.csv').write_text('frameIntervalMs\n10\n20\n')
    field='QPCTime' if legacy else 'CPUStartQPCTimeInMs'
    latency='msUntilDisplayed' if legacy else 'MsUntilDisplayed'
    interval='msBetweenDisplayChange' if legacy else 'MsBetweenDisplayChange'
    with (r/'presentmon.csv').open('w',newline='') as f:
     w=csv.DictWriter(f,fieldnames=['ProcessID','SwapChainAddress',field,latency,interval,'Dropped']);w.writeheader()
     for i in range(3):w.writerow({'ProcessID':42,'SwapChainAddress':'0x1',field:(100.01+i*.49)*(1 if legacy else 1000),latency:5,interval:10,'Dropped':int(i==2)})
     w.writerow({'ProcessID':43,'SwapChainAddress':'0x1',field:100.5 if legacy else 100500,latency:5,interval:10,'Dropped':0})
    summary.summarize(r);result=json.loads((r/'measured-summary.json').read_text())['steps'][0]['etw']
    self.assertEqual(3,result['presentEvents']);self.assertEqual(2,result['displayTimingEvents']);self.assertEqual(5,result['presentToDisplayMedianMs']);self.assertGreater(result['captureSpanFraction'],.97)
if __name__=='__main__':unittest.main()
