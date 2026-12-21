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
    final String token;
    Cloud(Context c)throws Exception{
        AuthorizationResult r=Tasks.await(auth(c),40,TimeUnit.SECONDS);
        token=r.getAccessToken();
        if(r.hasResolution()||token==null)throw new IOException();
    }
    JSONObject request(String path,String type,byte[] data)throws Exception{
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
            if(conn.getResponseCode()/100!=2)throw new IOException("HTTP "+conn.getResponseCode());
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
    void send(File dir)throws Exception{
        String name="WatchRelay-GB",mime="application/vnd.google-apps.folder";
        JSONObject f=find("name='"+name+"' and mimeType='"+mime+"' and 'root' in parents").optJSONObject(name);
        if(f==null)f=request("drive/v3/files?fields=id","application/json",bytes(new JSONObject().put("name",name).put("mimeType",mime).toString()));
        String folder=f.getString("id");
        JSONObject files=find("'"+folder+"' in parents");
        File index=new File(dir,"GB_Health_Index.txt");
        for(File x:Objects.requireNonNull(dir.listFiles()))if(!x.equals(index))upload(x,folder,files);
        upload(index,folder,files);
    }
}
