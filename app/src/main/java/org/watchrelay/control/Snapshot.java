package org.watchrelay.control;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.util.concurrent.TimeUnit;
import java.nio.file.Files;

// Fixed paths only. Root streams the bytes to a private, disposable directory.
final class Snapshot {
    static final String GB="/data/user/0/nodomain.freeyourgadget.gadgetbridge/databases/Gadgetbridge";
    static final String HC="/data/system_ce/0/healthconnect/healthconnect.db";
    static void copy(InputStream in,OutputStream out)throws IOException{
        byte[] buf=new byte[65536];
        int n;
        while((n=in.read(buf))!=-1)out.write(buf,0,n);
    }
    static void local(Context c,String uri,File dest)throws Exception{
        try(InputStream in=c.getContentResolver().openInputStream(Uri.parse(uri));
            OutputStream out=new FileOutputStream(dest)){
            if(in==null)throw new IOException();
            copy(in,out);
        }
    }
    static void root(String db,File dest)throws Exception{
        if(!GB.equals(db)&&!HC.equals(db))throw new SecurityException();
        File wal=new File(dest+"-wal");
        String cmd="set -e; f="+db+"; "+
            "meta(){ stat -c '%s %i %y' \"$f\"; if [ -f \"$f-wal\" ]; then stat -c '%s %i %y' \"$f-wal\"; fi; }; "+
            "test ! -s \"$f-journal\"; before=$(meta); set -- $(stat -c %s \"$f\"); "+
            "echo \"$1\"; cat \"$f\"; if [ -f \"$f-wal\" ]; then cat \"$f-wal\"; fi; "+
            "test ! -s \"$f-journal\" && test \"$before\" = \"$(meta)\"";
        for(int i=0;i<3;i++){
            Process proc=new ProcessBuilder("su","-c",cmd).redirectError(new File("/dev/null")).start();
            Thread guard=new Thread(()->{
                try{if(!proc.waitFor(90,TimeUnit.SECONDS))proc.destroyForcibly();}
                catch(InterruptedException ignored){}
            });
            guard.start();
            try(BufferedInputStream in=new BufferedInputStream(proc.getInputStream())){
                proc.getOutputStream().close();
                StringBuilder line=new StringBuilder();
                int b;
                while((b=in.read())!=-1&&b!=10&&line.length()<20)line.append((char)b);
                if(!line.toString().matches("[0-9]{1,14}"))throw new IOException("su");
                long left=Long.parseLong(line.toString());
                if(left<100||left>dest.getParentFile().getUsableSpace()-32000000)throw new IOException("space");
                try(OutputStream out=new FileOutputStream(dest)){
                    byte[] buf=new byte[65536];
                    while(left>0){
                        int n=in.read(buf,0,(int)Math.min(left,buf.length));
                        if(n<0)throw new EOFException();
                        out.write(buf,0,n);left-=n;
                    }
                }
                try(OutputStream out=new FileOutputStream(wal)){copy(in,out);}
                if(wal.length()==0)Files.deleteIfExists(wal.toPath());
                if(proc.waitFor()==0)return;
            }finally{proc.destroy();guard.interrupt();}
            Thread.sleep(800);
        }
        throw new IOException("changed");
    }
}
