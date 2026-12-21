package org.watchrelay.control;

import android.content.Context;
import com.google.android.gms.auth.api.identity.*;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.tasks.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.*;

final class Cloud {
    static Task<AuthorizationResult> auth(Context c){
        AuthorizationRequest r=AuthorizationRequest.builder().setRequestedScopes(
            Collections.singletonList(new Scope("https://www.googleapis.com/auth/drive.file"))).build();
        return Identity.getAuthorizationClient(c).authorize(r);
    }
    static final class Failure extends IOException {
        final boolean retry;
        Failure(String message){this(message,false);}
        Failure(String message,boolean retry){super(message);this.retry=retry;}
    }
    static boolean transientError(Throwable e){
        if(e instanceof java.util.concurrent.ExecutionException && e.getCause()!=null)e=e.getCause();
        if(e instanceof Failure)return ((Failure)e).retry;
        if(e instanceof com.google.android.gms.common.api.ApiException)
            return ((com.google.android.gms.common.api.ApiException)e).getStatusCode()==7;
        return e instanceof java.util.concurrent.TimeoutException ||
            (e instanceof IOException && !"duplicates".equals(e.getMessage()));
    }
    static String explain(Throwable ex){
        if(ex instanceof java.util.concurrent.ExecutionException && ex.getCause()!=null)ex=ex.getCause();
        if(ex instanceof Failure)return ex.getMessage();
        if(ex instanceof com.google.android.gms.common.api.ApiException){
            int code=((com.google.android.gms.common.api.ApiException)ex).getStatusCode();
            String hint;
            switch(code){
                case 10:hint="Проверьте Android OAuth, пакет и SHA-1";break;
                case 7:hint="Ошибка сети. Проверьте подключение";break;
                case 16:case 12501:hint="Авторизация отменена или прервана";break;
                case 4:hint="Нужен вход в аккаунт Google";break;
                case 17:hint="Проверьте доступность Google Play Services";break;
                default:hint="Проверьте OAuth и доступ аккаунта в Google Cloud";
            }
            return "Google "+code+" · "+hint;
        }
        if(ex instanceof java.net.UnknownHostException)return "Нет связи с Google";
        if(ex instanceof java.net.SocketTimeoutException || ex instanceof java.util.concurrent.TimeoutException)return "Истекло время ожидания Google";
        return "Не удалось подключиться · "+ex.getClass().getSimpleName();
    }
    static Failure serverError(int status,InputStream body){
        String reason="";
        if(body!=null)try(InputStream in=body){
            byte[] data=new byte[8192];
            int len=0,n;
            while(len<data.length&&(n=in.read(data,len,data.length-len))>0)len+=n;
            String message=new String(data,0,len,StandardCharsets.UTF_8);
            for(String allowed:new String[]{"SERVICE_DISABLED","accessNotConfigured","ACCESS_TOKEN_SCOPE_INSUFFICIENT","insufficientPermissions","storageQuotaExceeded","rateLimitExceeded","userRateLimitExceeded"})
                if(message.contains(allowed)){reason=allowed;break;}
        }catch(IOException ignored){}
        String hint="";
        if(status==401)hint=" · Подключите аккаунт заново";
        else if(reason.equals("SERVICE_DISABLED")||reason.equals("accessNotConfigured"))hint=" · Включите Google Drive API в проекте OAuth";
        else if(reason.equals("storageQuotaExceeded"))hint=" · Недостаточно места на Диске";
        else if(status==403)hint=" · Проверьте права доступа и квоты Drive API";
        return new Failure("Drive HTTP "+status+(reason.isEmpty()?"":" · "+reason)+hint,status==408||status==429||status>=500||reason.equals("rateLimitExceeded")||reason.equals("userRateLimitExceeded"));
    }
    final String token;
    Cloud(String token){this.token=token;}
    void probe()throws Exception{
        request("drive/v3/files?pageSize=1&fields=files(id)",null,null).getJSONArray("files");
    }
    Cloud(Context c)throws Exception{
        AuthorizationResult r=Tasks.await(auth(c),40,TimeUnit.SECONDS);
        token=r.getAccessToken();
        if(r.hasResolution()||token==null||token.isEmpty())throw new Failure("Подключите Google Диск заново");
    }
    JSONObject request(String path,String type,byte[] data)throws Exception{
        check.run();
        HttpURLConnection conn=(HttpURLConnection)new URL("https://www.googleapis.com/"+path).openConnection();
        try{
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);conn.setReadTimeout(45000);
            conn.setRequestProperty("Authorization","Bearer "+token);
            if(data!=null){
                conn.setDoOutput(true);conn.setRequestMethod(path.contains("files/")?"PATCH":"POST");
                conn.setRequestProperty("Content-Type",type);
                conn.setFixedLengthStreamingMode(data.length);
                try(OutputStream out=conn.getOutputStream()){out.write(data);}
            }
            int status=conn.getResponseCode();
            if(status/100!=2)throw serverError(status,conn.getErrorStream());
            try(InputStream in=conn.getInputStream()){
                ByteArrayOutputStream buf=new ByteArrayOutputStream();Snapshot.copy(in,buf);
                return new JSONObject(buf.toString("UTF-8"));
            }
        }finally{conn.disconnect();}
    }
    JSONObject find(String query)throws Exception{
        JSONObject res=request("drive/v3/files?fields=nextPageToken,files(id,name,md5Checksum)&pageSize=100&q="+
            URLEncoder.encode("trashed=false and "+query,"UTF-8"),null,null);
        if(res.has("nextPageToken"))throw new IOException();
        JSONObject files=new JSONObject();JSONArray list=res.getJSONArray("files");
        for(int i=0;i<list.length();i++){
            JSONObject f=list.getJSONObject(i);
            String key=f.getString("name");
            if(files.has(key))throw new IOException("duplicates");
            files.put(key,f);
        }
        return files;
    }
    static byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    void upload(File file,String folder,JSONObject files)throws Exception{
        String name=file.getName();
        JSONObject item=files.optJSONObject(name);
        byte[] data=Files.readAllBytes(file.toPath());
        StringBuilder hash=new StringBuilder();
        for(byte b:java.security.MessageDigest.getInstance("MD5").digest(data))hash.append(String.format(Locale.ROOT,"%02x",b&255));
        if(item!=null&&hash.toString().equals(item.optString("md5Checksum")))return;
        if(item==null){
            JSONObject meta=new JSONObject().put("name",name).put("parents",new JSONArray().put(folder)).put("mimeType","text/plain");
            item=request("drive/v3/files?fields=id","application/json",bytes(meta.toString()));
        }
        JSONObject uploaded=request("upload/drive/v3/files/"+item.getString("id")+"?uploadType=media&fields=md5Checksum","text/plain",data);
        if(!hash.toString().equals(uploaded.getString("md5Checksum")))throw new IOException("checksum");
    }
    private Runnable check=()->{};
    String folder()throws Exception{
        String name="WatchRelay-GB",mime="application/vnd.google-apps.folder";
        JSONObject f=find("name='"+name+"' and mimeType='"+mime+"' and 'root' in parents").optJSONObject(name);
        if(f==null)f=request("drive/v3/files?fields=id","application/json",bytes(new JSONObject().put("name",name).put("mimeType",mime).toString()));
        return f.getString("id");
    }
    void send(File dir,Runnable guard)throws Exception{
        check=guard;
        String folder=folder();
        JSONObject files=find("'"+folder+"' in parents");
        File index=new File(dir,"GB_Health_Index.txt");
        for(File x:Objects.requireNonNull(dir.listFiles()))if(!x.equals(index))upload(x,folder,files);
        upload(index,folder,files);
    }
}
