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
    static volatile boolean busy;
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("standalone",0);}
    static boolean schedule(Context c,int minutes){
        JobScheduler js=c.getSystemService(JobScheduler.class);
        if(minutes==0)js.cancel(ID);
        else if(js.schedule(new JobInfo.Builder(ID,new ComponentName(c,SyncJob.class))
                .setPeriodic(minutes*60000L).setPersisted(true).build())!=JobScheduler.RESULT_SUCCESS)return false;
        prefs(c).edit().putInt("interval",minutes).apply();return true;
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
    static synchronized boolean submit(Context context,Runnable done){
        if(busy)return false;
        busy=true;
        Context c=context.getApplicationContext();
        SharedPreferences p=prefs(c);
        p.edit().putString("state","Чтение базы…").apply();
        queue.execute(()->{
            File dir=new File(c.getNoBackupFilesDir(),"tmp");
            File archive=new File(c.getNoBackupFilesDir(),"reports");
            String phase="Создание временной папки";
            String detail="";
            boolean automatic=done!=null;
            String mode=automatic?"Авто":"Вручную";
            String result="Сбой";
            boolean success=false,late=false;
            try{
                wipe(dir);Files.createDirectories(dir.toPath());
                String uri=p.getString("uri","");
                File gb=new File(dir,"gb");
                phase=uri.isEmpty()?"Копирование Gadgetbridge через ROOT":"Чтение выбранного файла SQLite";
                if(uri.isEmpty())detail=Snapshot.root(Snapshot.GB,gb);else Snapshot.local(c,uri,gb);
                boolean phone=p.getBoolean("phone",false)&&uri.isEmpty();
                if(phone)try{Snapshot.root(Snapshot.HC,new File(dir,"hc"));}
                catch(Exception ignored){wipe(new File(dir,"hc"));}
                phase="Обработка SQLite. Проверьте формат базы и наличие данных";
                p.edit().putString("state","Проверка данных…").apply();
                if(!Python.isStarted())Python.start(new AndroidPlatform(c));
                String json=Python.getInstance().getModule("engine").callAttr("generate",dir.getAbsolutePath(),
                        p.getString("first","Fit5"),p.getInt("days",14),phone,
                        automatic?"scheduled":"manual",p.getInt("interval",0),p.getLong("autoSent",0)).toString();
                JSONObject obj=new JSONObject(json);
                late=System.currentTimeMillis()/1000-latest(obj)>p.getInt("age",30)*60L;
                phase="Сохранение отчёта";
                File old=new File(c.getNoBackupFilesDir(),"old");
                wipe(old);
                if(archive.exists()&&!archive.renameTo(old))throw new IOException();
                if(!new File(dir,"out").renameTo(archive)){old.renameTo(archive);throw new IOException();}
                wipe(old);wipe(dir);
                p.edit().putString("report",json).putString("reserve",obj.optString("reserve")).apply();
                result="Локальный отчёт готов";
                if(p.getBoolean("cloud",false)){
                    phase="Отчёт на телефоне. Диск не подтверждён, проверьте сеть и вход";
                    p.edit().putString("state","Сверка с Google Диском…").apply();
                    try{new Cloud(c).send(archive);}
                    catch(Exception failure){throw new Cloud.Failure(Cloud.explain(failure));}
                    result="Файлы на Диске проверены";
                    long confirmed=System.currentTimeMillis()/1000;
                    SharedPreferences.Editor delivery=p.edit().putLong("sent",confirmed).putString("driveStatus","Диск подключён · файлы проверены");
                    if(automatic)delivery.putLong("autoSent",confirmed);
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
    volatile JobParameters current;
    @Override public boolean onStartJob(JobParameters args){
        current=args;
        return submit(this,()->new Handler(Looper.getMainLooper()).post(()->{
            if(current==args){current=null;jobFinished(args,false);}
        }));
    }
    @Override public boolean onStopJob(JobParameters args){current=null;return false;}
}
