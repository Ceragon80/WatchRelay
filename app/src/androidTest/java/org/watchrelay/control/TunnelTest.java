package org.watchrelay.control;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import java.io.File;
import com.chaquo.python.*;
import com.chaquo.python.android.AndroidPlatform;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
public class TunnelTest {
    @org.junit.Test public void metadataStatus() throws Exception {
        String id="tunnel_0123456789abcdef0123456789abcdef";
        assertEquals("ID: доступ подтверждён",TunnelActivity.metadataResult(0,"{\"id\":\""+id+"\"}",id));
        assertEquals("ID: HTTP 403",TunnelActivity.metadataResult(1,"{\"error\":{\"status_code\":403,\"message\":\"sk-private\"}}",id));
        assertEquals("ID: результат не определён",TunnelActivity.metadataResult(1,"sk-private 403",id));
        Context c=ApplicationProvider.getApplicationContext();
        ProcessBuilder pb=TunnelActivity.metadataClient(c,id);
        pb.command().add("--help");
        File log=new File(c.getCacheDir(),"metadata-help.log");
        java.lang.Process p=pb.redirectOutput(log).start();
        try{assertTrue(p.waitFor(25,TimeUnit.SECONDS));assertEquals(0,p.exitValue());}
        finally{p.destroyForcibly();log.delete();}
    }
    @org.junit.Test public void session() throws Exception {
        Context c=ApplicationProvider.getApplicationContext();
        if(!Python.isStarted())Python.start(new AndroidPlatform(c));
        PyObject api=Python.getInstance().getModule("relay_mcp");
        String path=c.getCacheDir()+"/probe.sock";
        PyObject server=api.callAttr("start",path,c.getCacheDir().getPath(),false);
        try{
            assertTrue(api.callAttr("probe",path).toBoolean());
            ProcessBuilder pb=TunnelActivity.client(c,"tunnel_0123456789abcdef0123456789abcdef",path,path+"h");
            pb.command().add("--help");
            File log=new File(c.getCacheDir(),"probe.log");
            java.lang.Process p=pb.redirectOutput(log).start();
            try{
                assertTrue(p.waitFor(25,TimeUnit.SECONDS));
                String help=new String(java.nio.file.Files.readAllBytes(log.toPath()),"UTF-8");
                assertTrue(help.substring(0,Math.min(500,help.length())),help.contains("tunnel")&&p.exitValue()==0);
            }finally{p.destroyForcibly();log.delete();}
            // Smoke the real run command, not only help. Never send a real key or hit OpenAI.
            ProcessBuilder offline=TunnelActivity.offlineClient(c,path,path+"h");
            File startupLog=new File(c.getCacheDir(),"startup.log");
            java.lang.Process running=offline.redirectOutput(startupLog).start();
            try{
                boolean exited=running.waitFor(8,TimeUnit.SECONDS);
                if(exited){
                    String raw=new String(java.nio.file.Files.readAllBytes(startupLog.toPath()),"UTF-8");
                    fail("Offline client exited early: "+running.exitValue()+" "+TunnelActivity.safeLocalLine(raw).substring(0,Math.min(800,TunnelActivity.safeLocalLine(raw).length())));
                }
            }finally{running.destroyForcibly();startupLog.delete();new File(path+"h").delete();}
        }finally{server.callAttr("stop");}
        assertFalse(new File(path).exists());
    }
}
