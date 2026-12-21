package org.watchrelay.control;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

public class MainActivity extends Activity {
    static final String PERM="com.termux.permission.RUN_COMMAND";
    static final int ink=0xff143c40, teal=0xff04695e, muted=0xff456465, paper=0xfff0f5f3;
    SharedPreferences p;
    LinearLayout root;
    ScrollView scroll;
    Handler timer=new Handler(Looper.getMainLooper());
    final Runnable tick=new Runnable(){ public void run(){ draw();timer.postDelayed(this,30000); }};
    final SharedPreferences.OnSharedPreferenceChangeListener listener=(prefs,k)->{
        timer.removeCallbacks(tick);timer.postDelayed(tick,120);
    };
    int dp(int x){return Math.round(x*getResources().getDisplayMetrics().density);}
    GradientDrawable bg(int color,int radius){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;
    }
    LinearLayout card(int color){
        LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18),dp(15),dp(18),dp(15));c.setBackground(bg(color,21));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(12);
        root.addView(c,lp);return c;
    }
    TextView label(LinearLayout c,String text,int size,int color,boolean bold){
        TextView v=new TextView(this);v.setText(text);v.setTextSize(size);v.setTextColor(color);
        v.setPadding(0,dp(3),0,dp(4));if(bold)v.setTypeface(Typeface.DEFAULT_BOLD);
        c.addView(v);return v;
    }
    void button(LinearLayout c,String text,boolean primary,Runnable action){
        Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextSize(15);
        b.setBackground(bg(primary?teal:0xffe1f1eb,14));b.setTextColor(primary?Color.WHITE:ink);
        b.setOnClickListener(v->action.run());b.setMinHeight(dp(48));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);c.addView(b,lp);
    }
    String at(long t){
        if(t<=0)return "нет данных";
        java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("dd.MM HH:mm",Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("Europe/Moscow"));return f.format(new Date(t*1000));
    }
    String name(String key){return key.equals("W4")?"Watch 4 Pro":"Fit 5 Pro";}
    boolean granted(){return checkSelfPermission(PERM)==PackageManager.PERMISSION_GRANTED;}
    public void onCreate(Bundle b){
        super.onCreate(b);p=getSharedPreferences("relay",0);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        scroll=new ScrollView(this);scroll.setBackgroundColor(paper);
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        scroll.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;
        });
        root.setPadding(dp(16),dp(18),dp(16),dp(28));scroll.addView(root);setContentView(scroll);
    }
    protected void onResume(){super.onResume();p.registerOnSharedPreferenceChangeListener(listener);tick.run();}
    protected void onPause(){p.unregisterOnSharedPreferenceChangeListener(listener);timer.removeCallbacks(tick);super.onPause();}
    void draw(){
        int y=scroll.getScrollY();root.removeAllViews();
        JSONObject obj;
        try{obj=new JSONObject(p.getString("data","{}"));}catch(Exception e){obj=new JSONObject();}
        long now=System.currentTimeMillis()/1000;
        int limit=p.getInt("limit",15);
        String first=p.getString("first","W4");
        String[] devices={first,first.equals("W4")?"Fit5":"W4"};
        long busy=p.getLong("busy",0);
        boolean waiting=busy>0 && now-busy< p.getInt("timeout",45);
        label(root,"WatchRelay",28,ink,true);
        label(root,"Синхронизация  /  МСК",14,muted,false).setPadding(0,0,0,dp(15));
        LinearLayout c=card(ink);
        String source="";
        for(String d:devices){
            JSONObject dev=obj.optJSONObject(d);
            if(dev==null)continue;
            long ts=dev.optLong("when");
            if(ts>0 && now>=ts && now-ts<=limit*60L){source=d;break;}
        }
        boolean seen=obj.has("enabled");
        label(c,!seen?"ПЕРВОЕ ПОДКЛЮЧЕНИЕ":source.isEmpty()?"НЕТ СВЕЖЕГО ПУЛЬСА":name(source),14,0xff99ebcc,true);
        label(c,!seen?"Связь с Termux":source.isEmpty()?"— уд/мин":obj.optJSONObject(source).optInt("hr")+" уд/мин",31,Color.WHITE,true);
        if(!source.isEmpty())label(c,"Измерение "+at(obj.optJSONObject(source).optLong("when")),15,Color.WHITE,false);
        label(c,seen?"Индекс на "+at(obj.optLong("at")):"Нужен HealthExport 3.3.1",14,0xffc7e9e3,false);
        c=card(Color.WHITE);
        label(c,waiting?"Выполняется…":busy>0?"Нет ответа. Проверьте настройки.":p.getString("message","Статус не запрашивался"),16,ink,true);
        if(seen){
            label(c,"Проверка "+at(p.getLong("received",0)/1000)+"\nПроцесс при проверке "+(obj.optBoolean("running")?"работал":"остановлен")+"\nФайлов "+obj.optInt("files")+"  ·  Ограничений "+obj.optInt("issues"),14,muted,false);
        }
        if(!waiting){
            button(c,granted()?"Проверить состояние":"Разрешить связь с Termux",true,()->runOp("status"));
            if(granted())button(c,"Выгрузить 14 дней на Диск",false,()->confirm("once","Отправить данные часов, включая доступные ЭКГ, в настроенную папку Google Диска?"));
        }
        for(String d:devices){
            JSONObject j=obj.optJSONObject(d);if(j==null)continue;
            c=card(Color.WHITE);label(c,name(d),18,ink,true);
            label(c,"Последняя активность или пульс  "+at(j.optLong("last"))+"\nПульс  "+j.optString("hr","—")+"  ·  "+at(j.optLong("when"))+"\nЗаряд  "+j.optString("battery","—")+"%  ·  "+at(j.optLong("batteryTime")),14,muted,false);
        }
        c=card(Color.WHITE);label(c,"Правила экрана",19,ink,true);
        label(c,"Показывать последний пульс с первых часов. При пропуске переходить ко вторым. Настройки дневника не меняются.",14,muted,false);
        button(c,"Первый источник  ·  "+name(first),false,()->pick(true));
        button(c,"Свежесть пульса  ·  "+limit+" мин",false,()->pick(false));
        c=card(Color.WHITE);label(c,"Автозапуск экспорта",19,ink,true);
        label(c,"Только HealthExport 3.3.1. Основная сводка и тренировки управляются отдельно.",14,muted,false);
        if(seen)label(c,"Включён  "+(obj.optBoolean("enabled")?"да":"нет")+"  ·  Файл запуска  "+(obj.optBoolean("boot")?"есть":"нет")+"\nПланировщик  "+(!obj.has("job")?"нет подтверждения":obj.optBoolean("job")?"зарегистрирован":"задание отсутствует"),14,muted,false);
        if(!waiting&&granted()){
            button(c,"Включить и проверить запуск",true,()->confirm("install","Запустить HealthExport с отправкой данных, включая ЭКГ, на настроенный Google Диск каждые 5 минут и зарегистрировать фоновую проверку?"));
            button(c,"Остановить экспорт",false,()->confirm("stop","Отключить запуск HealthExport и его задание? Начатый цикл может завершиться."));
        }
        c=card(Color.WHITE); label(c,"Подключение",18,ink,true);
        label(c,"В Termux включите allow-external-apps=true в ~/.termux/termux.properties и выполните termux-reload-settings. Разрешение RUN_COMMAND даёт широкие права запуска команд. Выдавайте его только проверенной сборке.",14,muted,false);
        button(c,"Открыть Termux",false,()->{
            Intent i=getPackageManager().getLaunchIntentForPackage("com.termux");
            if(i!=null)startActivity(i);else toast("Termux не найден");
        });
        scroll.post(()->scroll.scrollTo(0,y));
    }
    void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
    void pick(boolean device){
        String[] labels=device?new String[]{"Watch 4 Pro","Fit 5 Pro"}:new String[]{"5","10","15","30","60"};
        new AlertDialog.Builder(this).setTitle(device?"Первый источник":"Свежесть в минутах").setItems(labels,(d,i)->{
            if(device)p.edit().putString("first",i==0?"W4":"Fit5").apply();
            else p.edit().putInt("limit",Integer.parseInt(labels[i])).apply();
        }).show();
    }
    void confirm(String op,String msg){
        new AlertDialog.Builder(this).setMessage(msg).setNegativeButton("Отмена",null).setPositiveButton("Продолжить",(d,i)->runOp(op)).show();
    }
    public void onRequestPermissionsResult(int code,String[] names,int[] results){
        super.onRequestPermissionsResult(code,names,results);
        if(granted())runOp("status");else toast("Проверьте разрешение в настройках приложения");
    }
    void runOp(String op){
        if(!granted()){requestPermissions(new String[]{PERM},100);return;}
        try(InputStream in=getAssets().open("relay.py")){
            ByteArrayOutputStream buf=new ByteArrayOutputStream();byte[] part=new byte[4096];int n;
            while((n=in.read(part))!=-1)buf.write(part,0,n);
            int id=p.getInt("request",0)+1;
            Intent reply=new Intent(this,Result.class).setAction("org.watchrelay.reply."+id);
            PendingIntent callback=PendingIntent.getBroadcast(this,id,reply,PendingIntent.FLAG_ONE_SHOT|(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0));
            String k="com.termux.RUN_COMMAND";
            Intent i=new Intent(k).setClassName("com.termux","com.termux.app.RunCommandService");
            i.putExtra(k+"_PATH","/data/data/com.termux/files/usr/bin/python");
            i.putExtra(k+"_ARGUMENTS",new String[]{"-c",new String(buf.toByteArray(),StandardCharsets.UTF_8),op,p.getString("first","W4"),String.valueOf(p.getInt("limit",15))});
            i.putExtra(k+"_BACKGROUND",true);i.putExtra(k+"_PENDING_INTENT",callback);
            p.edit().putInt("request",id).putLong("busy",System.currentTimeMillis()/1000).putInt("timeout",op.equals("once")?760:90).apply();
            if(startService(i)==null)throw new IOException();
        }catch(Exception e){p.edit().remove("busy").putString("message","Не удалось вызвать Termux. Проверьте доступ.").apply();}
    }
}
