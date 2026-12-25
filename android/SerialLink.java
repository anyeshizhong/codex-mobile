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
                    buffer.write(data,0,take);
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
    static JSONObject capture(PhoneApps app,int deviceId,int baud)throws Exception{
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        boolean truncated=false;
        try(SerialLink link=open(app.a,deviceId,baud)){
            long end=SystemClock.elapsedRealtime()+3000;
            while(SystemClock.elapsedRealtime()<end){
                if(!app.a.foreground||app.owner.req!=app.request||app.a.pauseEpoch!=app.captureEpoch||app.a.ui!=app.ui||app.ui.full)throw new IOException("采集已取消");
                Thread.sleep(40);
                byte[] bytes=link.drain();
                int take=Math.min(4096-data.size(),bytes.length);
                data.write(bytes,0,take);
                if(data.size()==4096){truncated=true;break;}
            }
        }
        byte[] bytes=data.toByteArray();
        return new JSONObject().put("baudRate",baud).put("bytes",bytes.length).put("truncated",truncated)
            .put("text",new String(bytes,StandardCharsets.UTF_8)).put("base64",Base64.encodeToString(bytes,Base64.NO_WRAP));
    }
}
