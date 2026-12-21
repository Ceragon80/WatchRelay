"""On-device processing of a private, read-only snapshot."""
import datetime as dt, json, sqlite3, collections, statistics, re, hashlib, time, os, tempfile, contextlib
from pathlib import Path
from statistics import mean
from collections import defaultdict
MSK=TZ=dt.timezone(dt.timedelta(hours=3))
INDEX='GB_Health_Index.txt'
MODELS={'Medes-L19L':'W4','Niki-B29W':'Fit5'}
def pack(v):return json.dumps(v,ensure_ascii=False,separators=(',',':'),allow_nan=False)
def stamp(t):return dt.datetime.fromtimestamp(t,TZ).isoformat(timespec='seconds')
def sec(t):return int(t/1000 if t>=10**11 else t)
def write(path,data):path.write_text(data,encoding='utf-8')
def connect(path):
    db=sqlite3.connect(path.as_uri()+'?mode=ro',uri=True)
    db.execute('pragma trusted_schema=off')
    db.execute('pragma query_only=on')
    if db.execute('pragma quick_check(1)').fetchone()!=('ok',):
        db.close()
        raise ValueError('SQLite')
    db.row_factory=sqlite3.Row
    return db
def query(sql):
    rows=[]
    for statement in sql.split(';'):
        if statement.strip():
            rows.extend(json.loads(row[0]) for row in DB.execute(statement))
    return rows
def schema():
    rows=query("""SELECT json_array(t.name,c.name,c.type) FROM sqlite_master AS t JOIN pragma_table_info(t.name) AS c
        WHERE t.type='table' ORDER BY t.name,c.cid;""")
    tables={}
    for t,col,typ in rows:
        if re.fullmatch('[A-Z][A-Z0-9_]*',t) and re.fullmatch('[A-Z_][A-Z0-9_]*',col):
            tables.setdefault(t,{})[col]=typ.upper()
    dev={d:MODELS[m] for d,m in query("SELECT json_array(_id,MODEL) FROM DEVICE;") if m in MODELS and type(d)==int}
    if not dev or len(set(dev.values()))!=len(dev):raise ValueError('Неоднозначные модели часов')
    return tables,dev
def eligible(t):
    return t in ('BATTERY_LEVEL','BASE_ACTIVITY_SUMMARY') or (t.endswith('_SAMPLE') and re.search('^GENERIC_|^HUAWEI_|SLEEP|HEART_RATE|OXYGEN|STRESS|TEMPERATURE|HRV|RESPIRATORY|BLOOD_PRESSURE|ACTIVITY|SPO2|ECG|WEIGHT|VO2',t))
DENY=re.compile(r'GPS|COORD|LATITUDE|LONGITUDE|(?:^|_)(LAT|LON|LNG)(_|$)|LOCATION|ROUTE|TRACK|SECRET|TOKEN|PASSWORD|AUTH|USER_ID|ACCOUNT|PHONE|CONTACT(?!_TIME)|IDENTIFIER|ADDRESS|MAC_|SERIAL|PATH|FILE|PHOTO|NOTES|MESSAGE|PRIVATE|KEY|EMAIL')
def plan(t,cols,tables,ids,lo,hi):
    if not eligible(t):return
    join=''
    owner='s'
    if t.startswith('HUAWEI_WORKOUT_') and 'WORKOUT_ID' in cols and t!='HUAWEI_WORKOUT_SUMMARY_SAMPLE':
        owner='p'
        join=' JOIN HUAWEI_WORKOUT_SUMMARY_SAMPLE p ON p.WORKOUT_ID=s.WORKOUT_ID'
        timing='p.START_TIMESTAMP'
    elif t=='HUAWEI_ECG_DATA_SAMPLE' and ('DEVICE_ID' not in cols or not any(k in cols for k in ('START_TIMESTAMP','START_TIME'))):
        parent='HUAWEI_ECG_SUMMARY_SAMPLE'
        link=next((x for x in ('ECG_ID','SUMMARY_ID','ECG_SUMMARY_ID','RECORD_ID') if x in cols and x in tables.get(parent,{})),None)
        pc=tables.get(parent,{})
        key=next((c for c in ('START_TIMESTAMP','START_TIME','TIMESTAMP','DATE','TIME','END_TIMESTAMP','END_TIME') if c in pc),None)
        if link and key and 'DEVICE_ID' in pc:
            owner='p'
            join=f' JOIN {parent} p ON p."{link}"=s."{link}"'
            if 'DEVICE_ID' in cols:join+=' AND p.DEVICE_ID=s.DEVICE_ID'
            timing='p."'+key+'"'
        elif 'DEVICE_ID' in cols and 'TIMESTAMP' in cols:timing='s.TIMESTAMP'
        else:return
    else:
        if 'DEVICE_ID' not in cols:return
        key=next((c for c in ('TIMESTAMP','START_TIMESTAMP','START_TIME','BED_TIME','DATE','TIME','END_TIMESTAMP','END_TIME') if c in cols),None)
        if not key:return
        timing='s.'+key
    fields=['GB_ID','DAY_TS']
    values=[owner+'.DEVICE_ID',timing]
    for c,kind in cols.items():
        if c=='DEVICE_ID' or (DENY.search(c) and c!='TEMPERATURE_LOCATION'):continue
        ref='s."'+c+'"'
        if t=='HUAWEI_ECG_DATA_SAMPLE' and c in ('DATA','ECG_DATA','SAMPLES','VALUES','ECG_VALUES','ECG_VALUE','VALUE','WAVEFORM','RAW_DATA','ECG_SAMPLES','ECG_SIGNAL','SIGNAL'):
            fields.append(c+'_HEX' if kind=='BLOB' else c)
            values.append(f"CASE WHEN typeof({ref})='blob' THEN hex({ref}) WHEN typeof({ref}) IN ('integer','real') THEN {ref} END")
            continue
        if any(n in kind for n in ('INT','REAL','FLOAT','DOUBLE','NUMERIC','DECIMAL','BOOL')):
            fields.append(c)
            values.append(f"CASE WHEN typeof({ref}) IN ('integer','real') THEN {ref} END")
        elif t=='HUAWEI_ECG_DATA_SAMPLE' and kind=='BLOB' and c in ('DATA','ECG_DATA','SAMPLES','VALUES','ECG_VALUES'):
            fields.append(c+'_HEX')
            values.append(f"CASE WHEN typeof({ref})='blob' THEN hex({ref}) END")
    if t=='HUAWEI_WORKOUT_SUMMARY_ADDITIONAL_VALUES_SAMPLE' and {'KEY','VALUE'}<=set(cols):
        fields+=['KEY','VALUE']
        values+=['s."KEY"','s."VALUE"']
    if t=='BASE_ACTIVITY_SUMMARY' and 'SUMMARY_DATA' in cols:
        fields.append('SUMMARY_DATA')
        values.append('s.SUMMARY_DATA')
    if len(fields)<=2:return
    q=f"""SELECT json_array({','.join(values)}) FROM "{t}" s{join}
        WHERE {owner}.DEVICE_ID IN ({ids}) AND
        (({timing}>={lo} AND {timing}<{hi}) OR ({timing}>={lo*1000} AND {timing}<{hi*1000}))
        ORDER BY {timing},{owner}.DEVICE_ID"""
    if 'TIMESTAMP' in cols and owner=='p':q+=',s.TIMESTAMP'
    if t=='HUAWEI_ECG_DATA_SAMPLE':
        for k in ('ECG_ID','SAMPLE_INDEX','INDEX','SEQUENCE','OFFSET','POSITION','_id'):
            if k in cols:q+=',s."'+k+'"'
    return fields,q+';'
def cleaned(row,fields):
    if fields[-1]=='SUMMARY_DATA':
        try:
            d=json.loads(row[-1] or '{}')
            row[-1]={k:[v['value'],v.get('unit','')] for k,v in d.items()
                if re.fullmatch('[a-zA-Z0-9_]{1,70}',k) and not DENY.search(k.upper())
                and isinstance(v,dict) and type(v.get('value')) in (int,float)
                and isinstance(v.get('unit',''),str) and re.fullmatch('[a-zA-Z0-9_%/ -]{0,40}',v.get('unit',''))}
        except (ValueError,TypeError,AttributeError):row[-1]=None
    if fields[-2:]==['KEY','VALUE']:
        if not re.fullmatch('[A-Za-z_]{1,45}',str(row[-2])) or DENY.search(str(row[-2]).upper()) or not re.fullmatch(r'-?\d{1,9}(\.\d+)?',str(row[-1])):return False
    return True
def describe(rows,fields):
    j={c:i for i,c in enumerate(fields)}
    summary={}
    for k in ('HEART_RATE','RESTING_HEART_RATE','STEPS','SPO','SPO2','STRESS','AVG_HRV','TEMPERATURE','VALUE','BATTERY_LEVEL','LEVEL','SCORE','SLEEP_SCORE','HRV','RESPIRATORY_RATE','BPM'):
        if k not in j:continue
        vals=[]
        for r in rows:
            v=r[j[k]]
            if type(v) not in (int,float) or v<0 or v in (65535,16777215):continue
            if k in ('HEART_RATE','RESTING_HEART_RATE','BPM') and not 1<=v<=254:continue
            if k in ('SPO','SPO2') and not 1<=v<=100:continue
            t=r[j.get('TIMESTAMP',1)]
            t=sec(t) if type(t) in (float,int) else 0
            if not 1000000000<t<10000000000:t=sec(r[1])
            vals.append((t,v))
        if vals:
            vals.sort()
            v=[x[1] for x in vals]
            summary[k]=[len(v),min(v),statistics.median(v),max(v),vals[-1][1],stamp(vals[-1][0])]
    return summary
def sleep_summary(stages,nights):
    out=[]
    for dev,a,b in sorted(nights):
        if not (a<b<=a+86400) or a%60 or b%60:continue
        counts=collections.Counter()
        for i in range(a//60,b//60):
            vals=stages.get((dev,i),set())
            counts[str(next(iter(vals))) if len(vals)==1 else '?']+=1
        out.append([dev,stamp(a),stamp(b),dict(counts)])
    return out
def batches(plans,manifest):
    for t,(fields,sql) in plans.items():
        try:rows=query(sql)
        except (sqlite3.Error,ValueError):
            manifest['issues'][t]='Ошибка чтения'
            continue
        yield t,fields,rows

def dump(out,now,days):
    tables,devices=schema()
    ids=','.join(str(d) for d in devices)
    lo=(now+10800)//86400*86400-10800-(days-1)*86400
    files=collections.defaultdict(list)
    manifest={'version':'WR1','exported_msk':stamp(now),'from_msk':stamp(lo),'devices':devices,'tables':{},'issues':{},'days':{}}
    stages=collections.defaultdict(set)
    nights=set()
    plans={}
    for t,cols in tables.items():
        if not eligible(t):continue
        result=plan(t,cols,tables,ids,lo,now+1)
        if not result:
            manifest['issues'][t]='Нет надёжной привязки времени или устройства'
            continue
        plans[t]=result
    for t,fields,rows in batches(plans,manifest):
        cols=tables[t]
        if t=='HUAWEI_ECG_DATA_SAMPLE':
            signal=[i for i,f in enumerate(fields) if f.removesuffix('_HEX') in ('DATA','ECG_DATA','SAMPLES','VALUES','ECG_VALUES','ECG_VALUE','VALUE','WAVEFORM','RAW_DATA','ECG_SAMPLES','ECG_SIGNAL','SIGNAL')]
            if rows and not any(r[i] is not None and r[i]!='' for i in signal for r in rows):
                manifest['issues'][t]='Строки есть, поле сигнала не подтверждено'
        groups=collections.defaultdict(list)
        for row in rows:
            if row[0] not in devices or not cleaned(row,fields):continue
            ts=sec(row[1])
            day=stamp(ts)[:10]
            dev=devices[row[0]]
            groups[day,dev].append(row)
            if t=='HUAWEI_SLEEP_STAGE_SAMPLE' and 'STAGE' in fields:
                v=row[fields.index('STAGE')]
                if type(v)==int:stages[dev,ts//60].add(v)
            if t=='HUAWEI_SLEEP_STATS_SAMPLE':
                d=dict(zip(fields,row))
                a=sec(d.get('BED_TIME') or 0)
                for k in ('WAKEUP_TIME','RISING_TIME'):
                    b=sec(d.get(k) or 0)
                    if lo<=a<b<=now:
                        nights.add((dev,a,b))
                        break
        manifest['tables'][t]={'rows':sum(map(len,groups.values())),'excluded':[k for k in cols if k not in fields and k!='DEVICE_ID' and k+'_HEX' not in fields]}
        for (day,dev),rr in groups.items():
            name='WR_'+day+'_'+dev
            info=manifest['days'].setdefault(day,{}).setdefault(dev,{'file':name+'.txt','rows':{},'stats':{}})
            info['rows'][t]=len(rr)
            stats=describe(rr,fields)
            if stats:info['stats'][t]=stats
            files[name].append(pack({'table':t,'fields':fields,'n':len(rr)}))
            files[name].extend(pack(r) for r in rr)
    if not manifest['tables'].get('HUAWEI_ACTIVITY_SAMPLE',{}).get('rows'):
        raise RuntimeError('Нет данных активности. Предыдущий индекс сохранён.')
    if manifest['tables'].get('HUAWEI_ECG_SUMMARY_SAMPLE',{}).get('rows') and not manifest['tables'].get('HUAWEI_ECG_DATA_SAMPLE',{}).get('rows'):
        manifest['issues'].setdefault('HUAWEI_ECG_DATA_SAMPLE','Есть сводки, нет строк сигнала за период')
    manifest['sleep_codes_minutes']=sleep_summary(stages,nights)
    manifest['days']=dict(sorted(manifest['days'].items(),reverse=True))
    for name,lines in files.items():
        head={'format':'GB33 JSONL','date_msk':name[3:13],'model':name.split('_')[-1],'devices':devices}
        write(out/(name+'.txt'),pack(head)+'\n'+'\n'.join(lines)+'\n')
    return manifest
QUERY = """
WITH b AS (
 SELECT DEVICE_ID, NAME, SUMMARY_DATA,
 CASE WHEN START_TIME>100000000000 THEN START_TIME/1000 ELSE START_TIME END AS t
 FROM BASE_ACTIVITY_SUMMARY
)
SELECT h.WORKOUT_ID AS wid,h.DEVICE_ID AS did,d.MODEL AS model,d.TYPE_NAME AS kind,
 h.START_TIMESTAMP AS s,h.END_TIMESTAMP AS e,h.WORKOUT_NUMBER AS num,
 h.CALORIES AS cal,h.DURATION AS dur,h.TYPE AS code,NULL AS title,b.SUMMARY_DATA AS summary,
 (SELECT json_group_array(json_array(p.TIMESTAMP,p.HEART_RATE))
 FROM HUAWEI_WORKOUT_DATA_SAMPLE p WHERE p.WORKOUT_ID=h.WORKOUT_ID
 AND p.HEART_RATE BETWEEN 1 AND 254) AS pulse
 FROM HUAWEI_WORKOUT_SUMMARY_SAMPLE h JOIN DEVICE d ON d._id=h.DEVICE_ID
 LEFT JOIN b ON b.DEVICE_ID=h.DEVICE_ID AND b.t=h.START_TIMESTAMP
 WHERE h.END_TIMESTAMP>h.START_TIMESTAMP AND h.END_TIMESTAMP>=?
 ORDER BY h.START_TIMESTAMP DESC,h.WORKOUT_ID DESC
"""
def convert(rows,first,series=False):
    items={}
    for r in rows:
        key=str(r["did"])+"-"+str(r["s"])
        if key in items:
            raise ValueError("Неоднозначное совпадение устройства и времени "+key)
        j=json.loads(r["summary"] or "{}")
        def val(k):
            return j.get(k,{}).get("value")
        kind=r["kind"]
        rank=1 if MODELS.get(r["model"])==first else 2
        points=sorted(json.loads(r["pulse"] or "[]"))
        rates=[v for t,v in points]
        zones={z:val("hrZone"+z) for z in ("WarmUp","FatBurn","Aerobic","Anaerobic","Extreme")}
        active=val("activeSeconds")
        if active is None and r["dur"]>0: active=r["dur"]
        kcal=val("active_calories")
        source="BASE_ACTIVITY_SUMMARY"
        if kcal is None:
            kcal=r["cal"] if r["cal"]>=0 else None
            source="HUAWEI_WORKOUT_SUMMARY_SAMPLE" if kcal is not None else None
        item=dict(id=key,device=kind,model=r["model"],gb_device_id=r["did"],priority=rank,
            workout_id=r["wid"],number=r["num"],title="Workout "+str(r["num"]),huawei_type_raw=r["code"],
            start=stamp(r["s"]),end=stamp(r["e"]),elapsed_s=r["e"]-r["s"],active_s=active,
            active_kcal=kcal,kcal_source=source,summary_hr_bpm={x:val(x+"HR") for x in ("min","average","max")},
            load=val("currentWorkoutLoad"),aerobic_effect=val("aerobicTrainingEffect"),
            recovery_h=val("recoveryTime"),zones_s=zones,altitude_m=[val("minAltitude"),val("maxAltitude")],
            sample_count=len(rates),summary_present=bool(j),overlap=[])
        if active is not None and None not in zones.values():
            item["active_minus_zones_s"]=active-sum(zones.values())
        if rates:
            item["samples_hr_bpm"]=dict(min=min(rates),average=round(mean(rates),2),max=max(rates))
        if series: item["hr_raw_timestamp_bpm"]=points
        items[key]=item
    selected=[]
    for a in sorted(items.values(),key=lambda x:x["priority"]):
        hits=[b for b in selected if a["start"]<b["end"] and b["start"]<a["end"]]
        a["overlap"]=[b["id"] for b in hits]
        if a["active_kcal"] is None or a["priority"]==9 or (hits and not any(b["start"]<=a["start"] and b["end"]>=a["end"] for b in hits)):
            a["status"]="review"
        elif hits: a["status"]="covered"
        else:
            a["status"]="use"
            selected.append(a)
    return list(items.values())

def phone_steps(rows,start,stop,used):
    # Times in milliseconds. Skip contradictory overlapping phone spans.
    sums=defaultdict(float)
    until=-1
    for r in sorted(rows,key=lambda r:(r['a'],r['b'])):
        a,b,v=r['a'],r['b'],r['v']
        if b<=a or v<0:continue
        lo=max(a,start*1000,until)
        until=max(until,b)
        hi=min(b,stop*1000)
        while lo<hi:
            i=lo//60000
            nxt=min(hi,(i+1)*60000)
            if i not in used:sums[i]+=v*(nxt-lo)/(b-a)
            lo=nxt
    return sums


def select(pool,order):
    selected={}
    for minute,by_model in pool.items():
        for model in order:
            values=by_model.get(model,set())
            if len(values)==1:
                selected[minute]=(next(iter(values)),model)
                break
    return selected

def reserve(db,model,manufacturer,start,end,steps):
    spans=list(db.execute("""SELECT s.start_time a,s.end_time b,s.count v,s.app_info_id app
       FROM steps_record_table s JOIN device_info_table d ON d.row_id=s.device_info_id
       WHERE lower(d.manufacturer)=lower(?) AND d.model=? AND s.end_time>? AND s.end_time<=?
       AND s.start_time<s.end_time AND s.count>=0""",(manufacturer,model,start*1000,end*1000)))
    if not spans:return 'empty',0
    if len({r['app'] for r in spans})!=1:return 'ambiguous',0
    fill=phone_steps(spans,start,end,steps)
    for minute,value in fill.items():steps[minute]=(round(value,5),'Phone')
    return 'ready',len(fill)

def minutes(db,phone,start,end,devices,order,issues):
    pools=defaultdict(lambda:defaultdict(lambda:defaultdict(set)))
    columns={r[1].upper() for r in db.execute("PRAGMA table_info(HUAWEI_ACTIVITY_SAMPLE)")}
    cal="CALORIES" if "CALORIES" in columns else "NULL AS CALORIES"
    for row in db.execute(f"""SELECT DEVICE_ID,TIMESTAMP,OTHER_TIMESTAMP,SOURCE,HEART_RATE,STEPS,SPO,RESTING_HEART_RATE,{cal}
        FROM HUAWEI_ACTIVITY_SAMPLE WHERE TIMESTAMP BETWEEN ? AND ?""",(start,end)):
        dev=devices.get(row[0])
        if not dev or 0<row[2]<row[1]:continue
        for key,cap,low in [('HEART_RATE',254,1),('STEPS',65534,0),('CALORIES',65534,0),('SPO',100,1),('RESTING_HEART_RATE',254,1)]:
            v=row[key]
            if key!='RESTING_HEART_RATE' and row[3]!=11:continue
            if type(v)==int and low<=v<=cap:pools[key][row[1]//60][dev].add(v)
    selected={k:select(v,order) for k,v in pools.items()}
    # Activity calories are raw cal. Resolve source conflicts before conversion.
    selected['ACTIVE_KCAL']={k:(v/1000,d) for k,(v,d) in selected.pop('CALORIES',{}).items()}
    steps=selected.setdefault('STEPS',{})
    state,count='off',0
    if phone:
        try:
            from android.os import Build
            with contextlib.closing(connect(phone)) as hc:
                state,count=reserve(hc,str(Build.MODEL),str(Build.MANUFACTURER),start,end,steps)
        except Exception:state='unavailable'
        if state in ('ambiguous','unavailable'):issues['Phone']=state
    return selected,state,count

def daily_energy(points):
    days={}
    for minute,(kcal,device) in sorted(points.items()):
        ts=stamp(minute*60)
        d=days.setdefault(ts[:10],dict(by_device={},minutes=0))
        d['minutes']+=1
        d['by_device'][device]=d['by_device'].get(device,0)+round(kcal*1000)
        d['last_msk']=ts
        d['last_device']=device
    for d in days.values():
        d['total']=sum(d['by_device'].values())/1000
        d['by_device']={k:v/1000 for k,v in d['by_device'].items()}
    return days

def watch_marks(db):
    result={}
    for device,model in db.execute('SELECT _id,MODEL FROM DEVICE'):
        if model not in MODELS:continue
        row=db.execute('''SELECT MAX(CASE WHEN HEART_RATE BETWEEN 1 AND 254 THEN TIMESTAMP END),
                         MAX(CASE WHEN STEPS BETWEEN 0 AND 65534 THEN TIMESTAMP END)
                         FROM HUAWEI_ACTIVITY_SAMPLE WHERE DEVICE_ID=? AND SOURCE=11
                         AND (OTHER_TIMESTAMP<=0 OR OTHER_TIMESTAMP>=TIMESTAMP) AND TIMESTAMP<=?''',
                       (device,int(time.time()))).fetchone()
        result[MODELS[model]]={k:v for k,v in zip(('pulse','steps'),row) if v and v>0}
    return result

def before_fetch(path):
    with contextlib.closing(connect(Path(path))) as db:
        return pack(watch_marks(db))

def fetch_status(before,after,state):
    changed=[device+'.'+key for device,values in after.items() for key,value in values.items()
             if state=='requested' and value>before.get(device,{}).get(key,0)]
    return dict(state=state,advanced=changed,latest_msk={d:{k:stamp(v) for k,v in vals.items()} for d,vals in after.items()})

def generate(folder,first,days,phone,trigger='manual',interval=0,previous_auto=0,request_id='',fetch='off',before='{}'):
    global DB
    base=Path(folder)
    out=base/'out'
    out.mkdir()
    now=int(time.time())
    start=(now+10800)//86400*86400-10800-(days-1)*86400
    order=[first,'Fit5' if first=='W4' else 'W4']
    with contextlib.closing(connect(base/'gb')) as DB:
        m=dump(out,now,days)
        devs=m['devices']
        m['priority']=order+(['Phone'] if phone else [])
        picked,state,count=minutes(DB,base/'hc' if phone else None,start,now,devs,order,m['issues'])
        m['sync']={'trigger':trigger,'interval_min':interval,'previous_auto_drive_msk':stamp(previous_auto) if previous_auto else None}
        m['sync']['watch_fetch']=fetch_status(json.loads(before),watch_marks(DB),fetch)
        if request_id:m['sync']['request_id']=request_id
        m['phone_steps']={'status':state,'minutes_used':count}
        label={'off':'Резерв телефона выключен','empty':'Нет шагов этой модели телефона за период',
               'ambiguous':'Несколько источников телефона, шаги пропущены','unavailable':'Не удалось прочитать шаги Health Connect',
               'ready':f'Телефон проверен · минут резерва за период: {count}'}[state]
        try:
            rows=[r for r in DB.execute(QUERY,(start,)) if r['did'] in devs and r['e']<=now]
            workouts=convert(rows,first)
        except Exception:
            workouts=[]
            m['issues']['Workouts']='Проверьте таблицы тренировок'
    write(out/'WR_Workouts.txt',pack(dict(format='GB_Workouts_v1',exported_at=stamp(now),workouts=workouts)))
    totals={}
    for k,v in picked.get('STEPS',{}).items():
        day=stamp(k*60)[:10]
        d=totals.setdefault(day,defaultdict(float))
        d[v[1]]+=v[0]
    m['steps_msk']={d:{k:round(v,2) for k,v in a.items()} for d,a in totals.items()}
    m['active_kcal_msk']=daily_energy(picked['ACTIVE_KCAL'])
    m['workouts']='WR_Workouts.txt'
    m['minutes']='WR_Minutes.txt'
    with (out/m['minutes']).open('w',encoding='utf-8') as f:
        for i in sorted(set().union(*(v.keys() for v in picked.values()))):
            f.write(pack(dict(time=stamp(i*60),**{k:v[i] for k,v in picked.items() if i in v}))+'\n')
    m['files']={f.name:hashlib.md5(f.read_bytes()).hexdigest() for f in out.iterdir()}
    write(out/INDEX,'WatchRelay | МСК. В WR_Minutes.txt для каждого показателя [значение, источник]. ACTIVE_KCAL — оценка активных ккал по минутам (CALORIES / 1000). Итог active_kcal_msk. Не прибавлять к нему калории тренировок. Шаги Phone — оценка. Не складывать с исходными рядами. Для тренировок учитывать status=use, active_kcal. Проверять issues.\n'+pack(m)+'\n')
    result={'at':now,'watch_fetch':m['sync']['watch_fetch'],'reserve':label,'trigger':trigger,'issues':list(m['issues']),'files':len(m['files'])+1,
            'energy':m['active_kcal_msk'].get(stamp(now)[:10]),
            'steps':m['steps_msk'].get(stamp(now)[:10],{}),'workouts':len(workouts),
            'tables':{k:v['rows'] for k,v in m['tables'].items() if v['rows']},
            'lastWorkout':next((a for a in workouts if a['status']=='use'),None)}
    for d in order:
        info=result[d]={}
        for day in m['days'].values():
            stats=day.get(d,{}).get('stats',{})
            for t,k in [('HUAWEI_ACTIVITY_SAMPLE','HEART_RATE'),('HUAWEI_ACTIVITY_SAMPLE','STEPS'),('BATTERY_LEVEL','LEVEL'),('HUAWEI_STRESS_SAMPLE','STRESS'),('HUAWEI_ACTIVITY_SAMPLE','SPO'),('HUAWEI_HRV_VALUE_SAMPLE','VALUE')]:
                val=stats.get(t,{}).get(k)
                if val and k not in info:info[k]=[val[4],int(dt.datetime.fromisoformat(val[5]).timestamp())]
    return pack(result)
