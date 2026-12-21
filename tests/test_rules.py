import sys,unittest,time,tempfile,sqlite3,json
from pathlib import Path
sys.path.insert(0,"app/src/main/python")
import engine as e

class RuleTests(unittest.TestCase):
    def test_priority(self):
        p={1:{'W4':{0},'Fit5':{9}},2:{'W4':{1,2},'Fit5':{4}}}
        self.assertEqual(e.select(p,['W4','Fit5']),{1:(0,'W4'),2:(4,'Fit5')})
        self.assertEqual(e.select(p,['Fit5','W4'])[1],(9,'Fit5'))
    def test_active_energy(self):
        db=sqlite3.connect(':memory:')
        db.row_factory=sqlite3.Row
        db.executescript("""
        CREATE TABLE HUAWEI_ACTIVITY_SAMPLE(DEVICE_ID,TIMESTAMP,OTHER_TIMESTAMP,SOURCE,HEART_RATE,STEPS,SPO,RESTING_HEART_RATE,CALORIES);
        INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES
        (1,60,120,11,-1,0,-1,-1,888),(2,60,120,11,-1,0,-1,-1,590),
        (2,120,60,11,-1,0,-1,-1,590),(1,120,180,11,-1,0,-1,-1,410),
        (2,180,240,11,-1,0,-1,-1,0),(1,180,240,11,-1,0,-1,-1,999),
        (2,240,300,11,-1,0,-1,-1,65535),(1,240,300,11,-1,0,-1,-1,-1),
        (2,300,360,13,-1,0,-1,-1,399);
        """)
        data=e.minutes(db,None,0,400,{1:'W4',2:'Fit5'},['Fit5','W4'],{})[0]['ACTIVE_KCAL']
        self.assertEqual(data,{1:(.59,'Fit5'),2:(.41,'W4'),3:(0,'Fit5')})
        summary=e.daily_energy(data)['1970-01-01']
        self.assertEqual((summary['total'],summary['minutes']),(1,3))
        self.assertEqual(summary['by_device'],{'Fit5':.59,'W4':.41})
        self.assertEqual(e.daily_energy({}),{})
        db.close()

    def test_phone(self):
        r=[dict(a=0,b=120000,v=20)]*2
        self.assertEqual(e.phone_steps(r,0,120,{0}),{1:10})
    def test_export(self):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)
            db=sqlite3.connect(p/'gb')
            t=int(time.time())-90
            db.executescript(f"""
CREATE TABLE DEVICE (_id INTEGER, MODEL TEXT,TYPE_NAME TEXT);
INSERT INTO DEVICE VALUES (7,'Medes-L19L','HUAWEIWATCH4PRO'),(8,'Niki-B29W','HUAWEIWATCHFIT5PRO');
CREATE TABLE HUAWEI_ACTIVITY_SAMPLE (DEVICE_ID INTEGER,TIMESTAMP INTEGER,OTHER_TIMESTAMP INTEGER,SOURCE INTEGER,STEPS INTEGER,HEART_RATE INTEGER,SPO INTEGER,RESTING_HEART_RATE INTEGER,USER_ID INTEGER);
INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES (7,{t},0,11,4,255,0,0,777),(8,{t},0,11,9,65,99,66,777);
CREATE TABLE HUAWEI_ECG_SUMMARY_SAMPLE(DEVICE_ID INTEGER,ECG_ID INTEGER,START_TIMESTAMP INTEGER);
INSERT INTO HUAWEI_ECG_SUMMARY_SAMPLE VALUES (8,1,{t});
CREATE TABLE HUAWEI_ECG_DATA_SAMPLE(ECG_ID INTEGER,TIME_DELTA INTEGER,VALUE REAL);
INSERT INTO HUAWEI_ECG_DATA_SAMPLE VALUES(1,1,-1.2);
CREATE TABLE HUAWEI_WORKOUT_SUMMARY_SAMPLE(WORKOUT_ID INTEGER,DEVICE_ID INTEGER,START_TIMESTAMP INTEGER,END_TIMESTAMP INTEGER,WORKOUT_NUMBER INTEGER,CALORIES INTEGER,DURATION INTEGER,TYPE INTEGER);
INSERT INTO HUAWEI_WORKOUT_SUMMARY_SAMPLE VALUES(1,8,{t},{t+10},3,7,10,1);
CREATE TABLE HUAWEI_WORKOUT_DATA_SAMPLE(WORKOUT_ID INTEGER,TIMESTAMP INTEGER,HEART_RATE INTEGER);
INSERT INTO HUAWEI_WORKOUT_DATA_SAMPLE VALUES(1,{t},68);
CREATE TABLE BASE_ACTIVITY_SUMMARY (DEVICE_ID INTEGER,NAME TEXT,START_TIME INTEGER,SUMMARY_DATA TEXT);
INSERT INTO BASE_ACTIVITY_SUMMARY VALUES(8,'private-title',{t*1000},'{{"active_calories":{{"value":8}}}}');
""")
            db.close()
            result=json.loads(e.generate(tmp,'W4',3,False))
            self.assertEqual(result['issues'],[])
            self.assertEqual(result['lastWorkout']['active_kcal'],8)
            self.assertEqual(result['tables']['HUAWEI_ECG_DATA_SAMPLE'],1)
            raw=(p/'out'/'WR_Minutes.txt').read_text()
            self.assertEqual(json.loads(raw)['HEART_RATE'],[65,'Fit5'])
            self.assertEqual(json.loads(raw)['STEPS'],[4,'W4'])
            for f in (p/'out').glob('WR_*'):
                self.assertNotIn('private-title',f.read_text())
                self.assertNotIn('USER_ID',f.read_text())
            self.assertNotIn('ACTIVE_KCAL',json.loads(raw))
            (p/'out').rename(p/'old')
            with sqlite3.connect(p/'gb') as changed:
                changed.execute("INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES (8,?,0,11,3,78,99,66,777)",(t+65,))
            fresh=json.loads(e.generate(tmp,'Fit5',3,False,'network_retry',15,t))
            self.assertEqual(fresh['trigger'],'network_retry')
            self.assertEqual(fresh['Fit5']['HEART_RATE'][0],78)
            index=json.loads((p/'out'/'GB_Health_Index.txt').read_text().strip().splitlines()[-1])
            self.assertEqual(index['sync']['trigger'],'network_retry')
            self.assertEqual(index['sync']['previous_auto_drive_msk'],e.stamp(t))
    def test_phone_only_fills_uncovered_minutes(self):
        db=sqlite3.connect(':memory:')
        db.row_factory=sqlite3.Row
        db.executescript("""
        CREATE TABLE device_info_table(row_id,manufacturer,model);
        INSERT INTO device_info_table VALUES(1,'Xiaomi','Test');
        CREATE TABLE steps_record_table(device_info_id,start_time,end_time,count,app_info_id);
        INSERT INTO steps_record_table VALUES(1,0,180000,60,8);
        """)
        steps=e.select({0:{'Fit5':{8},'W4':{3}},1:{'W4':{0}}},['Fit5','W4'])
        self.assertEqual(e.reserve(db,'Test','xiaomi',0,180,steps),('ready',1))
        self.assertEqual(steps,{0:(8,'Fit5'),1:(0,'W4'),2:(20,'Phone')})
        db.execute('INSERT INTO steps_record_table VALUES(1,0,60000,4,9)')
        self.assertEqual(e.reserve(db,'Test','xiaomi',0,180,{}),('ambiguous',0))
        db.close()

    def test_watch_marks(self):
        db=sqlite3.connect(':memory:')
        db.executescript("""
        CREATE TABLE DEVICE(_id, MODEL);
        INSERT INTO DEVICE VALUES (1,'Medes-L19L'),(2,'Niki-B29W');
        CREATE TABLE HUAWEI_ACTIVITY_SAMPLE(DEVICE_ID,TIMESTAMP,OTHER_TIMESTAMP,SOURCE,HEART_RATE,STEPS);
        INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES (2,100,160,11,80,0),(2,200,260,11,255,1),
          (2,300,240,11,99,3),(1,100,160,13,70,2);
        """)
        before=e.watch_marks(db)
        self.assertEqual(before,{'Fit5':{'pulse':100,'steps':200},'W4':{}})
        self.assertFalse(e.fetch_status(before,before,'requested')['advanced'])
        db.execute('INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES(2,400,460,11,87,-1)')
        self.assertEqual(e.fetch_status(before,e.watch_marks(db),'requested')['advanced'],['Fit5.pulse'])
        self.assertFalse(e.fetch_status(before,e.watch_marks(db),'rejected')['advanced'])
        db.close()
