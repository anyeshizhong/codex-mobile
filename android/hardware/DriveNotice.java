package local.suixing.codex;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.provider.Settings;
import java.util.UUID;

/** Optional system-media receiver. No file access, polling service or USB permission. */
public final class DriveNotice extends BroadcastReceiver {
    static final String CHANNEL="suixing.drives", KEY="driveNotice", OPEN="local.suixing.codex.OPEN_DRIVE";
    static final int ID=812, REQUEST=52;
    static String token(Context c){return Pair.prefs(c).getString(KEY,"");}
    static NotificationManager manager(Context c){return c.getSystemService(NotificationManager.class);}
    static boolean enabled(Context c){
        NotificationManager m=manager(c);
        NotificationChannel ch=m.getNotificationChannel(CHANNEL);
        return m.areNotificationsEnabled()&&ch!=null&&ch.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    static void configure(Main a){
        NotificationManager m=manager(a);
        m.createNotificationChannel(new NotificationChannel(CHANNEL,"外接存储",NotificationManager.IMPORTANCE_HIGH));
        boolean on=!token(a).isEmpty();
        new AlertDialog.Builder(a).setTitle("外接存储通知")
            .setMessage((on?(enabled(a)?"已开启":"系统未允许显示"):"未开启")+"\n接入 SD 卡或 U 盘后提供打开入口和系统存储设置。通知不读取文件，不需要后台同步。")
            .setPositiveButton(on?"关闭提醒":"开启提醒",(d,w)->{
                if(on){Pair.prefs(a).edit().remove(KEY).apply();m.cancel(ID);return;}
                if(Build.VERSION.SDK_INT>=33&&a.checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0){
                    a.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},REQUEST);
                }else enable(a);
            }).setNeutralButton("通知设置",(d,w)->settings(a)).setNegativeButton("返回",null).show();
    }
    static void settings(Main a){
        try{
            Intent intent=new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,a.getPackageName());
            if(manager(a).areNotificationsEnabled())intent.setAction(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_CHANNEL_ID,CHANNEL);
            a.startActivity(intent);
        }catch(RuntimeException e){a.toast("请在系统设置中查看随行的通知权限");}
    }
    static void enable(Main a){
        if(!enabled(a)){a.toast("请在通知设置中允许随行的外接存储通知");settings(a);return;}
        Pair.prefs(a).edit().putString(KEY,UUID.randomUUID().toString()).apply();
        refresh(a);a.toast("已开启外接存储提醒");
    }
    public void onReceive(Context c,Intent i){
        if(!token(c).isEmpty())refresh(c);
    }
    static void refresh(Context c){
        NotificationManager m=manager(c);
        String key=token(c);
        if(key.isEmpty()||!enabled(c))return;
        try{
            Drives drives=new Drives(c);
            if(drives.mounted.isEmpty()){m.cancel(ID);return;}
            Intent open=new Intent(c,Main.class).setAction(OPEN).putExtra(KEY,key)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent show=PendingIntent.getActivity(c,ID,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b=new Notification.Builder(c,CHANNEL).setSmallIcon(c.getApplicationInfo().icon)
                .setContentTitle("外接存储已就绪").setContentText("点按浏览 SD 卡或 U 盘")
                .setVisibility(Notification.VISIBILITY_SECRET).setOnlyAlertOnce(true).setContentIntent(show)
                .addAction(new Notification.Action.Builder(null,"外接文件",show).build());
            Intent storage=new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS);
            if(storage.resolveActivity(c.getPackageManager())!=null)
                b.addAction(new Notification.Action.Builder(null,"存储设置",
                    PendingIntent.getActivity(c,ID+1,storage,PendingIntent.FLAG_IMMUTABLE)).build());
            m.notify(ID,b.build());
        }catch(RuntimeException ignored){m.cancel(ID);}
    }
    static boolean accepts(Context c,Intent i){
        String key=token(c);
        return i!=null&&OPEN.equals(i.getAction())&&!key.isEmpty()&&key.equals(i.getStringExtra(KEY));
    }
}
