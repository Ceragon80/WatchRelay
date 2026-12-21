package org.watchrelay.control;

import android.app.job.*;
import android.content.*;
import android.net.*;

// One durable request to re-read the sources. No payload or path is queued.
final class Recovery {
    static final int ID=41402;
    static final String KEY="refreshOnNetwork";
    private static ConnectivityManager.NetworkCallback observer;
    static volatile long losses;
    static boolean enabled(Context c){
        SharedPreferences p=SyncJob.prefs(c);
        return p.getBoolean("cloud",false)&&p.getInt("interval",0)>0;
    }
    static boolean pending(Context c){
        return enabled(c)&&SyncJob.prefs(c).getBoolean(KEY,false);
    }
    static boolean valid(NetworkCapabilities n){
        return n!=null&&n.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            &&n.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }
    static boolean online(Context c){
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        return valid(cm.getNetworkCapabilities(cm.getActiveNetwork()));
    }
    static JobInfo job(Context c,long delay){
        JobInfo.Builder b=new JobInfo.Builder(ID,new ComponentName(c,SyncJob.class))
            .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setBackoffCriteria(60000,JobInfo.BACKOFF_POLICY_EXPONENTIAL);
        if(delay>0)b.setMinimumLatency(delay);
        return b.build();
    }
    static synchronized void clear(Context c){
        SyncJob.prefs(c).edit().remove(KEY).apply();
        if(!SyncJob.recovering)c.getSystemService(JobScheduler.class).cancel(ID);
    }
    static synchronized void request(Context c,long delay){
        if(!enabled(c))return;
        SyncJob.prefs(c).edit().putBoolean(KEY,true).apply();
        if(SyncJob.recovering)return; // jobFinished(true) applies system backoff
        JobScheduler js=c.getSystemService(JobScheduler.class);
        try{
            JobInfo old=js.getPendingJob(ID);
            if(old!=null && (delay>0||old.getMinLatencyMillis()==0))return;
            if(js.schedule(job(c,delay))==JobScheduler.RESULT_SUCCESS)return;
        }catch(RuntimeException ignored){}
        SyncJob.prefs(c).edit().putString("driveStatus","Повтор при следующем автосборе").apply();
    }
    static synchronized void configure(Context context){
        Context c=context.getApplicationContext();
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        if(!enabled(c)){
            clear(c);
            if(observer!=null){
                try{cm.unregisterNetworkCallback(observer);}catch(RuntimeException ignored){}
                observer=null;
            }
            return;
        }
        if(observer!=null)return;
        observer=new ConnectivityManager.NetworkCallback(){
            boolean down=false;
            @Override public void onLost(Network n){
                synchronized(Recovery.class){
                    if(this!=observer)return;
                    losses++;
                    down=true;
                    request(c,0);
                }
            }
            @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){
                synchronized(Recovery.class){
                    if(this!=observer)return;
                    if(!valid(caps)){
                        if(!down)losses++;
                        down=true;
                        request(c,0);
                    }else if(down){
                        down=false;
                        if(pending(c)){
                            request(c,0);
                            // Do not wait for Android batching if this process is alive.
                            // The persisted job remains a fallback if the process dies.
                            SyncJob.queue.execute(()->{
                                if(pending(c)&&online(c)&&!SyncJob.recovering)
                                    SyncJob.submit(c,null,new SyncJob.Attempt(true));
                            });
                        }
                    }
                }
            }
        };
        try{cm.registerDefaultNetworkCallback(observer);}catch(RuntimeException ignored){observer=null;}
        if(!online(c))request(c,0);
        else if(pending(c))request(c,0);
    }
}
