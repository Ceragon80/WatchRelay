package org.watchrelay.control;

import android.app.job.*;
import android.content.*;
import android.os.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

// Only a private Drive file created by this app can request the fixed export.
public final class ChatJob extends JobService {
    static final int POLL=41403, AGAIN=41404;
    static final String PREFIX="WR_Request_", IDLE=PREFIX+"idle.txt";
    static final AtomicBoolean checking=new AtomicBoolean();
    static final Handler main=new Handler(Looper.getMainLooper());
    static boolean enabled(Context c){
        SharedPreferences p=SyncJob.prefs(c);
        return p.getBoolean("cloud",false)&&p.getInt("interval",0)==0&&p.getBoolean("chat",false);
    }
    static String parse(String name){
        return name.matches("WR_Request_[a-f0-9]{32}\\.txt")?name.substring(PREFIX.length(),name.length()-4):"";
    }
    static String pending(SharedPreferences p,String name){
        String id=parse(name);
        return id.equals(p.getString("chatDone",""))?"":id;
    }
    static JobInfo job(Context c,int id){
        JobInfo.Builder b=new JobInfo.Builder(id,new ComponentName(c,ChatJob.class))
            .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        if(id==POLL)b.setPeriodic(900000);
        else b.setBackoffCriteria(60000,JobInfo.BACKOFF_POLICY_EXPONENTIAL);
        return b.build();
    }
    static void disable(Context c){
        SyncJob.prefs(c).edit().putBoolean("chat",false).remove("chatStatus").apply();
        JobScheduler js=c.getSystemService(JobScheduler.class);
        js.cancel(POLL);js.cancel(AGAIN);
    }
    static String read(Cloud cloud,String id,String folder)throws Exception{
        if(!id.matches("[A-Za-z0-9_-]+"))throw new Cloud.Failure("Проверьте файл запроса");
        JSONObject f=cloud.request("drive/v3/files/"+id+"?fields=name,trashed,ownedByMe,shared,parents",null,null);
        if(f.optBoolean("trashed",true)||!f.optBoolean("ownedByMe")||f.optBoolean("shared",true)
                ||!folder.equals(f.getJSONArray("parents").optString(0)))
            throw new Cloud.Failure("Требуется личный файл запроса в WatchRelay-GB без общего доступа");
        return f.getString("name");
    }
    static void setup(Context context){
        Context c=context.getApplicationContext();
        SharedPreferences p=SyncJob.prefs(c);
        if(!checking.compareAndSet(false,true))return;
        SyncJob.schedule(c,0);
        p.edit().putString("chatStatus","Настраиваем файл запроса…").apply();
        SyncJob.queue.execute(()->{
            try{
                Cloud cloud=new Cloud(c);
                String folder=cloud.folder();
                JSONObject files=cloud.find("'"+folder+"' in parents and name contains 'WR_Request_'");
                if(files.length()>1)throw new Cloud.Failure("Несколько файлов WR_Request_ в папке");
                JSONObject f=files.length()==1?files.getJSONObject(files.keys().next()):
                    cloud.request("drive/v3/files?fields=id","application/json",Cloud.bytes(
                    new JSONObject().put("name",IDLE).put("parents",new JSONArray().put(folder)).put("mimeType","text/plain").toString()));
                String id=f.getString("id");
                String baseline=parse(read(cloud,id,folder));
                main.post(()->{
                    try{
                        if(!p.getBoolean("cloud",false)||p.getInt("interval",0)!=0)return;
                        if(c.getSystemService(JobScheduler.class).schedule(job(c,POLL))!=JobScheduler.RESULT_SUCCESS)
                            throw new IllegalStateException();
                        p.edit().putString("chatFile",id).putString("chatFolder",folder)
                            .putString("chatDone",baseline).putBoolean("chat",true)
                            .putString("chatStatus","Готово · ожидаем новый запрос").apply();
                    }catch(RuntimeException e){p.edit().putString("chatStatus","Проверка команд не зарегистрирована").apply();}
                    finally{checking.set(false);}
                });
            }catch(Exception e){
                checking.set(false);
                p.edit().putString("chatStatus","Автосбор выключен · "+Cloud.explain(e)).apply();
            }
        });
    }
    static void retry(Context c){
        if(!enabled(c))return;
        JobScheduler js=c.getSystemService(JobScheduler.class);
        if(js.getPendingJob(AGAIN)==null)js.schedule(job(c,AGAIN));
    }
    static void check(Context context,SyncJob.Attempt task,Runnable finished){
        Context c=context.getApplicationContext();
        SharedPreferences p=SyncJob.prefs(c);
        if(!enabled(c)||!checking.compareAndSet(false,true)){finished.run();return;}
        Runnable done=()->{checking.set(false);finished.run();};
        SyncJob.queue.execute(()->{
            boolean launched=false;
            try{
                if(task.stopped||!enabled(c))return;
                if(!task.online(c)){retry(c);return;}
                String name=task.command(c);
                if(task.stopped||!enabled(c))return;
                task.request=pending(p,name);
                p.edit().putLong("chatCheck",System.currentTimeMillis()/1000)
                    .putString("chatStatus",task.request.isEmpty()?"Нет новых запросов":"Получен запрос · собираем отчёт").apply();
                if(task.request.isEmpty())return;
                launched=SyncJob.submit(c,()->{
                    if(!task.request.equals(p.getString("chatDone",""))){
                        p.edit().putString("chatStatus","Запрос не выполнен · повторим проверку").apply();
                        if(!Recovery.online(c))retry(c);
                    }
                    done.run();
                },task);
            }catch(Exception e){
                p.edit().putString("chatStatus",Cloud.explain(e)).apply();
                if(!Recovery.online(c))retry(c);
            }finally{if(!launched)done.run();}
        });
    }
    final Map<Integer,SyncJob.Attempt> running=new HashMap<>();
    @Override public boolean onStartJob(JobParameters args){
        if(!enabled(this))return false;
        int id=args.getJobId();
        SyncJob.Attempt task=new SyncJob.Attempt(false);
        running.put(id,task);
        check(this,task,()->main.post(()->{
            if(running.get(id)!=task)return;
            running.remove(id);
            jobFinished(args,id==AGAIN&&enabled(this)&&!Recovery.online(this));
        }));
        return true;
    }
    @Override public boolean onStopJob(JobParameters args){
        SyncJob.Attempt task=running.remove(args.getJobId());
        if(task!=null)task.stopped=true;
        return args.getJobId()==AGAIN&&enabled(this);
    }
}
