package org.watchrelay.control;

import android.app.job.*;
import android.content.*;
import com.google.firebase.messaging.*;

// A push is only a wake-up hint. Drive remains the authority for each request.
public final class WakeService extends FirebaseMessagingService {
    static boolean accept(Context c,String from,String action){
        return ChatJob.enabled(c)&&SyncJob.prefs(c).getBoolean("push",false)
            &&("/topics/"+RelayApp.TOPIC).equals(from)&&"check".equals(action);
    }
    @Override public void onMessageReceived(RemoteMessage m){
        if(!accept(this,m.getFrom(),m.getData().get("action")))return;
        SyncJob.prefs(this).edit().putLong("pushAt",System.currentTimeMillis()/1000).apply();
        ChatJob.retry(this);
    }
}
