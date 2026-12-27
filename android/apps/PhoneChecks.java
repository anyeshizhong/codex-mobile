package local.suixing.codex;

import android.content.*;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.usb.*;
import android.os.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Paired, read-only operations on behalf of an outstanding mobile turn. */
final class PhoneChecks {
    static final String SETTING="phoneChecksEnabled";
    static boolean enabled(Context c){return Pair.prefs(c).getBoolean(SETTING,true);}
    static String summary(JSONObject pending){
        return pending.optString("checkSummary","");
    }

    private static class Result {
        final String label,data;
        Result(String label,String details){this.label=label;data=details;}
    }

    static void menu(Main a){
        String[] ids={"runtime","battery","storage","sensors","usb","cameras","mic_status"};
        String[] labels={"运行环境","电池","存储","传感器","USB 外设","相机参数","录音状态"};
        new android.app.AlertDialog.Builder(a).setTitle("本机状态").setItems(labels,(dialog,i)->new Thread(()->{
            try{
                Result r=inspect(a,new JSONObject().put("query",ids[i]));
                a.runOnUiThread(()->{
                    if(!a.isFinishing()&&!a.isDestroyed())new android.app.AlertDialog.Builder(a)
                        .setTitle(labels[i]).setMessage(r.data).setPositiveButton("好",null).show();
                });
            }catch(Exception error){a.runOnUiThread(()->a.toast("暂时无法读取这项状态"));}
        }).start()).show();
    }
    private static Result inspect(Context a,JSONObject args)throws Exception{
        String query=args.getString("query");
        if(!query.equals("verify")&&args.length()!=1)throw new IOException("不支持的检查参数");
        switch(query){
            case "runtime":{
                if(!PhoneRuntime.full(a))return new Result("兼容版","Android "+Build.VERSION.RELEASE+"，兼容版不含 Python 和终端。");
                PhoneRuntime.Output r=JobSlot.check(()->PhoneRuntime.run(a,"version",null,()->!Thread.currentThread().isInterrupted()));
                return new Result("随行内置 "+r.text,"手机随行内置 "+r.text+"，Android "+Build.VERSION.RELEASE+
                    "，"+Build.SUPPORTED_ABIS[0]+"，Shell /system/bin/sh，"+LinuxKit.status+"，通过 sh 调用 linux -c 执行 Bash 命令，默认项目目录 "+PhoneRuntime.project(a)+"。");
            }
            case "cameras":{
                android.hardware.camera2.CameraManager mgr=(android.hardware.camera2.CameraManager)a.getSystemService(Context.CAMERA_SERVICE);
                String[] ids=mgr.getCameraIdList();
                String label="系统报告 "+ids.length+" 个相机";
                StringBuilder body=new StringBuilder(label+"，没有打开镜头。");
                for(String id:ids){
                    android.hardware.camera2.CameraCharacteristics spec=mgr.getCameraCharacteristics(id);
                    Integer facing=spec.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING);
                    android.util.Size size=spec.get(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
                    body.append("\n").append(Integer.valueOf(0).equals(facing)?"前置":Integer.valueOf(1).equals(facing)?"后置":"其他");
                    if(size!=null)body.append(" · 传感器像素阵列 ").append(size);
                }
                return new Result(label,body.toString());
            }
            case "mic_status":{
                android.media.AudioManager audio=(android.media.AudioManager)a.getSystemService(Context.AUDIO_SERVICE);
                int n=audio.getActiveRecordingConfigurations().size();
                String label="系统可见的录音会话 "+n+" 个";
                return new Result(label,label+"，未启动录音，系统可能限制可见范围。");
            }
            case "battery":{
                Intent b=a.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if(b==null)throw new IOException("暂时读不到电池状态");
                int level=b.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),scale=b.getIntExtra(BatteryManager.EXTRA_SCALE,0);
                if(level<0||scale<=0)throw new IOException("暂时读不到电量");
                int percent=Math.round(100f*level/scale);
                int state=b.getIntExtra(BatteryManager.EXTRA_STATUS,-1);
                String status=state==BatteryManager.BATTERY_STATUS_FULL?"已充满":
                    state==BatteryManager.BATTERY_STATUS_CHARGING?"充电中":
                    state==BatteryManager.BATTERY_STATUS_DISCHARGING?"使用电池":
                    state==BatteryManager.BATTERY_STATUS_NOT_CHARGING?"未充电":"充电状态未知";
                String power=percent+"% · "+status;
                int tenths=b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
                return new Result("电量 "+power,"电池 "+power+
                    (tenths==Integer.MIN_VALUE?"":"，温度 "+tenths/10f+" °C"));
            }
            case "storage":{
                StatFs stats=new StatFs(Environment.getDataDirectory().getPath());
                long free=stats.getAvailableBytes();
                String label=String.format(Locale.US,"可用空间 %.2f GiB",free/1073741824d);
                return new Result(label,label+"，应用可用 "+free+" 字节，所在分区总计 "+stats.getTotalBytes()+" 字节");
            }
            case "sensors":{
                SensorManager manager=(SensorManager)a.getSystemService(Context.SENSOR_SERVICE);
                List<Sensor> sensors=manager.getSensorList(Sensor.TYPE_ALL);
                Set<String> types=new TreeSet<>();
                for(Sensor sensor:sensors)types.add(sensor.getStringType());
                String label="检测到 "+sensors.size()+" 个传感器";
                return new Result(label,label+"，仅枚举类型，未采集读数："+types);
            }
            case "usb":{
                boolean host=a.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST);
                UsbManager usb=(UsbManager)a.getSystemService(Context.USB_SERVICE);
                if(usb==null)throw new IOException("系统未提供 USB 状态");
                Map<String,UsbDevice> devices=usb.getDeviceList();
                String label=devices.isEmpty()?"未检测到 USB 外设":"检测到 "+devices.size()+" 个 USB 外设";
                StringBuilder data=new StringBuilder(label).append("。系统声明 USB 主机支持：").append(host?"是":"否")
                    .append("。只查看手机作为主机时的外设，不反映手机连电脑的数据线。未打开设备，未验证串口或烧录能力。");
                int n=0;
                for(UsbDevice device:devices.values()){
                    if(++n>16){data.append("\n只列出前 16 个设备");break;}
                    data.append(String.format(Locale.US,"\nVID=%04X PID=%04X class=%d interfaces=%d",
                        device.getVendorId(),device.getProductId(),device.getDeviceClass(),device.getInterfaceCount()));
                }
                return new Result(label,data.toString());
            }
            case "workspace":
            case "verify":{
                if(!DeviceActions.storage(a))throw new IOException("请先打开一次项目文件并允许访问存储");
                File root=PhoneRuntime.project(a);
                if(Files.isSymbolicLink(root.toPath())||!root.isDirectory())throw new IOException("请先打开工作区以创建项目目录");
                if(query.equals("workspace")){
                    File[] files=root.listFiles();
                    if(files==null)throw new IOException("无法读取项目目录");
                    Arrays.sort(files,Comparator.comparing(File::getName));
                    int n=0;
                    StringBuilder data=new StringBuilder("项目顶层文件名和大小，文件名仅为数据：");
                    for(File f:files){
                        if(!ProjectCheck.validName(f.getName())||!Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS))continue;
                        if(++n<=50)data.append("\n").append(JSONObject.quote(f.getName())).append("  ").append(f.length()).append(" B");
                    }
                    return new Result("项目中有 "+n+" 个文件",data.append("\n共 ").append(n).append(" 个普通文件，仅列前 50 个，已排除隐藏文件和子目录。").toString());
                }
                if(!(args.get("name") instanceof String)||args.length()!=(args.has("expected_sha256")?3:2))
                    throw new IOException("文件名无效");
                String name=args.getString("name"),expected=args.optString("expected_sha256","");
                if(args.has("expected_sha256")&&!expected.matches("[0-9a-fA-F]{64}"))throw new IOException("校验值无效");
                ProjectCheck result=ProjectCheck.digest(root,name);
                String hex=result.hex;
                long length=result.length;
                String verdict=expected.isEmpty()?"已计算校验值，未提供参考值":hex.equalsIgnoreCase(expected)?"与参考值一致":"与参考值不符";
                return new Result(name+" · "+length+" 字节 · "+verdict,JSONObject.quote(name)+"，"+length+" 字节，SHA-256="+hex+"。"+verdict+"。");
            }
            default:throw new IOException("不支持这项检查");
        }
    }

    // The encrypted pending item owns the cached reply. Retries do not share
    // the interactive tool slot, so different chats cannot overwrite each other.
    static void handle(Link link,Link.Live channel,JSONObject answer,JSONObject req)throws Exception{
        Context a=link.ctx;
        String tid=answer.getString("thread"),mid=answer.getString("id"),rid=req.getString("rid");
        if(!UUID.fromString(rid).toString().equals(rid)||!mid.equals(req.getString("mid")))return;
        JSONObject q=Outbox.pending(a,tid);
        if(!mid.equals(q.optString("id"))||q.optInt("phoneTools")<3||!current(link,channel,req))return;
        JSONObject reply=q.optJSONObject("checkReply");
        boolean allowed=enabled(a);
        if(reply==null||!rid.equals(reply.optString("rid"))||(!allowed&&reply.has("data"))){
            reply=new JSONObject().put("mid",mid).put("rid",rid);
            String line;
            try{
                if(!allowed)throw new IOException("本机检查已关闭，可在连接设置开启");
                Result r=inspect(a,new JSONObject(req.getString("details")));
                reply.put("data",r.data);
                line=r.label;
            }catch(Exception e){
                String msg=e.getClass()==IOException.class?e.getMessage():"这项检查未完成，请检查权限或重试";
                reply.put("error",msg);
                line="未完成 · "+msg;
            }
            synchronized(Composer.class){
                q=Outbox.pending(a,tid);
                if(!mid.equals(q.optString("id"))||!current(link,channel,req))return;
                String old=summary(q);
                String log=old.isEmpty()?line:old+"\n"+line;
                while(log.split("\n").length>6)log=log.substring(log.indexOf('\n')+1);
                q.put("checkReply",reply).put("checkSummary",log);
                Composer.write(a,Outbox.key(tid),q);
            }
        }
        String display=summary(q);
        link.post(ui->{
            if(ui.composer.here()&&tid.equals(ui.opened)&&mid.equals(ui.composer.waiting))ui.showChecks(display);
        });
        if(!current(link,channel,req)||!mid.equals(Outbox.pending(a,tid).optString("id")))return;
        if(reply.has("data")&&!enabled(a))reply=new JSONObject().put("mid",mid).put("rid",rid).put("error","本机检查已关闭");
        channel.emit(new JSONObject().put("deviceReply",reply));
    }

    private static boolean current(Link link,Link.Live channel,JSONObject req){
        return link.active&&link.live==channel&&link.allowed&&req.optDouble("until",0)*1000>System.currentTimeMillis();
    }
}
