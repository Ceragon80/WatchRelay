"""Private, read-only MCP session. No TCP listener and no SQL or file arguments."""
import json, os, socket, socketserver, threading, time, datetime as dt, hashlib
from pathlib import Path
from http.server import BaseHTTPRequestHandler
from http.client import HTTPConnection

TOOLS={'relay_status':'Test WatchRelay transport without measurements.',
       'watch_pulse':'Latest recorded pulse with source and measurement time. Check age.',
       'watch_day':'Steps and estimated active kcal by source for a Moscow date. Includes workouts.',
       'watch_sleep':'Last sleep episode with original stage codes and minutes.',
       'watch_workout':'Last selected workout. Do not add its energy to daily totals.'}
MSK=dt.timezone(dt.timedelta(hours=3))
def schema(name):
    fields={'date':{'type':'string','description':'YYYY-MM-DD, Moscow. Default today.'}} if name=='watch_day' else {}
    return dict(name=name,description=TOOLS[name],inputSchema=dict(type='object',properties=fields,additionalProperties=False),
                annotations=dict(readOnlyHint=True,destructiveHint=False,openWorldHint=False))

def read_report(folder,name,args):
    root=Path(folder)
    idx=json.loads((root/'GB_Health_Index.txt').read_text(encoding='utf8').split('\n',1)[1])
    def checked(filename):
        raw=(root/filename).read_bytes()
        if hashlib.md5(raw).hexdigest()!=idx['files'][filename]:raise ValueError()
        return raw.decode()
    now=dt.datetime.now(MSK)
    result=dict(exported_msk=idx['exported_msk'],now_msk=now.isoformat(timespec='seconds'),
                priority=idx['priority'],issue_count=len(idx['issues']),data=None)
    if name=='watch_day':
        day=args.get('date',now.date().isoformat())
        if dt.date.fromisoformat(day).isoformat()!=day:raise ValueError()
        result['data']=dict(date=day,steps_by_source=idx['steps_msk'].get(day),active_kcal=idx['active_kcal_msk'].get(day))
    if name=='watch_pulse':
        for line in reversed(checked('WR_Minutes.txt').splitlines()):
            row=json.loads(line)
            if 'HEART_RATE' in row:
                bpm,source=row['HEART_RATE']
                age=int((now-dt.datetime.fromisoformat(row['time'])).total_seconds())
                if source in ('W4','Fit5') and 1<=bpm<=254 and age>=0:
                    result['data']=dict(bpm=bpm,source=source,time=row['time'],age_s=age,stale=age>1200)
                    break
    if name=='watch_workout':
        rows=json.loads(checked('WR_Workouts.txt'))['workouts']
        r=max((w for w in rows if w['status']=='use'),key=lambda w:w['end'],default=None)
        if r:result['data']={k:r.get(k) for k in ('device','title','start','end','active_s','active_kcal','summary_hr_bpm','load','zones_s')}
    if name=='watch_sleep':
        rows=idx['sleep_codes_minutes']
        if rows:
            d,a,b,counts=max(rows,key=lambda x:x[2])
            for dev in idx['priority']:
                hits=[x for x in rows if x[0]==dev and x[1]<b and x[2]>a]
                if hits:
                    d,a,b,counts=max(hits,key=lambda x:x[2])
                    break
            result['data']=dict(source=d,start=a,end=b,stage_code_minutes=counts)
    return result

def rpc(s,q):
    rid=q.get('id')
    def err(code):return dict(jsonrpc='2.0',id=rid,error=dict(code=code,message='Invalid or unsupported request'))
    if q.get('jsonrpc')!='2.0':return err(-32600)
    if 'id' not in q:return None
    m=q.get('method')
    p=q.get('params',{})
    if not isinstance(p,dict):return err(-32602)
    if m=='initialize':
        v=p.get('protocolVersion')
        out=dict(protocolVersion=v if v in ('2024-11-05','2025-03-26','2025-06-18','2025-11-25') else '2025-06-18',
                 capabilities={'tools':{}},serverInfo={'name':'WatchRelay','version':'1.0-beta9'})
    elif m=='ping':out={}
    elif m=='tools/list':out={'tools':[schema(n) for n in TOOLS]}
    elif m=='tools/call':
        n,args=p.get('name'),p.get('arguments',{})
        if not isinstance(n,str) or n not in TOOLS or not isinstance(args,dict) or set(args)-({'date'} if n=='watch_day' else set()):return err(-32602)
        failed=False
        if n=='relay_status':data={'connected':True,'reports_enabled':s.allowed()}
        elif not s.allowed():data='Reports disabled on phone';failed=True
        else:
            try:data=read_report(s.folder,n,args)
            except Exception:data='Report unavailable or invalid date';failed=True
            if not s.allowed():data='Session closed';failed=True
        out=dict(isError=failed,content=[dict(type='text',text=json.dumps(data,ensure_ascii=False))])
    else:return err(-32601)
    return dict(jsonrpc='2.0',id=rid,result=out)

class Handler(BaseHTTPRequestHandler):
    def log_message(self,*a):pass
    def do_GET(self):self.send_error(405)
    def do_POST(self):
        if self.path!='/mcp' or self.headers.get('Origin'):return self.send_error(403)
        if self.headers.get_content_type()!='application/json':return self.send_error(415)
        try:
            size=int(self.headers.get('Content-Length','0'))
            if not 0<size<=65536:raise ValueError()
            q=json.loads(self.rfile.read(size))
            if not isinstance(q,dict):raise ValueError()
            answer=rpc(self.server,q)
            body=json.dumps(answer).encode() if answer else b''
        except Exception:return self.send_error(400)
        self.send_response(200 if answer else 202)
        self.send_header('Content-Type','application/json')
        self.send_header('Content-Length',str(len(body)))
        self.end_headers()
        self.wfile.write(body)
class Local(socketserver.UnixStreamServer):
    def get_request(self):
        c,a=super().get_request()
        c.settimeout(4)
        return c,('localhost',0)
    def handle_error(self,*a):pass
    def allowed(self):return self.enabled and time.monotonic()<self.deadline
    def stop(self):
        self.enabled=False
        self.shutdown()
        self.server_close()
        Path(self.server_address).unlink(missing_ok=True)
def start(path,folder,enabled):
    Path(path).unlink(missing_ok=True)
    s=Local(path,Handler)
    s.folder=folder
    s.enabled=enabled
    s.deadline=time.monotonic()+600
    threading.Thread(target=s.serve_forever,args=(0.1,),daemon=True).start()
    return s
def request(path,method,url,body=None):
    c=HTTPConnection('localhost',timeout=2)
    c.sock=socket.socket(socket.AF_UNIX)
    try:
        c.sock.settimeout(2)
        c.sock.connect(path)
        c.request(method,url,body,{'Content-Type':'application/json'})
        r=c.getresponse()
        return r.status,r.read(65536)
    finally:c.close()
def ready(path):
    try:return request(path,'GET','/readyz')[0]==200
    except Exception:return False
def health_label(snapshot):
    # Only known categories and numeric HTTP codes are shown; no payloads, URLs, or keys.
    components=snapshot.get('components',{})
    poll=components.get('control-plane',{})
    details=poll.get('details',{})
    status=details.get('http_status')
    if type(status) is int and 400<=status<=599:
        remote='OpenAI: HTTP '+str(status)
    elif details.get('consecutive_failures',0)>0:
        remote='OpenAI: '+{'timeout':'тайм-аут','network_error':'ошибка сети'}.get(details.get('failure_category'),'ошибка запроса')
    elif details.get('last_success'):
        remote='OpenAI: ответ получен'
    elif details.get('last_attempt'):
        remote='OpenAI: ожидание ответа'
    else:
        remote='OpenAI: запрос ещё не подтверждён'
    oauth=components.get('oauth',{}).get('state')
    oauth_label={'pending':'ожидание','failed':'ошибка','complete':'готов','not_advertised':'не объявлен','disabled':'отключён'}.get(oauth,'нет сведений')
    local='Клиент: готов' if snapshot.get('ready') is True else 'Клиент: ожидание готовности'
    return local+' · OAuth: '+oauth_label+' · '+remote

def health_status(path):
    try:
        code,raw=request(path,'GET','/health?details=true')
        if code==200:return health_label(json.loads(raw))
    except Exception:pass
    return 'Диагностика клиента ещё недоступна'

def probe(path):
    for method,params in [('initialize',{}),('tools/list',{}),('tools/call',{'name':'relay_status'}),('tools/call',{'name':'watch_pulse'})]:
        code,b=request(path,'POST','/mcp',json.dumps(dict(jsonrpc='2.0',id=1,method=method,params=params)))
        assert code==200
        result=json.loads(b)['result']
        if method=='tools/list':assert len(result['tools'])==5
        if method=='tools/call':assert result['isError']==(params['name']=='watch_pulse')
    return True
