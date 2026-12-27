package local.suixing.codex;

import android.app.ActivityManager;
import android.content.*;
import android.hardware.*;
import android.hardware.usb.*;
import android.os.Handler;
import android.os.Looper;
import java.util.*;
import org.json.JSONArray;

/** Main-thread leases for the built-in device view only. No direct access from app frames. */
final class DeviceMonitor extends BroadcastReceiver implements SensorEventListener {
    static final DeviceMonitor shared=new DeviceMonitor();
    private final Set<WebUi> readers=Collections.newSetFromMap(new IdentityHashMap<WebUi,Boolean>());
    private final Handler handler=new Handler(Looper.getMainLooper());
    private Context ctx;
    private SensorManager sensors;
    private boolean receiver,sampling;
    private long last;
    private final Runnable report=new Runnable(){
        public void run(){
            if(readers.isEmpty())return;
            ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
            ((ActivityManager)ctx.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(info);
            broadcast("ram","available",info.availMem/1048576L,"total",info.totalMem/1048576L,
                "low",info.lowMemory);
            handler.postDelayed(this,3000);
        }
    };
    void acquire(WebUi ui){
        if(!readers.add(ui))return;
        if(readers.size()==1){
            ctx=ui.a.getApplicationContext();
            sensors=(SensorManager)ctx.getSystemService(Context.SENSOR_SERVICE);
            try{
                IntentFilter f=new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
                f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
                ctx.registerReceiver(this,f);receiver=true;
            }catch(RuntimeException ignored){}
            try{
                Sensor s=sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                sampling=s!=null&&sensors.registerListener(this,s,SensorManager.SENSOR_DELAY_UI);
            }catch(RuntimeException ignored){}
            report.run();
        }
        if(!sampling)ui.send("motion","error",true);
        usb();
    }
    void release(WebUi ui){
        if(!readers.remove(ui)||!readers.isEmpty())return;
        handler.removeCallbacks(report);
        if(sampling)sensors.unregisterListener(this);
        if(receiver)ctx.unregisterReceiver(this);
        sampling=receiver=false;ctx=null;sensors=null;last=0;
    }
    void broadcast(String kind,Object... values){
        for(WebUi ui:readers)if(!ui.closed&&ui.a.foreground&&ui.running==CanvasShelf.METER)
            ui.send(kind,values);
    }
    public void onReceive(Context context,Intent intent){if(!readers.isEmpty())usb();}
    private void usb(){
        try{
            UsbManager usb=(UsbManager)ctx.getSystemService(Context.USB_SERVICE);
            JSONArray devices=new JSONArray();
            for(UsbDevice d:usb.getDeviceList().values())
                devices.put(String.format(Locale.ROOT,"VID %04X   ·   PID %04X",d.getVendorId(),d.getProductId()));
            broadcast("usb","devices",devices,"host",ctx.getPackageManager().hasSystemFeature("android.hardware.usb.host"));
        }catch(RuntimeException e){broadcast("usb","error",true);}
    }
    public void onAccuracyChanged(Sensor sensor,int accuracy){}
    public void onSensorChanged(SensorEvent e){
        if(e.timestamp-last<65000000L)return;
        last=e.timestamp;
        broadcast("motion","x",e.values[0],"y",e.values[1],"z",e.values[2]);
    }
}