package org.watchrelay.control;
import android.app.Activity;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.chaquo.python.Python;
import com.chaquo.python.PyObject;
import com.chaquo.python.android.AndroidPlatform;
import java.io.File;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

public class TunnelActivity extends Activity {
    EditText id,key;
    CheckBox allow;
    TextView state;
    volatile Thread worker;
    volatile java.lang.Process child;
    volatile boolean cancelled;
    LinearLayout body;
    <T extends View> T add(T v){body.addView(v,new LinearLayout.LayoutParams(-1,-2));return v;}
    TextView note(String s){TextView v=add(new TextView(this));v.setTextSize(16);v.setText(s);return v;}
    void button(String s,Runnable action){Button b=add(new Button(this));b.setText(s);b.setOnClickListener(v->action.run());}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll=new ScrollView(this);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(38,42,38,48);
        scroll.addView(body);setContentView(scroll);
        note("WatchRelay  /  MCP").setTextSize(24);
        state=note("Остановлен");
        button("Проверить MCP без ключа",()->launch(true));
        note("Сеанс до 10 минут. Оставьте экран открытым. При сворачивании соединение закрывается. Для чата используйте второй экран или разделите экран.");
        id=add(new EditText(this));id.setHint("tunnel_…");id.setSingleLine(true);
        id.setText(SyncJob.prefs(this).getString("tunnelId",""));
        key=add(new EditText(this));key.setHint("Временный ключ · Tunnels Read + Use");
        key.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setSaveEnabled(false);key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        note("Только отдельный ограниченный ключ. Приложение передаст его процессу клиента в памяти. На телефоне с root ключ может быть прочитан. Не вводите основной ключ.");
        allow=add(new CheckBox(this));allow.setSaveEnabled(false);
        allow.setText("Разрешить всем пользователям этого туннеля читать пульс, шаги, активные ккал, последний сон и тренировку из локального отчёта на этот сеанс");
        note("Только для личного туннеля. По умолчанию доступна лишь проверка связи. Обновление отчёта — на главном экране. Настройки Диска независимы.");
        button("Запустить сеанс",()->launch(false));
        button("Остановить",this::stopSession);
    }
    void stopSession(){
        cancelled=true;allow.setChecked(false);key.setText("");
        java.lang.Process p=child;if(p!=null)p.destroyForcibly();
        if(worker!=null)state.setText("Завершение…");
    }
    @Override protected void onStop(){stopSession();super.onStop();}
    static ProcessBuilder client(android.content.Context c,String tunnel,String path,String health){
        return new ProcessBuilder(c.getApplicationInfo().nativeLibraryDir+"/libtunnel.so","run",
            "--control-plane.tunnel-id="+tunnel,"--mcp.server-url=channel=main,url=http://localhost/mcp,unix-socket="+path,
            "--health.unix-socket="+health,"--log.level=warn")
            .directory(c.getCacheDir()).redirectErrorStream(true);
    }
    // Never log or display the original client output: it may contain private values.
    static String diagnostic(String line){
        String l=line.toLowerCase(Locale.ROOT);
        if(l.contains("invalid tunnel id")||l.contains("tunnel id is required"))return "Неверный ID туннеля";
        if(l.contains("api key is required")||l.contains("invalid api key")||l.contains("unauthorized")||l.contains("401"))return "Ошибка авторизации (ключ / 401)";
        if(l.contains("forbidden")||l.contains("permission denied")||l.contains("403"))return "Отказ в доступе (права / 403)";
        if(l.contains("unknown flag")||l.contains("flag provided but not defined")||l.contains("configuration error")||l.contains("mcp server url is required"))return "Ошибка конфигурации клиента";
        if(l.contains("no such host")||l.contains("dns resolution failed"))return "Ошибка DNS";
        if(l.contains("x509")||l.contains("certificate")||l.contains("tls handshake"))return "Ошибка TLS / сертификата";
        if(l.contains("connection refused")||l.contains("network is unreachable")||l.contains("timeout")||l.contains("deadline exceeded"))return "Ошибка сети или тайм-аут";
        if(l.contains("unix socket")||l.contains("unix-socket")||l.contains("bind:"))return "Ошибка локального сокета";
        return "";
    }
    void launch(boolean test){
        if(worker!=null)return;
        String t=id.getText().toString().trim();
        if(!test&&(!t.matches("tunnel_(?:[a-z0-9]{4}_)?[a-z0-9]{32}")||key.length()<12)){state.setText("Проверьте ID и ключ");return;}
        boolean share=!test&&allow.isChecked();
        if(!test)SyncJob.prefs(this).edit().putString("tunnelId",t).apply();
        String path=getCacheDir()+"/m"+Long.toHexString(System.nanoTime()),health=path+"h";
        ProcessBuilder pb=client(this,t,path,health);
        if(!test)pb.environment().put("CONTROL_PLANE_API_KEY",key.getText().toString().trim());
        key.setText("");allow.setChecked(false);allow.setEnabled(false);
        cancelled=false;state.setText("Запуск…");
        worker=new Thread(()->{
            PyObject server=null;
            String msg="Сеанс завершён";
            try{
                synchronized(Python.class){
                    if(!Python.isStarted())Python.start(new AndroidPlatform(getApplicationContext()));
                }
                PyObject api=Python.getInstance().getModule("relay_mcp");
                server=api.callAttr("start",path,new File(getNoBackupFilesDir(),"reports").getPath(),share);
                if(test){
                    if(!api.callAttr("probe",path).toBoolean())throw new IllegalStateException();
                    msg="MCP работает локально · 5 инструментов · доступ к пульсу закрыт";
                }else if(!cancelled){
                    pb.environment().put("HOME",getFilesDir().getPath());
                    child=pb.start();pb.environment().remove("CONTROL_PLANE_API_KEY");
                    final java.lang.Process running=child;
                    final AtomicReference<String> diag=new AtomicReference<>("");
                    Thread reader=new Thread(()->{
                        try(BufferedReader br=new BufferedReader(new InputStreamReader(running.getInputStream(),StandardCharsets.UTF_8))){
                            String line;while((line=br.readLine())!=null){
                                String code=diagnostic(line);
                                if(!code.isEmpty())diag.set(code);
                            }
                        }catch(java.io.IOException ignored){}
                    },"tunnel-status");
                    reader.setDaemon(true);reader.start();
                    long end=SystemClock.elapsedRealtime()+600000;
                    while(!cancelled&&SystemClock.elapsedRealtime()<end){
                        if(running.waitFor(1,TimeUnit.SECONDS)){
                            reader.join(1000);
                            msg="Клиент завершился · код "+running.exitValue()+" · "+(diag.get().isEmpty()?"Причина не классифицирована":diag.get());break;
                        }
                        boolean ready=api.callAttr("ready",health).toBoolean();
                        String label=(ready?"Клиент готов":"Ожидание готовности")+" · "+(share?"отчёт доступен":"только статус")+" · "+Math.max(0,(end-SystemClock.elapsedRealtime())/1000)+" с"+(diag.get().isEmpty()?"":" · "+diag.get());
                        runOnUiThread(()->{if(!cancelled)state.setText(label);});
                    }
                }
            }catch(Exception|LinkageError e){msg="Ошибка запуска · "+e.getClass().getSimpleName();}
            finally{
                pb.environment().remove("CONTROL_PLANE_API_KEY");
                if(child!=null)child.destroyForcibly();child=null;
                if(server!=null)try{server.callAttr("stop");}catch(Exception ignored){}
                new File(health).delete();
                String result=msg;
                runOnUiThread(()->{worker=null;allow.setEnabled(true);state.setText(cancelled?"Остановлен":result);});
            }
        });
        worker.start();
    }
}
