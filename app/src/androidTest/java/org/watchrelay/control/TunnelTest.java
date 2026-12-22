package org.watchrelay.control;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import java.io.File;
import com.chaquo.python.*;
import com.chaquo.python.android.AndroidPlatform;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
public class TunnelTest {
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
        }finally{server.callAttr("stop");}
        assertFalse(new File(path).exists());
    }
}
