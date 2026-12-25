package local.suixing.codex;

import android.app.*;
import android.content.*;
import android.os.*;
import org.json.JSONObject;
import java.util.*;

/** One process-wide transport, kept alive only by visible pages or an explicit user choice. */
public final class SyncService extends Service {
    static final String CHANNEL="suixing.transfer", STOP="local.suixing.STOP";
    static final int ONGOING=810, EVENT=811;
    static Link shared;
    static Store local;
    static SyncService instance;
    static boolean requested;
    static int visible;
    static final Handler main=new Handler(Looper.getMainLooper());
    static Store store(Context c){
        if(local==null)local=new Store(c.getApplicationContext());
        return local;
    }
    static Link enter(Context c){
        visible++;
        if(shared==null){
            shared=new Link(c.getApplicationContext(),store(c));
            shared.start();
        }
        return shared;
    }
    static void leave(){
        visible=Math.max(0,visible-1);
        main.postDelayed(SyncService::release,850);
    }
    static void release(){
        if(visible==0&&!requested&&shared!=null){
            shared.stop();
            shared=null;
        }
    }
    static void enable(Main ui,boolean on){
        Intent service=new Intent(ui,SyncService.class);
        if(on){
            try{
                ui.startForegroundService(service);
                requested=true;
            }catch(Exception e){requested=false;ui.toast("无法保持后台连接，请检查系统限制");}
        }else{
            requested=false;
            ui.stopService(service);
            release();
        }
    }
    static void signal(JSONObject answer){
        if(instance==null||answer==null)return;
        if(answer.has("device")&&!"phone_check".equals(answer.optJSONObject("device").optString("action")))
            instance.event("有一项操作等待你确认");
        else if("done".equals(answer.optString("state")))instance.event("对话有新回复");
        else if("error".equals(answer.optString("state")))instance.event("消息未完成，请打开随行查看");
    }
    Notification.Builder notice(String line){
        Intent intent=new Intent(this,Main.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent show=PendingIntent.getActivity(this,1,intent,PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(getApplicationInfo().icon)
            .setContentTitle("随行 · Codex").setContentText(line).setContentIntent(show)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true);
    }
    void event(String text){
        getSystemService(NotificationManager.class).notify(EVENT,notice(text).setAutoCancel(true).build());
    }
    public void onCreate(){
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL,"后台同步",NotificationManager.IMPORTANCE_LOW));
        instance=this;
    }
    public int onStartCommand(Intent i,int flags,int id){
        if(i==null||STOP.equals(i.getAction())||!requested){
            requested=false;stopSelf();return START_NOT_STICKY;
        }
        PendingIntent stop=PendingIntent.getService(this,2,new Intent(this,SyncService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
        startForeground(ONGOING,notice("后台同步已开启 · 仅连接配对电脑").setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"停止后台同步",stop).build()).build());
        return START_NOT_STICKY;
    }
    public IBinder onBind(Intent i){return null;}
    public void onDestroy(){
        instance=null;requested=false;stopForeground(true);
        getSystemService(NotificationManager.class).cancel(EVENT);
        release();
        if(shared!=null)shared.post(a->{if(a.foreground&&"connect".equals(a.mode))a.connect();});
        super.onDestroy();
    }
}