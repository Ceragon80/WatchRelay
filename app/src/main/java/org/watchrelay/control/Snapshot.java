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
    static final class Problem extends IOException {
        final String code;
        Problem(String code,String hint){super(code+" · "+hint);this.code=code;}
    }
    // Read through stdout only. Never write into a source database directory.
    static String reader(String db){
        if(!db.matches("/[A-Za-z0-9._/-]+"))throw new IllegalArgumentException();
        return "f='"+db+"'; "+
            "fail(){ echo WRERR $1; exit 28; }; "+
            "[ -f \"$f\" ] || fail PATH; [ -r \"$f\" ] || fail READ; "+
            "meta(){ /system/bin/toybox stat -c '%s %i %y' \"$f\" || return 1; "+
            "if [ -f \"$f-wal\" ]; then /system/bin/toybox stat -c '%s %i %y' \"$f-wal\" || return 1; fi; }; "+
            // SQLite PERSIST leaves an allocated journal with a zeroed header.
            "quiet(){ [ ! -s \"$f-journal\" ] && return 0; "+
            "h=$(/system/bin/toybox head -c 8 \"$f-journal\" | /system/bin/toybox base64); [ \"$h\" = AAAAAAAAAAA= ]; }; "+
            "quiet || fail JOURNAL; before=$(meta) || fail STAT; "+
            "size=$(/system/bin/toybox stat -c %s \"$f\") || fail STAT; "+
            "w=0; if [ -f \"$f-wal\" ]; then w=$(/system/bin/toybox stat -c %s \"$f-wal\") || fail WAL; fi; "+
            "echo WRDATA $size $w; /system/bin/toybox cat \"$f\" || exit 29; "+
            "if [ \"$w\" != 0 ]; then /system/bin/toybox cat \"$f-wal\" || exit 30; fi; "+
            "quiet || exit 31; after=$(meta) || exit 31; [ \"$before\" = \"$after\" ] || exit 31; exit 0";
    }
    static String root(String db,File dest)throws Exception{
        if(!GB.equals(db)&&!HC.equals(db))throw new SecurityException();
        String cmd="[ \"$(/system/bin/id -u)\" = 0 ] || { echo WRERR UID; exit 27; }; "+reader(db);
        String previous="";
        for(int i=0;i<4;i++){
            boolean global=i%2==0;
            String mode=global?"su -M":"su";
            try{
                ProcessBuilder pb=global?new ProcessBuilder("su","-M","-c",cmd):new ProcessBuilder("su","-c",cmd);
                receive(pb,dest);
                return mode+" · база "+dest.length()/1024+" КБ · WAL "+new File(dest+"-wal").length()/1024+" КБ";
            }catch(Problem ex){
                if(ex.code.equals("SPACE")||ex.code.equals("UID")||ex.code.equals("TIMEOUT"))throw ex;
                if(i==3||i==1&&!ex.code.matches("JOURNAL|CHANGED|SHORT")&&!previous.matches("JOURNAL|CHANGED|SHORT"))
                    throw new Problem(ex.code,mode+" · "+ex.getMessage().substring(ex.code.length()+3)+" · su -M: "+previous);
                previous=ex.code;
            }
            Thread.sleep(700);
        }
        throw new Problem("CHANGED","Повторите после синхронизации часов");
    }
    static void receive(ProcessBuilder pb,File dest)throws Exception{
        Process proc;
        try{proc=pb.redirectError(new File("/dev/null")).start();}
        catch(IOException e){throw new Problem("START","Не удалось запустить процесс чтения");}
        java.util.concurrent.atomic.AtomicBoolean timeout=new java.util.concurrent.atomic.AtomicBoolean();
        Thread guard=new Thread(()->{
            try{if(!proc.waitFor(120,TimeUnit.SECONDS)){timeout.set(true);proc.destroyForcibly();}}
            catch(InterruptedException ignored){}
        });
        guard.start();
        try(BufferedInputStream in=new BufferedInputStream(proc.getInputStream())){
            proc.getOutputStream().close();
            String line="";
            for(int i=0;i<10;i++){
                StringBuilder buf=new StringBuilder();int ch;
                while((ch=in.read())!=-1&&ch!=10&&buf.length()<512)buf.append((char)ch);
                line=buf.toString().trim();
                if(line.startsWith("WRDATA ")||line.startsWith("WRERR ")||ch<0)break;
            }
            switch(line){
                case "WRERR UID":throw new Problem("UID","Права ROOT не получены");
                case "WRERR PATH":throw new Problem("PATH","База недоступна в профиле Android 0");
                case "WRERR READ":throw new Problem("READ","Отказ в чтении базы");
                case "WRERR JOURNAL":throw new Problem("JOURNAL","Активный журнал SQLite. Повторите позже");
                case "WRERR STAT":throw new Problem("STAT","Не удалось проверить размер базы");
                case "WRERR WAL":throw new Problem("WAL","Отказ в доступе к журналу WAL");
            }
            if(!line.matches("WRDATA [0-9]{1,14} [0-9]{1,14}")){
                String status=proc.waitFor(2,TimeUnit.SECONDS)?""+proc.exitValue():"?";
                throw new Problem("HEADER","Нет ответа от команды чтения, код "+status);
            }
            String[] sizes=line.split(" ");
            long size=Long.parseLong(sizes[1]),w=Long.parseLong(sizes[2]);
            long free=dest.getParentFile().getUsableSpace();
            if(size<100)throw new Problem("EMPTY","Слишком маленькая база");
            if(free>0&&size+w+32000000>free)throw new Problem("SPACE","Свободно "+free/1000000+" МБ, нужно "+((size+w)/1000000+33)+" МБ");
            exact(in,dest,size);
            File wal=new File(dest+"-wal");
            if(w>0)exact(in,wal,w);else Files.deleteIfExists(wal.toPath());
            if(in.read()!=-1||proc.waitFor()!=0)throw new Problem("CHANGED","База менялась во время чтения. Повторите позже");
            try(InputStream db=new FileInputStream(dest)){
                byte[] header=new byte[16];
                if(db.read(header)!=16||!new String(header,"US-ASCII").equals("SQLite format 3\0"))
                    throw new Problem("FORMAT","Не распознан заголовок SQLite");
            }
        }finally{
            guard.interrupt();proc.destroy();
            if(timeout.get())throw new Problem("TIMEOUT","Нет ответа более двух минут");
        }
    }
    static void exact(InputStream in,File file,long left)throws IOException{
        try(OutputStream out=new FileOutputStream(file)){
            byte[] buf=new byte[65536];
            while(left>0){
                int n=in.read(buf,0,(int)Math.min(left,buf.length));
                if(n<0)throw new Problem("SHORT","Копирование базы прервано");
                out.write(buf,0,n);left-=n;
            }
        }
    }
}
