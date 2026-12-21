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
            assertEquals(5,r.getJSONObject("steps").getInt("W4"));
            assertTrue(new File(c.getNoBackupFilesDir(),"reports/GB_Health_Index.txt").isFile());
            assertTrue(SyncJob.schedule(c,15));
            assertTrue(SyncJob.schedule(c,0));
            activity.recreate();
        }
    }
}
