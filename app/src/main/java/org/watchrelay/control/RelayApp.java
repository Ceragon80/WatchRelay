package org.watchrelay.control;

import android.app.Application;
import android.content.*;
import android.net.Uri;
import com.google.firebase.*;
import com.google.firebase.messaging.FirebaseMessaging;
import org.json.*;
import java.io.*;

public final class RelayApp extends Application {
    static final String TOPIC="watchrelay_check_v1";
    public void onCreate(){
        super.onCreate();
        SharedPreferences p=SyncJob.prefs(this);
        if(p.contains("fcProject"))start(this);
    }
    static JSONObject options(JSONObject root,String pkg)throws Exception{
        JSONObject info=root.getJSONObject("project_info");
        JSONArray clients=root.getJSONArray("client");
        for(int i=0;i<clients.length();i++){
            JSONObject x=clients.getJSONObject(i),ci=x.getJSONObject("client_info");
            if(!pkg.equals(ci.optJSONObject("android_client_info")==null?"":ci.getJSONObject("android_client_info").optString("package_name")))continue;
            String project=info.getString("project_id"),num=info.getString("project_number");
            String app=ci.getString("mobilesdk_app_id"),key=x.getJSONArray("api_key").getJSONObject(0).getString("current_key");
            if(!project.matches("[a-z][a-z0-9-]{4,29}")||!num.matches("[0-9]+")||!app.startsWith("1:"+num+":android:")||key.isEmpty())throw new IOException();
            return new JSONObject().put("project",project).put("sender",num).put("app",app).put("key",key);
        }
        throw new IOException();
    }
    static void configure(Context c,Uri uri){
        SharedPreferences p=SyncJob.prefs(c);
        try(InputStream in=c.getContentResolver().openInputStream(uri)){
            ByteArrayOutputStream buf=new ByteArrayOutputStream();
            byte[] b=new byte[4096];int n;
            while((n=in.read(b))!=-1){if(buf.size()+n>262144)throw new IOException();buf.write(b,0,n);}
            JSONObject o=options(new JSONObject(buf.toString("UTF-8")),c.getPackageName());
            if(p.contains("fcApp")&&!p.getString("fcApp","").equals(o.getString("app"))){
                p.edit().putString("pushStatus","Уже подключён другой проект").apply();return;
            }
            p.edit().putString("fcProject",o.getString("project")).putString("fcApp",o.getString("app"))
              .putString("fcSender",o.getString("sender")).putString("fcKey",o.getString("key")).putBoolean("push",true).apply();
            start(c);
        }catch(Exception e){p.edit().putString("pushStatus","Нужен google-services.json для "+c.getPackageName()).apply();}
    }
    static synchronized void start(Context c){
        SharedPreferences p=SyncJob.prefs(c);
        try{
            if(!p.contains("fcProject"))return;
            if(FirebaseApp.getApps(c).isEmpty())FirebaseApp.initializeApp(c,new FirebaseOptions.Builder()
                .setProjectId(p.getString("fcProject","")).setApplicationId(p.getString("fcApp",""))
                .setGcmSenderId(p.getString("fcSender","")).setApiKey(p.getString("fcKey","")).build());
            boolean enable=p.getBoolean("push",false);
            FirebaseMessaging f=FirebaseMessaging.getInstance();
            f.setAutoInitEnabled(enable);
            if(!enable){f.unsubscribeFromTopic(TOPIC);p.edit().putString("pushStatus","Push выключен").apply();return;}
            p.edit().putString("pushStatus","Регистрация Firebase…").apply();
            f.subscribeToTopic(TOPIC).addOnCompleteListener(t->{
                if(p.getBoolean("push",false))p.edit().putString("pushStatus",t.isSuccessful()?
                    "Подписка активна · нужен отправитель Google Apps Script":"Ошибка подписки · проверьте настройки проекта").apply();
            });
        }catch(Exception e){p.edit().putString("pushStatus","Ошибка Firebase · "+e.getClass().getSimpleName()).apply();}
    }
}
