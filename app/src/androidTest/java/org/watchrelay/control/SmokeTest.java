package org.watchrelay.control;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import java.io.File;
import org.json.JSONObject;
import static org.junit.Assert.*;

public class SmokeTest {
    @Test public void fetchAndWakeGuards()throws Exception{
        assertTrue(WatchFetch.accepted("Starting service: Intent",0));
        assertFalse(WatchFetch.accepted("Starting service: Intent\nError: denied",0));
        assertFalse(WatchFetch.accepted("Starting service: Intent",21));
        Context c=ApplicationProvider.getApplicationContext();
        android.content.SharedPreferences p=SyncJob.prefs(c);
        try{
            p.edit().clear().putBoolean("cloud",true).putBoolean("chat",true).putBoolean("push",true).commit();
            String topic="/topics/"+RelayApp.TOPIC;
            assertTrue(WakeService.accept(c,topic,"check"));
            assertFalse(WakeService.accept(c,topic,"upload"));
            assertFalse(WakeService.accept(c,"other","check"));
            p.edit().putBoolean("chat",false).commit();
            assertFalse(WakeService.accept(c,topic,"check"));
        }finally{p.edit().clear().commit();}
    }
    @Test public void wrongProjectIsRejected()throws Exception{
        JSONObject root=new JSONObject("{project_info:{},client:[]}");
        try{RelayApp.options(root,"org.watchrelay.control");fail();}
        catch(java.io.IOException expected){}
    }

    @Test public void retryRequiresNetworkAndCanBeDisabled(){
        Context c=ApplicationProvider.getApplicationContext();
        android.app.job.JobScheduler js=c.getSystemService(android.app.job.JobScheduler.class);
        SyncJob.prefs(c).edit().clear().putBoolean("cloud",true).putInt("interval",15).commit();
        try{
            Recovery.request(c,60000);
            android.app.job.JobInfo info=js.getPendingJob(Recovery.ID);
            assertNotNull(info);
            assertTrue(info.isPersisted());
            assertFalse(info.isPeriodic());
            assertEquals(android.app.job.JobInfo.NETWORK_TYPE_ANY,info.getNetworkType());
            assertTrue(Recovery.pending(c));
            assertTrue(SyncJob.schedule(c,0));
            assertFalse(Recovery.pending(c));
            assertNull(js.getPendingJob(Recovery.ID));
            assertFalse(SyncJob.submit(c,null,new SyncJob.Attempt(true)));
        }finally{
            SyncJob.prefs(c).edit().clear().commit();
            Recovery.configure(c);
        }
    }
    @Test public void retryOnlyForTransientFailures(){
        assertTrue(Cloud.transientError(new java.net.SocketTimeoutException()));
        assertTrue(Cloud.transientError(Cloud.serverError(503,null)));
        assertTrue(Cloud.transientError(Cloud.serverError(429,null)));
        assertFalse(Cloud.transientError(Cloud.serverError(401,null)));
        assertFalse(Cloud.transientError(Cloud.serverError(403,null)));
    }
    @Test public void driveCancellationIsVisible(){
        Context c=ApplicationProvider.getApplicationContext();
        SyncJob.prefs(c).edit().clear().commit();
        try(ActivityScenario<MainActivity> a=ActivityScenario.launch(MainActivity.class)){
            a.onActivity(activity->activity.onActivityResult(2,android.app.Activity.RESULT_CANCELED,null));
            a.recreate();
            assertTrue(SyncJob.prefs(c).getString("driveStatus","").contains("пустой ответ"));
            assertFalse(SyncJob.prefs(c).getBoolean("cloud",true));
        }
    }
    @Test public void safeDriveErrors(){
        String body="SERVICE_DISABLED private-sample";
        String message=Cloud.serverError(403,new java.io.ByteArrayInputStream(body.getBytes())).getMessage();
        assertTrue(message.contains("SERVICE_DISABLED"));
        assertFalse(message.contains("private-sample"));
        assertTrue(Cloud.explain(new com.google.android.gms.common.api.ApiException(
          new com.google.android.gms.common.api.Status(10,"private-sample"))).contains("SHA-1"));
    }
    @Test public void shellSnapshotAndJournal() throws Exception {
        Context c=ApplicationProvider.getApplicationContext();
        File dbFile=new File(c.getFilesDir(),"fixture.db");
        File target=new File(c.getFilesDir(),"copy.db");
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(dbFile,(SQLiteDatabase.CursorFactory)null)){
            db.execSQL("CREATE TABLE a(x INTEGER)");
        }
        File journal=new File(dbFile+"-journal");
        java.nio.file.Files.write(journal.toPath(),new byte[128]);
        String cmd=Snapshot.reader(dbFile.toString());
        Snapshot.receive(new ProcessBuilder("/system/bin/sh","-c",cmd),target);
        assertArrayEquals(java.nio.file.Files.readAllBytes(dbFile.toPath()),java.nio.file.Files.readAllBytes(target.toPath()));
        java.nio.file.Files.write(journal.toPath(),new byte[]{1,2,3,4,5,6,7,8});
        try{Snapshot.receive(new ProcessBuilder("/system/bin/sh","-c",cmd),target);fail("Active journal accepted");}
        catch(Snapshot.Problem ex){assertEquals("JOURNAL",ex.code);}
        journal.delete();
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(dbFile,(SQLiteDatabase.CursorFactory)null)){
            assertTrue(db.enableWriteAheadLogging());
            db.execSQL("INSERT INTO a VALUES (10)");
            Snapshot.receive(new ProcessBuilder("/system/bin/sh","-c",cmd),target);
            assertTrue(new File(target+"-wal").length()>0);
        }
    }
    @Test public void failedDeliveryRebuildsOnceFromCurrentDatabase() throws Exception {
        Context c=ApplicationProvider.getApplicationContext();
        File file=new File(c.getFilesDir(),"offline.sqlite");
        long t=System.currentTimeMillis()/1000-180;
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,(SQLiteDatabase.CursorFactory)null)){
            db.execSQL("CREATE TABLE DEVICE (_id INTEGER, MODEL TEXT, TYPE_NAME TEXT)");
            db.execSQL("INSERT INTO DEVICE VALUES (7,'Medes-L19L','HUAWEIWATCH4PRO'),(8,'Niki-B29W','HUAWEIWATCHFIT5PRO')");
            db.execSQL("CREATE TABLE HUAWEI_ACTIVITY_SAMPLE (DEVICE_ID INTEGER,TIMESTAMP INTEGER,OTHER_TIMESTAMP INTEGER,SOURCE INTEGER,STEPS INTEGER,HEART_RATE INTEGER,SPO INTEGER,RESTING_HEART_RATE INTEGER)");
            db.execSQL("INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES (8,"+t+",0,11,9,65,99,66)");
        }
        java.util.List<String> sent=new java.util.ArrayList<>();
        class Simulated extends SyncJob.Attempt {
            Simulated(boolean retry){super(retry);}
            @Override void observe(Context ctx){}
            @Override boolean online(Context ctx){return true;}
            @Override void deliver(Context ctx,File dir,Runnable guard)throws Exception{
                if(!retry)throw new java.net.SocketTimeoutException();
                guard.run();
                sent.add(new String(java.nio.file.Files.readAllBytes(new File(dir,"WR_Minutes.txt").toPath())));
            }
        }
        android.content.SharedPreferences p=SyncJob.prefs(c);
        p.edit().clear().putString("uri",android.net.Uri.fromFile(file).toString())
                .putBoolean("cloud",true).putInt("interval",15).commit();
        try{
            assertTrue(SyncJob.submit(c,null,new Simulated(false)));
            SyncJob.queue.submit(()->{}).get(60,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(p.getString("log",""),Recovery.pending(c));
            assertEquals(0,p.getLong("autoSent",0));
            try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,(SQLiteDatabase.CursorFactory)null)){
                db.execSQL("INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES (8,"+(t+90)+",0,11,3,78,99,66)");
            }
            assertTrue(SyncJob.submit(c,null,new Simulated(true)));
            SyncJob.queue.submit(()->{}).get(60,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1,sent.size());
            assertTrue(sent.get(0).contains("78"));
            JSONObject report=new JSONObject(p.getString("report",""));
            assertEquals(78,report.getJSONObject("Fit5").getJSONArray("HEART_RATE").getInt(0));
            assertEquals("network_retry",report.getString("trigger"));
            assertTrue(p.getLong("autoSent",0)>0);
            assertFalse(Recovery.pending(c));
            assertFalse(SyncJob.submit(c,null,new Simulated(true)));
        }finally{
            p.edit().clear().commit();
            Recovery.configure(c);
        }
    }
    @Test public void chatOnlyReadsOnNewRequest()throws Exception{
        Context c=ApplicationProvider.getApplicationContext();
        android.content.SharedPreferences p=SyncJob.prefs(c);
        File file=new File(c.getFilesDir(),"chat.sqlite");
        long t=System.currentTimeMillis()/1000-60;
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,(SQLiteDatabase.CursorFactory)null)){
            db.execSQL("CREATE TABLE DEVICE (_id INTEGER, MODEL TEXT, TYPE_NAME TEXT)");
            db.execSQL("INSERT INTO DEVICE VALUES (7,'Medes-L19L','HUAWEIWATCH4PRO'),(8,'Niki-B29W','HUAWEIWATCHFIT5PRO')");
            db.execSQL("CREATE TABLE HUAWEI_ACTIVITY_SAMPLE (DEVICE_ID INTEGER,TIMESTAMP INTEGER,OTHER_TIMESTAMP INTEGER,SOURCE INTEGER,STEPS INTEGER,HEART_RATE INTEGER,SPO INTEGER,RESTING_HEART_RATE INTEGER)");
            db.execSQL("INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES (8,"+t+",0,11,9,65,99,66)");
        }
        String id="abcdef0123456789abcdef0123456789";
        java.util.List<String> sent=new java.util.ArrayList<>();
        class Poll extends SyncJob.Attempt{
            String name;
            Poll(String value){super(false);name=value;}
            @Override boolean online(Context ctx){return true;}
            @Override String command(Context ctx){return name;}
            @Override void deliver(Context ctx,File dir,Runnable guard)throws Exception{
                guard.run();
                String raw=new String(java.nio.file.Files.readAllBytes(new File(dir,"GB_Health_Index.txt").toPath()));
                sent.add(raw);
            }
            void runCheck()throws Exception{
                java.util.concurrent.CountDownLatch latch=new java.util.concurrent.CountDownLatch(1);
                ChatJob.check(c,this,latch::countDown);
                assertTrue(latch.await(60,java.util.concurrent.TimeUnit.SECONDS));
            }
        }
        p.edit().clear().putString("uri",android.net.Uri.fromFile(file).toString())
                .putBoolean("cloud",true).putBoolean("chat",true).putInt("interval",0).commit();
        try{
            assertFalse(Recovery.enabled(c));
            assertTrue(ChatJob.job(c,ChatJob.POLL).isPersisted());
            new Poll(ChatJob.IDLE).runCheck();
            new Poll("WR_Request_unsafe.txt").runCheck();
            assertFalse(p.contains("report"));
            String name=ChatJob.PREFIX+id+".txt";
            new Poll(name).runCheck();
            assertEquals(p.getString("log",""),1,sent.size());
            assertTrue(sent.get(0).contains(id));
            assertTrue(sent.get(0).contains("chat_request"));
            assertEquals(id,p.getString("chatDone",""));
            assertFalse(p.contains("autoSent"));
            new Poll(name).runCheck();
            ChatJob.disable(c);
            new Poll(ChatJob.PREFIX+id.replace('a','1')+".txt").runCheck();
            assertEquals(1,sent.size());
        }finally{
            p.edit().clear().commit();
            ChatJob.disable(c);
        }
    }
    @Test public void opensAndProcessesFixture() throws Exception {
        Context c=ApplicationProvider.getApplicationContext();
        File file=new File(c.getFilesDir(),"synthetic.sqlite");
        long t=System.currentTimeMillis()/1000-60;
        try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(file,(SQLiteDatabase.CursorFactory)null)){
            db.execSQL("CREATE TABLE DEVICE (_id INTEGER, MODEL TEXT, TYPE_NAME TEXT)");
            db.execSQL("INSERT INTO DEVICE VALUES (7,'Medes-L19L','HUAWEIWATCH4PRO'),(8,'Niki-B29W','HUAWEIWATCHFIT5PRO')");
            db.execSQL("CREATE TABLE HUAWEI_ACTIVITY_SAMPLE (DEVICE_ID INTEGER,TIMESTAMP INTEGER,OTHER_TIMESTAMP INTEGER,SOURCE INTEGER,STEPS INTEGER,HEART_RATE INTEGER,SPO INTEGER,RESTING_HEART_RATE INTEGER)");
            db.execSQL("INSERT INTO HUAWEI_ACTIVITY_SAMPLE VALUES (7,"+t+",0,11,5,255,0,0),(8,"+t+",0,11,9,65,99,66)");
        }
        SyncJob.prefs(c).edit().clear().putString("uri",android.net.Uri.fromFile(file).toString()).putInt("days",3).commit();
        try(ActivityScenario<MainActivity> activity=ActivityScenario.launch(MainActivity.class)){
            assertTrue(SyncJob.submit(c,null));
            SyncJob.queue.submit(()->{}).get(60,java.util.concurrent.TimeUnit.SECONDS);
            String data=SyncJob.prefs(c).getString("report",null);
            assertNotNull(SyncJob.prefs(c).getString("log","No log"),data);
            JSONObject r=new JSONObject(data);
            assertEquals(65,r.getJSONObject("Fit5").getJSONArray("HEART_RATE").getInt(0));
            assertEquals(9,r.getJSONObject("steps").getInt("Fit5"));
            assertEquals("manual",r.getString("trigger"));
            assertFalse(r.getJSONObject("steps").has("W4"));
            assertTrue(new File(c.getNoBackupFilesDir(),"reports/GB_Health_Index.txt").isFile());
            assertTrue(SyncJob.schedule(c,15));
            assertTrue(SyncJob.schedule(c,0));
            activity.recreate();
        }
    }
}
