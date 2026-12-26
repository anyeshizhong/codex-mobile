package local.suixing.codex;

import android.content.Context;
import android.hardware.usb.*;
import android.os.*;
import android.util.Base64;
import com.hoho.android.usbserial.driver.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Exactly one owner, including short, read-only chat captures. */
final class SerialLink implements Closeable {
    static SerialLink owner;
    static UsbDevice find(Main a)throws IOException{
        UsbManager manager=a.getSystemService(UsbManager.class);
        if(manager==null)throw new IOException("UNSUPPORTED · 系统没有 USB 主机接口");
        UsbDevice match=null;
        for(UsbDevice d:manager.getDeviceList().values()){
            if(d.getVendorId()!=0x1a86||d.getProductId()!=0x7523)continue;
            if(match!=null)throw new IOException("MULTIPLE · 请只接入一块 CH340");
            match=d;
        }
        if(match==null)throw new IOException("DETACHED · 未检测到 CH340 (1A86:7523)");
        return match;
    }
    static int baud(JSONObject options)throws Exception{
        Object n=options.has("baudRate")?options.get("baudRate"):115200;
        if(n instanceof Integer)switch((Integer)n){
            case 9600:case 19200:case 38400:case 57600:case 115200:case 230400:return (Integer)n;
        }
        throw new IOException("BAUD · 不支持的波特率");
    }
    final UsbSerialPort port;
    final int deviceId;
    private final ByteArrayOutputStream buffer=new ByteArrayOutputStream();
    private volatile boolean closed;
    private volatile String failure="";
    private boolean overflow;
    private SerialLink(UsbDevice device){
        deviceId=device.getDeviceId();
        port=new Ch34xSerialDriver(device).getPorts().get(0);
    }
    static SerialLink open(Main a,int deviceId,int baud)throws Exception{
        UsbDevice d=find(a);
        UsbManager usb=a.getSystemService(UsbManager.class);
        if(d.getDeviceId()!=deviceId||!usb.hasPermission(d))throw new IOException("DENIED · 请重新授权 CH340");
        SerialLink link=new SerialLink(d);
        synchronized(SerialLink.class){
            if(owner!=null)throw new IOException("BUSY · 串口已占用，请先断开原连接");
            owner=link;
        }
        try{
            UsbDeviceConnection c=usb.openDevice(d);
            if(c==null)throw new IOException("OPEN · 无法打开 USB 设备");
            try{
                link.port.open(c);
                link.port.setParameters(baud,8,UsbSerialPort.STOPBITS_1,UsbSerialPort.PARITY_NONE);
            }catch(Exception e){c.close();throw e;}
            new Thread(link::read,"sx-ch340-rx").start();
            return link;
        }catch(Exception e){link.close();throw e;}
    }
    void read(){
        byte[] data=new byte[4096];
        try{
            while(!closed){
                int n=port.read(data,0);
                if(n>0)synchronized(buffer){
                    int take=Math.min(n,32768-buffer.size());
                    buffer.write(data,0,take);buffer.notifyAll();
                    if(n>take)overflow=true;
                }
            }
        }catch(Exception e){
            if(!closed)failure="DETACHED · 设备已拔出或串口读取中断";
        }finally{close();}
    }
    byte[] drain()throws IOException{
        synchronized(buffer){
            if(!failure.isEmpty())throw new IOException(failure);
            if(overflow){overflow=false;buffer.reset();throw new IOException("OVERFLOW · 接收积压，请降低波特率");}
            byte[] bytes=buffer.toByteArray();buffer.reset();return bytes;
        }
    }
    synchronized void command(String op,JSONObject data)throws Exception{
        if(closed)throw new IOException("CLOSED · 请先连接串口");
        switch(op){
            case "write":
                byte[] bytes=Base64.decode(data.getString("base64"),Base64.NO_WRAP);
                if(bytes.length==0||bytes.length>4096)throw new IOException("SIZE · 每次发送 1–4096 字节");
                port.write(bytes,1000);break;
            case "setDTR":case "setRTS":
                if(!(data.get("value") instanceof Boolean))throw new IOException("控制位必须为布尔值");
                if(op.equals("setDTR"))port.setDTR(data.getBoolean("value"));else port.setRTS(data.getBoolean("value"));
                break;
            default:throw new IOException("不支持的串口操作");
        }
    }
    public synchronized void close(){
        if(closed)return;
        closed=true;
        try{port.close();}catch(Exception ignored){}
        finally{synchronized(SerialLink.class){if(owner==this)owner=null;}}
    }
    static String operation(JSONObject data)throws Exception{
        baud(data);
        if(data.has("op")&&!(data.get("op") instanceof String))throw new IOException("串口操作无效");
        String op=data.optString("op","read");
        int count=(data.has("baudRate")?1:0)+(data.has("op")?1:0);
        if(op.equals("exchange")){
            if(!(data.opt("text") instanceof String)||!data.getString("text").matches("[\\x20-\\x7e]{1,128}(?:\\r?\\n)?"))
                throw new IOException("仅支持单行 ASCII 命令");
            count++;
        }else if(op.equals("espFlash")||op.equals("espCheck")){
            if(baud(data)!=115200||!(data.opt("size") instanceof Integer)||data.getInt("size")<=64
                ||data.getInt("size")>Exchange.LIMIT-EspFlash.TABLE||!(data.opt("name") instanceof String)
                ||!(data.opt("sha256") instanceof String)||!data.getString("sha256").matches("[0-9a-f]{64}")
                ||!data.getString("name").equals("esp32-"+data.getString("sha256")+".sxf"))
                throw new IOException("固件包参数无效");
            count+=3;
        }else if(op.equals("espSync")){
            if(baud(data)!=115200)throw new IOException("握手仅支持 115200");
        }else if(!op.equals("read"))throw new IOException("串口操作无效");
        if(count!=data.length())throw new IOException("串口参数无效");
        return op;
    }
    static void check(PhoneApps app)throws IOException{
        if(!app.a.foreground||app.owner.req!=app.request||app.a.pauseEpoch!=app.captureEpoch
            ||app.a.ui!=app.ui||app.ui.full||app.request.optDouble("until")*1000<=System.currentTimeMillis())
            throw new IOException("采集已取消");
    }
    JSONObject sync(PhoneApps app)throws Exception{
        try{
            check(app);port.setDTR(false);port.setRTS(true);Thread.sleep(120);
            check(app);port.setDTR(true);port.setRTS(false);Thread.sleep(100);
        }finally{
            try{port.setDTR(false);}finally{port.setRTS(false);}
        }
        Thread.sleep(100);drain();
        EspSync parser=new EspSync();
        int received=0;
        for(int attempt=1;attempt<=6;attempt++){
            check(app);port.write(EspSync.request(),500);
            for(int i=0;i<10;i++){
                Thread.sleep(40);check(app);
                byte[] packet=drain();received+=packet.length;
                if(parser.accept(packet))return new JSONObject().put("sync",true).put("attempts",attempt)
                    .put("received",received).put("flashWritten",false);
            }
        }
        return new JSONObject().put("sync",false).put("received",received).put("flashWritten",false);
    }
    void reset()throws Exception{
        port.setDTR(false);port.setRTS(true);
        try{Thread.sleep(120);}finally{port.setRTS(false);}
    }
    JSONObject flash(PhoneApps app,boolean dry)throws Exception{
        EspFlash task=new EspFlash(new EspFlash.Wire(){
            public void beforeErase()throws Exception{
                check(app);
                if(!app.here())throw new IOException("原会话已失效");
                if(app.request.optDouble("until")*1000-System.currentTimeMillis()<140000)
                    throw new IOException("剩余时间不足，请重新发起");
            }
            public void send(byte[] packet)throws Exception{
                check(app);
                if(closed||!failure.isEmpty())throw new IOException("串口中断");
                port.write(packet,2000);
            }
            public byte[] receive()throws Exception{
                check(app);
                synchronized(buffer){
                    if(buffer.size()==0&&failure.isEmpty())buffer.wait(50);
                    return drain();
                }
            }
            public void progress(int percent){
                app.a.runOnUiThread(()->{if(app.here())app.a.toast("ESP32 写入 "+percent+"% · 请勿拔线");});
            }
        },app.firmware);
        if(!dry&&app.request.optDouble("until")*1000-System.currentTimeMillis()<145000)
            throw new IOException("剩余时间不足，未烧录，请重新发起");
        try{
            if(!sync(app).getBoolean("sync"))throw new IOException("无法进入下载模式");
            check(app);
            if(!app.here())throw new IOException("原会话已失效");
            task.run(dry);
            reset();
            return new JSONObject().put("op",app.serialOp).put("chip","ESP32").put("partitionMatched",true)
                .put("flashWritten",task.verified).put("verified",task.verified).put("address","0x10000")
                .put("bytes",task.image.length).put("packageSha256",app.data.getString("sha256"));
        }catch(Exception e){
            if(!task.started)try{reset();}catch(Exception ignored){}
            throw new IOException((task.verified?"写入已校验，复位失败":task.started?"写入可能不完整，请勿自动重试":"未烧录")+" · "+e.getMessage());
        }
    }
    static JSONObject capture(PhoneApps app,int deviceId,int baud)throws Exception{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        boolean truncated=false;
        String op=operation(app.data);
        check(app);
        JSONObject receipt=null;
        try(SerialLink link=open(app.a,deviceId,baud)){
            if("espCheck".equals(op))return link.flash(app,true);
            if("espFlash".equals(op))receipt=link.flash(app,false);
            if("espSync".equals(op))return link.sync(app);
            if("exchange".equals(op)){
                check(app);link.port.write(app.data.getString("text").getBytes(StandardCharsets.US_ASCII),1000);
            }
            long end=SystemClock.elapsedRealtime()+3000;
            while(SystemClock.elapsedRealtime()<end){
                check(app);
                Thread.sleep(40);
                byte[] bytes=link.drain();
                int take=Math.min(4096-data.size(),bytes.length);
                data.write(bytes,0,take);
                if(data.size()==4096){truncated=true;break;}
            }
        }catch(IOException e){
            if(receipt!=null)return receipt.put("bootLogError","启动日志采集中断，无法判断启动结果");
            throw e;
        }
        byte[] bytes=data.toByteArray();
        if(receipt!=null)return receipt.put("bootLog",new String(bytes,StandardCharsets.UTF_8)).put("truncated",truncated);
        return new JSONObject().put("op",op).put("baudRate",baud).put("bytes",bytes.length).put("truncated",truncated)
            .put("text",new String(bytes,StandardCharsets.UTF_8)).put("base64",Base64.encodeToString(bytes,Base64.NO_WRAP));
    }
}
