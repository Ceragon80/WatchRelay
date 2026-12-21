package org.watchrelay.control;
import android.content.*;
import android.os.Bundle;
import org.json.JSONObject;

public class Result extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        SharedPreferences p=c.getSharedPreferences("relay",0);
        if(i.getAction()==null || !i.getAction().equals("org.watchrelay.reply."+p.getInt("request",0))) return;
        Bundle r=i.getBundleExtra("result");
        String msg="Нет ответа от Python. Проверьте доступ Termux.";
        SharedPreferences.Editor ed=p.edit().remove("busy");
        try {
            if(r!=null && r.getInt("exitCode",-1)==0){
                JSONObject obj=new JSONObject(r.getString("stdout","").trim());
                if(obj.has("error")) msg=obj.getString("error");
                else {
                    msg="Ответ получен";
                    ed.putString("data",obj.toString()).putLong("received",System.currentTimeMillis());
                }
            }
        } catch(Exception ignored) {msg="Не удалось разобрать ответ Termux";}
        ed.putString("message",msg).apply();
    }
}
