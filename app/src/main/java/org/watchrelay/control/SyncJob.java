package org.watchrelay.control;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.os.*;
import java.util.concurrent.*;
import java.io.*;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;
import com.chaquo.python.*;
import com.chaquo.python.android.AndroidPlatform;
import org.json.*;

public final class SyncJob extends JobService {
    static final ExecutorService queue=Executors.newSingleThreadExecutor();
    static final int ID=41401;
    static volatile boolean busy, recovering;
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("standalone",0);}
    static boolean schedule(Context c,int minutes){
        JobScheduler js=c.getSystemService(JobScheduler.class);
        if(minutes==0)js.cancel(ID);
        else if(js.schedule(new JobInfo.Builder(ID,new ComponentName(c,SyncJob.class))
                .setPeriodic(minutes*60000L).setPersisted(true).build())!=JobScheduler.RESULT_SUCCESS)return false;
        if(minutes>0)ChatJob.disable(c);
        prefs(c).edit().putInt("interval",minutes).apply();Recovery.configure(c);return true;
    }
    static String at(long ts){
        if(ts<=0)return "нет данных";
        SimpleDateFormat fmt=new SimpleDateFormat("dd.MM HH:mm",Locale.ROOT);
        fmt.setTimeZone(TimeZone.getTimeZone("Europe/Moscow"));
        return fmt.format(new Date(ts*1000));
    }
    static void wipe(File f){
        File[] children=f.listFiles();
        if(children!=null)for(File x:children)wipe(x);
        f.delete();
    }
    static void alert(Context c,String text){
        try{
            NotificationManager nm=c.getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("sync","Задержки и ошибки",3));
            if(text==null){nm.cancel(ID);return;}
            nm.notify(ID,new Notification.Builder(c,"sync").setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("WatchRelay").setContentText(text).setOnlyAlertOnce(true)
                    .setContentIntent(PendingIntent.getActivity(c,0,new Intent(c,MainActivity.class),PendingIntent.FLAG_IMMUTABLE))
                    .setAutoCancel(true).build());
        }catch(Exception ignored){}
    }
    static long time(JSONObject obj,String key){
        JSONArray a=obj==null?null:obj.optJSONArray(key);
        return a==null?0:a.optLong(1);
    }
    static long latest(JSONObject r){
        long t=0;
        for(String d:new String[]{"W4","Fit5"})
            for(String k:new String[]{"HEART_RATE","STEPS"})t=Math.max(t,time(r.optJSONObject(d),k));
        return t;
    }
    static boolean submit(Context context,Runnable done){
        return submit(context,done,null);
    }
    static class Attempt {
        final boolean retry;
        String request="";
        boolean allowed(Context c){return !stopped && (request.isEmpty()?Recovery.enabled(c):ChatJob.enabled(c));}
        volatile boolean stopped;
        Attempt(boolean retry){this.retry=retry;}
        String command(Context c)throws Exception{
            SharedPreferences p=prefs(c);
            return ChatJob.read(new Cloud(c),p.getString("chatFile",""),p.getString("chatFolder",""));
        }
        void observe(Context c){Recovery.configure(c);}
        boolean online(Context c){return Recovery.online(c);}
        void deliver(Context c,File reports,Runnable guard)throws Exception{
            new Cloud(c).send(reports,guard);
        }
    }
    static synchronized boolean submit(Context context,Runnable done,Attempt task){
        return submit(context,done,task,false);
    }
    static void localOnly(Context c){submit(c,null,null,true);}
    private static synchronized boolean submit(Context context,Runnable done,Attempt task,boolean local){
        if(busy)return false;
        final boolean retry=task!=null&&task.retry;
        final boolean automatic=task!=null;
        final Attempt attempt=automatic?task:new Attempt(false);
        final boolean chat=!attempt.request.isEmpty();
        if(chat&&!attempt.allowed(context))return false;
        attempt.observe(context);
        if(retry&&!Recovery.pending(context))return false;
        final long epoch=Recovery.losses;
        busy=true;
        Context c=context.getApplicationContext();
        SharedPreferences p=prefs(c);
        p.edit().putString("state","Чтение базы…").apply();
        queue.execute(()->{
            File dir=new File(c.getNoBackupFilesDir(),"tmp");
            File archive=new File(c.getNoBackupFilesDir(),"reports");
            String phase="Создание временной папки";
            String detail="";

            String mode=chat?"Запрос чата":retry?"Повтор после сбоя":automatic?"Авто":"Вручную";
            String result="Сбой";
            boolean success=false,late=false;
            try{
                wipe(dir);Files.createDirectories(dir.toPath());
                String uri=p.getString("uri","");
                File gb=new File(dir,"gb");
                phase=uri.isEmpty()?"Копирование Gadgetbridge через ROOT":"Чтение выбранного файла SQLite";
                if(uri.isEmpty())detail=Snapshot.root(Snapshot.GB,gb);else Snapshot.local(c,uri,gb);
                String fetch=uri.isEmpty()?"off":"file",baseline="{}";
                if(uri.isEmpty()&&(chat||!automatic)&&p.getBoolean("watchFetch",true)){
                    phase="Проверка меток до синхронизации";
                    synchronized(Python.class){if(!Python.isStarted())Python.start(new AndroidPlatform(c));}
                    baseline=Python.getInstance().getModule("engine").callAttr("before_fetch",gb.getAbsolutePath()).toString();
                    if(chat&&!attempt.allowed(c))throw new CancellationException();
                    p.edit().putString("state","Запрос к Gadgetbridge…").apply();
                    fetch=WatchFetch.request(detail.startsWith("su -M"));
                    if(fetch.equals("requested")){
                        p.edit().putString("state","Ждём данные часов · до 20 секунд…").apply();
                        for(int i=0;i<20;i++){
                            if(chat&&!attempt.allowed(c))throw new CancellationException();
                            Thread.sleep(1000);
                        }
                        phase="Повторное чтение Gadgetbridge";
                        wipe(dir);Files.createDirectories(dir.toPath());
                        detail=Snapshot.root(Snapshot.GB,gb);
                    }
                }
                boolean phone=p.getBoolean("phone",false)&&uri.isEmpty();
                if(phone)try{Snapshot.root(Snapshot.HC,new File(dir,"hc"));}
                catch(Exception ignored){wipe(new File(dir,"hc"));}
                phase="Обработка SQLite. Проверьте формат базы и наличие данных";
                p.edit().putString("state","Проверка данных…").apply();
                synchronized(Python.class){if(!Python.isStarted())Python.start(new AndroidPlatform(c));}
                String json=Python.getInstance().getModule("engine").callAttr("generate",dir.getAbsolutePath(),
                        p.getString("first","Fit5"),p.getInt("days",14),phone,
                        chat?"chat_request":retry?"network_retry":automatic?"scheduled":"manual",p.getInt("interval",0),p.getLong("autoSent",0),attempt.request,fetch,baseline).toString();
                JSONObject obj=new JSONObject(json);
                if(chat||!automatic)detail+=" · "+WatchFetch.describe(obj.getJSONObject("watch_fetch"));
                late=System.currentTimeMillis()/1000-latest(obj)>p.getInt("age",30)*60L;
                phase="Сохранение отчёта";
                File old=new File(c.getNoBackupFilesDir(),"old");
                wipe(old);
                if(archive.exists()&&!archive.renameTo(old))throw new IOException();
                if(!new File(dir,"out").renameTo(archive)){old.renameTo(archive);throw new IOException();}
                wipe(old);wipe(dir);
                p.edit().putString("report",json).putString("reserve",obj.optString("reserve")).apply();
                result="Локальный отчёт готов";
                if(chat&&!attempt.allowed(c))throw new CancellationException();
                if(!local&&p.getBoolean("cloud",false)){
                    phase="Отчёт на телефоне. Диск не подтверждён, проверьте сеть и вход";
                    p.edit().putString("state","Сверка с Google Диском…").apply();
                    Runnable guard=()->{
                        if(!p.getBoolean("cloud",false)||(automatic&&!attempt.allowed(c)))
                            throw new CancellationException();
                        if(epoch!=Recovery.losses||!attempt.online(c))throw new IllegalStateException("offline");
                    };
                    try{
                        guard.run();
                        attempt.deliver(c,archive,guard);
                        guard.run();
                    }catch(Exception failure){
                        if(failure instanceof CancellationException)throw new Cloud.Failure("Отправка остановлена");
                        boolean offline=!attempt.online(c)||epoch!=Recovery.losses;
                        if(Recovery.enabled(c)&&(offline||Cloud.transientError(failure))){
                            Recovery.request(c,offline?0:60000);
                            throw new Cloud.Failure(offline?"Связь прервалась · при восстановлении соберём новый отчёт":
                                Cloud.explain(failure)+" · повтор с новыми данными");
                        }
                        Recovery.clear(c);
                        throw new Cloud.Failure(Cloud.explain(failure));
                    }
                    synchronized(Recovery.class){
                        if(epoch==Recovery.losses)Recovery.clear(c);
                    }
                    result="Файлы на Диске проверены";
                    long confirmed=System.currentTimeMillis()/1000;
                    SharedPreferences.Editor delivery=p.edit().putLong("sent",confirmed).putString("driveStatus","Диск подключён · файлы проверены");
                    if(chat)delivery.putString("chatDone",attempt.request).putLong("chatSent",confirmed)
                        .putString("chatStatus","Ответ подтверждён · "+at(confirmed));
                    else if(automatic)delivery.putLong("autoSent",confirmed);
                    delivery.apply();
                }
                success=true;
                if(late)result+=" · данные часов устарели";
                if(obj.getJSONArray("issues").length()>0)result+=" · есть ограничения";
            }catch(Exception|LinkageError ex){
                result=ex instanceof Snapshot.Problem ? ex.getMessage() : phase+" ("+ex.getClass().getSimpleName()+")";
                if(ex instanceof Cloud.Failure){result="Отчёт сохранён локально · "+ex.getMessage();p.edit().putString("driveStatus",ex.getMessage()).apply();}
                if(ex instanceof IOException && !(ex instanceof Snapshot.Problem)){
                    String why=String.valueOf(ex.getMessage());
                    for(String code:new String[]{"ENOSPC","EACCES","EPERM","ENOENT","EPIPE","EROFS","EIO"})
                        if(why.contains(code))result+=" · "+code;
                }
                if(ex instanceof PyException){
                    String why=String.valueOf(ex.getMessage());
                    for(String code:new String[]{"database is locked","unable to open database file","database disk image is malformed","no such table","no such column","no such function","Нет данных активности","Неоднозначные модели часов","MemoryError"})
                        if(why.contains(code))result+=" · "+code;
                }
                if(ex instanceof IOException && String.valueOf(ex.getMessage()).matches("HTTP [0-9]{3}"))result+=" "+ex.getMessage();
            }finally{
                wipe(dir);
                alert(c,!success||late?result:null);
                if(!detail.isEmpty())result+=" · "+detail;
                result=mode+" · "+result;
                String log=at(System.currentTimeMillis()/1000)+"  "+result+"\n"+p.getString("log","");
                busy=false;
                p.edit().putString("log",log.substring(0,Math.min(2400,log.length()))).putString("state",result).apply();
                if(done!=null)done.run();
            }
        });
        return true;
    }
    private final Map<Integer,Attempt> running=new HashMap<>();
    @Override public boolean onStartJob(JobParameters args){
        int id=args.getJobId();
        boolean retry=id==Recovery.ID;
        if(retry&&!Recovery.pending(this))return false;
        if(!retry&&prefs(this).getInt("interval",0)==0)return false;
        if(retry)recovering=true;
        Attempt task=new Attempt(retry);
        Runnable finish=()->new Handler(Looper.getMainLooper()).post(()->{
            if(running.get(id)!=task)return;
            running.remove(id);
            if(retry)recovering=false;
            jobFinished(args,retry&&Recovery.pending(this));
        });
        running.put(id,task);
        if((retry&&!Recovery.online(this))||!submit(this,finish,task))finish.run();
        return true;
    }
    @Override public boolean onStopJob(JobParameters args){
        Attempt task=running.remove(args.getJobId());
        if(task!=null)task.stopped=true;
        if(args.getJobId()==Recovery.ID){
            recovering=false;
            return Recovery.pending(this);
        }
        if(task!=null&&Recovery.enabled(this))Recovery.request(this,60000);
        return false;
    }
}
