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
import org.json.JSONArray;
import com.google.android.gms.auth.api.identity.*;
import java.util.zip.*;

public class MainActivity extends Activity {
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
    public void onCreate(Bundle b){
        super.onCreate(b);p=SyncJob.prefs(this);
        Recovery.configure(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        scroll=new ScrollView(this);scroll.setBackgroundColor(paper);
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        scroll.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());return i;
        });
        root.setPadding(dp(16),dp(18),dp(16),dp(28));scroll.addView(root);setContentView(scroll);
    }
    final Runnable pollChat=new Runnable(){
        public void run(){
            if(ChatJob.enabled(MainActivity.this)&&!SyncJob.busy)
                ChatJob.check(MainActivity.this,new SyncJob.Attempt(false),()->{});
            timer.postDelayed(this,15000);
        }
    };
    protected void onResume(){super.onResume();timer.post(pollChat);p.registerOnSharedPreferenceChangeListener(listener);tick.run();}
    protected void onPause(){timer.removeCallbacks(pollChat);if(screenshots)setScreens(false);p.unregisterOnSharedPreferenceChangeListener(listener);timer.removeCallbacks(tick);super.onPause();}
    void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}
    void confirm(String msg,Runnable action){
        new AlertDialog.Builder(this).setMessage(msg).setNegativeButton("Отмена",null)
                .setPositiveButton("Продолжить",(d,i)->action.run()).show();
    }
    void choice(String title,String[] names,java.util.function.IntConsumer listener){
        new AlertDialog.Builder(this).setTitle(title).setItems(names,(d,i)->listener.accept(i)).show();
    }
    void number(LinearLayout c,String title,String key,int fallback,int... values){
        String[] options=new String[values.length];
        for(int i=0;i<values.length;i++)options[i]=values[i]==0?"Выключено":""+values[i];
        button(c,title+"  ·  "+p.getInt(key,fallback),false,()->choice(title,options,i->{
            if(key.equals("interval")){
                if(!SyncJob.schedule(this,values[i]))toast("Планировщик недоступен");
                if(values[i]!=0 && Build.VERSION.SDK_INT>=33)requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},7);
            }else p.edit().putInt(key,values[i]).apply();
        }));
    }
    String measurement(JSONObject dev,String key,String unit){
        JSONArray a=dev==null?null:dev.optJSONArray(key);
        return a==null?"—":a.optString(0)+unit+"  ·  "+at(a.optLong(1));
    }
    boolean screenshots;
    void setScreens(boolean allow){
        screenshots=allow;
        if(allow)getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        draw();
    }
    void draw(){
        int y=scroll.getScrollY();root.removeAllViews();
        JSONObject data;
        try{data=new JSONObject(p.getString("report","{}"));}catch(Exception e){data=new JSONObject();}
        String first=p.getString("first","Fit5");
        String[] devices={first,first.equals("W4")?"Fit5":"W4"};
        boolean busy=SyncJob.busy,cloud=p.getBoolean("cloud",false),file=!p.getString("uri","").isEmpty();
        long now=System.currentTimeMillis()/1000;
        label(root,"WatchRelay",29,ink,true);
        label(root,"1.0  /  БЕТА 9     •     Время МСК",13,muted,false).setPadding(0,0,0,dp(16));
        LinearLayout c=card(ink);
        String pick=null;
        for(String d:devices){
            long ts=SyncJob.time(data.optJSONObject(d),"HEART_RATE");
            if(ts>0&&now>=ts&&now-ts<=p.getInt("age",30)*60){pick=d;break;}
        }
        label(c,pick==null?"НЕТ СВЕЖЕГО ПУЛЬСА":name(pick),14,0xff99ebcc,true);
        label(c,pick==null?"— уд/мин":data.optJSONObject(pick).optJSONArray("HEART_RATE").optString(0)+" уд/мин",32,Color.WHITE,true);
        if(pick!=null)label(c,"Измерение  "+at(SyncJob.time(data.optJSONObject(pick),"HEART_RATE")),15,Color.WHITE,false);
        label(c,"Отчёт  "+at(data.optLong("at"))+"\nДиск  "+at(p.getLong("sent",0)),14,0xffc7e9e3,false);
        label(c,busy?p.getString("state","Обработка…"):p.getString("log","Выберите источник и запустите проверку").split("\n")[0],14,Color.WHITE,false);
        label(c,"Автовыгрузка на Диск  ·  "+at(p.getLong("autoSent",0)),14,0xffc7e9e3,false);
        if(Recovery.pending(this))label(c,"Ждём повторной выгрузки · отчёт будет собран заново",14,Color.WHITE,false);
        if(p.contains("driveStatus"))label(c,p.getString("driveStatus",""),14,0xffc7e9e3,false);
        if(!busy)button(c,cloud?"Обновить и отправить на Диск":"Обновить на телефоне",true,()->SyncJob.submit(this,null));
        if(!busy&&cloud)button(c,"Обновить только на телефоне",false,()->SyncJob.localOnly(this));
        button(root,"MCP  ·  Проверка и сеанс",false,()->startActivity(new Intent(this,TunnelActivity.class)));
        boolean scheduled=getSystemService(android.app.job.JobScheduler.class).getPendingJob(SyncJob.ID)!=null;
        String priorities=name(first)+" → "+name(devices[1])+(p.getBoolean("phone",false)&&!file?" → телефон":"");
        label(root,priorities,15,ink,true);
        label(root,scheduled?"Автосбор  ·  "+p.getInt("interval",0)+" мин":"Автосбор выключен",14,muted,false);
        boolean chat=ChatJob.enabled(this);
        c=card(Color.WHITE);
        label(c,chat?"Только по запросу":"Режим обновления",19,ink,true);
        if(chat){
            label(c,"Проверка команд при открытом приложении каждые 15 с, в фоне примерно раз в 15 мин. Android может задерживать проверку.",14,muted,false);
            label(c,"Проверка  "+at(p.getLong("chatCheck",0))+"  ·  Ответ  "+at(p.getLong("chatSent",0)),14,ink,false);
            label(c,p.getString("pushStatus","Firebase · не подключён"),14,ink,false);
            if(p.contains("fcProject")){
                label(c,"Проект "+p.getString("fcProject","")+" · номер "+p.getString("fcSender","")+"\nПоследний сигнал  "+at(p.getLong("pushAt",0)),14,muted,false);
                boolean push=p.getBoolean("push",false);
                button(c,push?"Выключить Firebase":"Включить Firebase",false,()->{
                    p.edit().putBoolean("push",!push).apply();RelayApp.start(getApplicationContext());
                });
                button(c,"Копировать настройки отправителя",false,()->{
                    String cfg="const PROJECT = '"+p.getString("fcProject","")+"'\nconst FILE_ID = '"+p.getString("chatFile","")+"'";
                    getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("WatchRelay",cfg));
                    toast("Замените первые две строки в Code.gs");
                });
            }else button(c,"Подключить Firebase",false,()->confirm(
                "Выберите google-services.json для WatchRelay. Firebase получит идентификатор установки. Передаётся только сигнал проверки команды. Потребуется настройка отправителя.",
                ()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),4)));
            button(c,"Скопировать инструкцию для чата",false,()->{
                String prompt="Когда я прошу обновить данные часов, используй Google Диск. Сгенерируй новый ID из 32 строчных шестнадцатеричных символов. Переименуй только мой служебный файл с ID "+p.getString("chatFile","")+" в WR_Request_<ID>.txt, подставив новый ID без скобок. Не создавай второй файл. Проверь GB_Health_Index.txt в папке "+p.getString("chatFolder","")+". Запрос выполнен, только если sync.trigger равен chat_request и sync.request_id совпадает с новым ID. Если ответа пока нет, скажи, что ожидается обновление, сохрани ID и при повторной проверке используй его же. Проверь sync.watch_fetch.advanced. Пустой список не подтверждает свежих замеров. Укажи время отчёта, последнего измерения и источник. Для показателей используй WR_Minutes.txt. ACTIVE_KCAL — оценка активных ккал за минуту. Итог за день бери из active_kcal_msk за нужную дату, укажи охват minutes и источники by_device. Пропуски не считай нулями. Калории тренировки к дневной оценке не прибавляй. Для тренировок WR_Workouts.txt. Приоритет Fit 5 Pro, Watch 4 Pro, телефон только для пропусков шагов. Не складывай дубли.";
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("WatchRelay",prompt));
                toast("Инструкция скопирована");
            });
            button(c,"Отключить запросы чата",false,()->ChatJob.disable(this));
        }else if(!busy){
            if(cloud)button(c,"Только по запросу ChatGPT",true,()->confirm(
                "Отключить плановую выгрузку и проверять личный файл WR_Request_ на Диске? Новая команда с доступом на запись запускает полный отчёт, включая ЭКГ. В фоне проверяем примерно каждые 15 минут. Ручная кнопка останется.",
                ()->ChatJob.setup(this)));
            else label(c,"Для запросов чата подключите Google Диск.",14,muted,false);
            if(scheduled)button(c,"Выключить автосбор",false,()->SyncJob.schedule(this,0));
        }
        if(p.contains("chatStatus"))label(c,p.getString("chatStatus",""),14,ink,false);
        if(!chat&&!busy&&!file&&(!scheduled||p.getInt("interval",0)!=15||!p.getBoolean("phone",false)||!first.equals("Fit5")))
            button(root,"Включить три источника и автосбор",true,()->confirm(
                "Fit 5 Pro → Watch 4 Pro → телефон для пропусков шагов. Для этого нужна временная локальная копия базы Health Connect. Автосбор каждые 15 минут с возможными задержками Android. "+
                (cloud?"Отчёты будут отправляться на подключённый Диск.":"Сохранение только на телефоне."),()->{
                if(!SyncJob.schedule(this,15)){toast("Планировщик недоступен");return;}
                p.edit().putString("first","Fit5").putBoolean("phone",true).apply();
                if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},7);
                SyncJob.submit(this,null);
            }));
        button(root,"Скопировать диагностику",false,()->{
            String msg="WatchRelay beta 9 · Android "+Build.VERSION.SDK_INT+" · "+(file?"SQLite":"ROOT")+" · "+
                    (SyncJob.busy?p.getString("state",""):p.getString("log","Нет событий").split("\n")[0]);
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("WatchRelay",msg+" · "+p.getString("driveStatus","")+" · "+priorities+" · запросы чата "+chat+" · расписание "+(scheduled?p.getInt("interval",0):0)+" мин · авто на Диске "+at(p.getLong("autoSent",0))+" · "+p.getString("reserve","")));
            toast("Скопировано без показателей здоровья");
        });
        button(root,screenshots?"Запретить снимки экрана":"Разрешить скриншот до выхода",false,()->{
            if(screenshots)setScreens(false);
            else confirm("На снимке могут быть личные показатели. Защита вернётся при сворачивании приложения.",()->setScreens(true));
        });
        for(String d:devices){
            JSONObject dev=data.optJSONObject(d);
            c=card(Color.WHITE);label(c,name(d),19,ink,true);
            label(c,"Пульс   "+measurement(dev,"HEART_RATE"," уд/мин")+"\nЗапись шагов   "+at(SyncJob.time(dev,"STEPS"))+
                "\nЗаряд   "+measurement(dev,"LEVEL","%")+"\nSpO₂   "+measurement(dev,"SPO","%")+"\nСтресс   "+measurement(dev,"STRESS",""),14,muted,false);
        }
        if(data.has("at")){
            c=card(Color.WHITE);label(c,"Отчёт  ·  "+data.optInt("files")+" файлов",19,ink,true);
            JSONObject steps=data.optJSONObject("steps");
            StringBuilder totals=new StringBuilder("Шаги за день отчёта");
            if(steps!=null)for(String d:new String[]{devices[0],devices[1],"Phone"})if(steps.has(d))totals.append("\n").append(d.equals("Phone")?"Телефон ≈":name(d)).append("  ").append(steps.optString(d));
            label(c,totals.toString(),15,ink,false);
            JSONObject energy=data.optJSONObject("energy");
            if(energy==null)label(c,"Активные калории за день · нет данных",15,muted,false);
            else{
                label(c,String.format(Locale.forLanguageTag("ru"),"Активные калории за день  ≈ %.1f ккал",energy.optDouble("total")),17,ink,true);
                JSONObject by=energy.optJSONObject("by_device");
                StringBuilder info=new StringBuilder("Минут с данными  "+energy.optInt("minutes"));
                if(by!=null)for(String d:devices)if(by.has(d))
                    info.append(String.format(Locale.forLanguageTag("ru"),"\n%s  ≈ %.1f ккал",name(d),by.optDouble(d)));
                label(c,info+"\nПо минутам часов. Калории тренировок отдельно не прибавлять.",14,muted,false);
            }
            JSONObject w=data.optJSONObject("lastWorkout");
            if(w!=null)label(c,"Тренировок  "+data.optInt("workouts")+"\n"+w.optString("title")+"  ·  "+w.optString("active_kcal")+" ккал\n"+w.optString("start"),15,ink,false);
            if(data.has("reserve"))label(c,data.optString("reserve"),14,muted,false);
            label(c,"Ограничения  "+data.optString("issues"),14,muted,false);
            JSONObject tables=data.optJSONObject("tables");
            if(tables!=null)button(c,"Полнота данных",false,()->{
                StringBuilder list=new StringBuilder();
                for(Iterator<String> it=tables.keys();it.hasNext();){
                    String k=it.next();list.append(k.replace("HUAWEI_","").replace("_SAMPLE","")).append("   ").append(tables.optInt(k)).append("\n");
                }
                new AlertDialog.Builder(this).setTitle("Количество записей").setMessage(list).setPositiveButton("Закрыть",null).show();
            });
            if(!busy)button(c,"Сохранить отчёт ZIP",false,()->confirm("В архиве медицинские данные, включая доступные ЭКГ. Выберите закрытое хранилище.",()->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").putExtra(Intent.EXTRA_TITLE,"WatchRelay.zip"),3)));
        }
        if(!busy){
            c=card(Color.WHITE);label(c,"Источник",19,ink,true);
            label(c,file?"Экспорт SQLite из Gadgetbridge. Обновляйте выбранный файл.":"ROOT  ·  копия базы Gadgetbridge только для чтения. Часы синхронизирует Gadgetbridge.",14,muted,false);
            button(c,"Выбрать файл SQLite",false,()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),1));
            if(file)button(c,"Вернуться к ROOT",false,()->p.edit().remove("uri").apply());
            else button(c,"Резерв шагов телефона  ·  "+(p.getBoolean("phone",false)?"вкл":"выкл"),false,()->{
                if(p.getBoolean("phone",false))p.edit().putBoolean("phone",false).apply();
                else confirm("Для шагов нужна временная копия базы Health Connect в закрытой памяти. Из неё выбираются только шаги модели телефона.",()->p.edit().putBoolean("phone",true).apply());
            });
            c=card(Color.WHITE);label(c,"Правила и автозапуск",19,ink,true);
            label(c,"Изменения применятся при следующей обработке. Приоритет по минутам. Телефон заполняет пропуски шагов.",14,muted,false);
            button(c,"Сначала  ·  "+name(first),false,()->choice("Приоритет",new String[]{name("W4"),name("Fit5")},i->p.edit().putString("first",i==0?"W4":"Fit5").apply()));
            number(c,"Период отчёта, дней","days",14,1,3,7,14);
            if(!file){
                boolean fetch=p.getBoolean("watchFetch",true);
                button(c,"Запрос к Gadgetbridge · "+(fetch?"вкл":"выкл"),false,()->p.edit().putBoolean("watchFetch",!fetch).apply());
                label(c,"При ручном обновлении и запросе чата запрашиваем синхронизацию подключённых устройств через ROOT и через 20 с проверяем метки пульса и шагов.",14,muted,false);
            }
            number(c,"Порог задержки, мин","age",30,5,15,30,60,120);
            number(c,"Автосбор, мин","interval",0,0,15,30,60,180);
            boolean pending=getSystemService(android.app.job.JobScheduler.class).getPendingJob(SyncJob.ID)!=null;
            label(c,(pending?"Задание зарегистрировано":"Задания нет")+". 0 выключает автосбор. Выбор интервала отключает режим чата. Android может задерживать запуск.",14,muted,false);
            c=card(Color.WHITE);label(c,"Google Диск",19,ink,true);
            label(c,"Папка WatchRelay-GB  ·  "+(cloud?"выгрузка включена":"только локально"),14,muted,false);
            label(c,p.getString("driveStatus","При подключении проверим доступ без отправки файлов."),15,ink,true);
            if(!cloud)button(c,"Параметры Android OAuth",false,()->{
                String config="org.watchrelay.control\nFF:C6:B1:A4:18:D1:09:44:16:83:A4:01:57:F4:EE:34:FD:61:93:2D";
                new AlertDialog.Builder(this).setTitle("Пакет и SHA-1 релиза").setMessage(config)
                    .setPositiveButton("Копировать",(d,i)->getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("OAuth",config)))
                    .setNegativeButton("Закрыть",null).show();
            });
            button(c,cloud?"Отключить отправку":"Подключить Google Диск",false,()->{
                if(cloud)driveState(false,"Отправка отключена");
                else confirm("При каждом обновлении загружать отчёты обоих часов, включая ЭКГ, в отдельную папку Google Диска? Старые файлы не удаляются.",this::auth);
            });
        }
        c=card(Color.WHITE);label(c,"Журнал",18,ink,true);label(c,p.getString("log","Нет событий"),13,muted,false);
        scroll.post(()->scroll.scrollTo(0,y));
    }
    void driveState(boolean enabled,String status){
        String line=SyncJob.at(System.currentTimeMillis()/1000)+"  "+status;
        p.edit().putBoolean("cloud",enabled).putString("driveStatus",line).apply();
        if(!enabled)ChatJob.disable(this);
        Recovery.configure(this);
    }
    void auth(){
        driveState(false,"Ожидание ответа Google…");
        try{
            Cloud.auth(this).addOnSuccessListener(r->{
                try{
                    if(r.hasResolution()){
                        if(isFinishing()||isDestroyed()){driveState(false,"Повторите вход после возврата в приложение");return;}
                        startIntentSenderForResult(r.getPendingIntent().getIntentSender(),2,null,0,0,0);
                    }else linked(r);
                }catch(Exception e){driveState(false,Cloud.explain(e));}
            }).addOnFailureListener(e->driveState(false,Cloud.explain(e)))
                .addOnCanceledListener(()->driveState(false,"Запрос авторизации Google прерван"));
        }catch(Exception e){driveState(false,Cloud.explain(e));}
    }
    void linked(AuthorizationResult r){
        String token=r.getAccessToken();
        if(token==null||token.isEmpty()){driveState(false,"Google не предоставил доступ к Диску");return;}
        driveState(false,"Проверяем доступ к Диску…");
        SyncJob.queue.execute(()->{
            try{
                new Cloud(token).probe();
                driveState(true,"Диск подключён. Для выгрузки нажмите «Обновить и отправить на Диск»");
            }catch(Exception e){driveState(false,Cloud.explain(e));}
        });
    }
    void driveResult(int code,Intent data){
        if(data==null){
            driveState(false,"Google вернул пустой ответ ("+code+"). Проверьте Android OAuth и тестовые аккаунты");
            return;
        }
        try{
            AuthorizationResult result=Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data);
            if(code==RESULT_OK)linked(result);
            else driveState(false,"Подключение прервано · Android "+code);
        }catch(Exception e){driveState(false,Cloud.explain(e)+" · Android "+code);}
    }
    protected void onActivityResult(int request,int code,Intent data){
        super.onActivityResult(request,code,data);
        if(request==2){driveResult(code,data);return;}
        if(code!=RESULT_OK||data==null)return;
        try{
            if(request==4){
                android.net.Uri uri=data.getData();
                SyncJob.queue.execute(()->RelayApp.configure(getApplicationContext(),uri));
            }else if(request==1){
                getContentResolver().takePersistableUriPermission(data.getData(),Intent.FLAG_GRANT_READ_URI_PERMISSION);
                p.edit().putString("uri",data.getData().toString()).apply();
            }
            else if(request==3)SyncJob.queue.execute(()->{
                try(ZipOutputStream zip=new ZipOutputStream(getContentResolver().openOutputStream(data.getData()))){
                    for(File f:new File(getNoBackupFilesDir(),"reports").listFiles()){
                        zip.putNextEntry(new ZipEntry(f.getName()));java.nio.file.Files.copy(f.toPath(),zip);zip.closeEntry();
                    }
                    zip.finish();
                }catch(Exception e){runOnUiThread(()->toast("Не удалось сохранить"));return;}
                runOnUiThread(()->toast("Архив сохранён"));
            });
        }catch(Exception e){toast("Доступ не получен");}
    }
}
