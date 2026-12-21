package org.watchrelay.control;

import java.util.concurrent.TimeUnit;
import java.io.*;
import java.nio.charset.StandardCharsets;

// Same action and bitmask as Gadgetbridge's sync plus recorded workouts.
// No command arguments come from the network. Never connect, reset or stop a device.
final class WatchFetch {
    static final String CMD="unset LD_PRELOAD; /system/bin/pidof nodomain.freeyourgadget.gadgetbridge >/dev/null || exit 21; "+
        "/system/bin/am startservice --user 0 -n nodomain.freeyourgadget.gadgetbridge/.service.DeviceCommunicationService "+
        "-a nodomain.freeyourgadget.gadgetbridge.devices.action.fetch_activity_data --ei data_types 999";
    static boolean accepted(String text,int code){
        return code==0&&text.contains("Starting service:")&&!text.matches("(?is).*(error|exception|denied|failure|not found|not allowed).*");
    }
    static String describe(org.json.JSONObject obj){
        switch(obj.optString("state")){
            case "requested":
                org.json.JSONArray a=obj.optJSONArray("advanced");
                return a!=null&&a.length()>0?"Новые метки · "+a.toString().replace("pulse","пульс").replace("steps","шаги").replace("\"",""):
                    "Запрос отправлен · метки пульса и шагов не изменились";
            case "not_running":return "Gadgetbridge не запущен · данные из базы";
            case "timeout":return "Истекло время запроса · данные из базы";
            case "rejected":return "Ошибка запроса Gadgetbridge · данные из базы";
            case "file":return "Источник · файл SQLite";
            default:return "Без запроса к часам";
        }
    }
    static String request(boolean global){
        Process process=null;
        try{
            ProcessBuilder pb=global?new ProcessBuilder("su","-M","-c",CMD):new ProcessBuilder("su","-c",CMD);
            process=pb.redirectErrorStream(true).start();
            if(!process.waitFor(10,TimeUnit.SECONDS))return "timeout";
            if(process.exitValue()==21)return "not_running";
            byte[] buf=new byte[4096];
            int n=process.getInputStream().read(buf);
            return n>0&&accepted(new String(buf,0,n,StandardCharsets.UTF_8),process.exitValue())?"requested":"rejected";
        }catch(Exception e){return "rejected";}
        finally{if(process!=null)process.destroy();}
    }
}
