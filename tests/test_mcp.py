import unittest,sys,tempfile,json,hashlib
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'app/src/main/python'))
import relay_mcp as m
class ReportTest(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder=Path(tmp.name)
        self.allowed=lambda:True
        self.day='2026-01-01'
        self.at=self.day+'T08:00:00+03:00'
        idx=dict(exported_msk=self.at,priority=['Fit5','W4','Phone'],issues={},
                 steps_msk={self.day:{'Fit5':10,'Phone':1}},
                 active_kcal_msk={self.day:{'total':4}},
                 sleep_codes_minutes=[['Fit5','01','07',{'1':10}],['W4','02','08',{'1':22}]],files={})
        for name,obj in [('WR_Minutes.txt',dict(time=self.at,HEART_RATE=[72,'Fit5'])),
                         ('WR_Workouts.txt',dict(workouts=[dict(status='use',end=self.at,active_kcal=3),dict(status='skip',end=self.at,active_kcal=4)]))]:
            data=json.dumps(obj).encode()
            (self.folder/name).write_bytes(data)
            idx['files'][name]=hashlib.md5(data).hexdigest()
        (self.folder/'GB_Health_Index.txt').write_text('header\n'+json.dumps(idx))
    def call(self,n,**args):
        return m.rpc(self,dict(id=1,jsonrpc='2.0',method='tools/call',params=dict(name=n,arguments=args)))
    def data(self,n,**args):
        return json.loads(self.call(n,**args)['result']['content'][0]['text'])['data']
    def test_metrics(self):
        self.assertEqual(self.data('watch_pulse')['bpm'],72)
        self.assertEqual(self.data('watch_sleep')['source'],'Fit5')
        self.assertEqual(self.data('watch_workout')['active_kcal'],3)
        day=self.data('watch_day',date=self.day)
        self.assertEqual(day['active_kcal']['total'],4)
        self.assertEqual(day['steps_by_source']['Phone'],1)
        self.assertIsNone(self.data('watch_day',date='2026-01-02')['active_kcal'])
    def test_locked(self):
        self.allowed=lambda:False
        for n in list(m.TOOLS)[1:]:self.assertTrue(self.call(n)['result']['isError'])
        self.assertIn('error',self.call('read_file'))
        self.assertIn('error',self.call('watch_day',path='test'))
    def test_mixed_reports(self):
        (self.folder/'WR_Minutes.txt').write_text('{}')
        self.assertTrue(self.call('watch_pulse')['result']['isError'])

class HealthTest(unittest.TestCase):
    def test_scoped_http_status(self):
        snap={'ready':False,'components':{'oauth':{'state':'pending'},'control-plane':{'details':{'http_status':403,'last_error':'secret'}}}}
        label=m.health_label(snap)
        self.assertIn('OpenAI: HTTP 403',label)
        self.assertIn('OAuth: ожидание',label)
        self.assertNotIn('secret',label)
    def test_wait_is_not_success(self):
        self.assertIn('запрос ещё не подтверждён',m.health_label({'ready':True}))
        self.assertIn('ответ получен',m.health_label({'components':{'control-plane':{'details':{'last_success':'ok'}}}}))
