package local.suixing.codex;

import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** One confirmed operation. Local diagnostics cannot supply a firmware package. */
final class EspSession implements EspProbe.Port,EspFlash.Wire {
    interface Guard {void check()throws IOException;}
    final Main a;
    final Guard guard;
    final PhoneApps app;
    final String op;
    final EspProbe probe;
    final JSONObject result=new JSONObject();
    SerialLink link;
    EspFlash task;
    Integer magic;

    private EspSession(Main a,Guard guard,PhoneApps app,String op,String mode){
        this.a=a;this.guard=guard;this.app=app;this.op=op;
        probe=new EspProbe("espBoot".equals(op)?"listen":mode);
    }
    static JSONObject chat(PhoneApps app,int deviceId)throws Exception{
        return new EspSession(app.a,()->SerialLink.check(app),app,app.serialOp,
            app.data.optString("mode","auto")).run(deviceId);
    }
    static JSONObject local(Main a,Guard guard,int deviceId,String mode)throws Exception{
        if(!Arrays.asList("listen","manual","auto").contains(mode))throw new IOException("诊断模式无效");
        return new EspSession(a,guard,null,mode.equals("listen")?"espBoot":"espIdentify",mode).run(deviceId);
    }
    public long now(){return SystemClock.elapsedRealtime();}
    public void check()throws IOException{guard.check();}
    public void line(boolean dtr,boolean asserted)throws IOException{
        if(dtr)link.port.setDTR(asserted);else link.port.setRTS(asserted);
    }
    public void sendSync()throws Exception{check();link.port.write(EspSync.request(),500);}
    public byte[] receive(int waitMs)throws Exception{
        try{return link.receive(waitMs);}
        catch(IOException e){probe.error=Hardware.message(e);throw e;}
    }
    public byte[] receive()throws Exception{check();return receive(50);}
    public void send(byte[] packet)throws Exception{
        check();
        try{link.port.write(packet,2000);}
        catch(IOException e){probe.error=Hardware.message(e);throw e;}
    }
    public void beforeErase()throws Exception{
        check();
        if(app==null||!"espFlash".equals(op)||!app.here())throw new IOException("未授权或原会话已失效");
        if(app.request.optDouble("until")*1000-System.currentTimeMillis()<140000)
            throw new IOException("剩余时间不足，请重新发起");
    }
    public void progress(int percent){
        a.runOnUiThread(()->{if(app.here())a.toast("ESP32 写入 "+percent+"% · 请勿拔线");});
    }
    private JSONObject run(int deviceId)throws Exception{
        boolean write=op.equals("espFlash"),preflight=op.equals("espCheck");
        if(write||preflight){
            task=new EspFlash(this,app.firmware);
            result.put("packageSha256",app.data.getString("sha256")).put("bytes",task.image.length)
                .put("address","0x10000").put("preflightPassed",false);
            if(write&&app.request.optDouble("until")*1000-System.currentTimeMillis()<145000)
                throw new IOException("剩余时间不足，未烧录，请重新发起");
        }
        check();
        result.put("op",op).put("deviceId",deviceId).put("usb","1A86:7523").put("opened",false)
            .put("baudRate",115200).put("format","8N1").put("mode",probe.mode);
        try(SerialLink opened=SerialLink.open(a,deviceId,115200)){
            link=opened;
            result.put("opened",true).put("permission",true);
            if(op.equals("espBoot"))a.runOnUiThread(()->a.toast("监听已开始 · 请在 8 秒内按 EN"));
            probe.run(this);
            check();
            if(probe.parser.replies==0){
                if(!op.equals("espBoot"))result.put("error","没有有效 SYNC 响应").put("failedAt","sync");
            }else if(op.equals("espIdentify")){
                probe.stage="identify";
                magic=EspFlash.identify(this);
                if(magic!=0xf01d83)result.put("error","芯片魔数不匹配").put("failedAt","identify");
            }else if(task!=null){
                if(!app.here())throw new IOException("原会话已失效");
                task.run(preflight);
                if(write||probe.mode.equals("auto")){
                    check();
                    probe.stage="reset";
                    // This is a separate, post-verification reset. Clear before releasing EN.
                    line(true,false);line(false,true);
                    try{Thread.sleep(120);link.drain();}finally{line(false,false);}
                    result.put("resetRequested",true);
                    if(write)monitor();
                }
            }
        }catch(Exception e){
            String stage=probe.stage;
            if(!stage.equals("done")&&!stage.equals("identify")&&!stage.equals("reset")&&!stage.equals("monitor")){
                if(link!=null)probe.record(link.pending());
                probe.error=Hardware.message(e);
            }else if(stage.equals("done")&&task!=null)stage=task.stage;
            else if(stage.equals("reset"))probe.error=Hardware.message(e);
            result.put("failedAt",stage).put("error",Hardware.message(e));
            if(stage.equals("monitor"))result.put("bootLogError","启动日志采集中断");
        }
        check();
        if(task!=null){
            magic=task.magic;
            result.put("partitionMatched",task.partitionMatched)
                .put("preflightPassed",task.partitionMatched&&!result.has("error"));
        }
        if(magic!=null)result.put("chipMagic",String.format(Locale.US,"0x%08x",magic))
            .put("chip",magic==0xf01d83?"ESP32":"UNKNOWN");
        result.put("eraseAttempted",task!=null&&task.started).put("flashWritten",task!=null&&task.written)
            .put("verified",task!=null&&task.verified);
        if(write)result.put("applicationRunning","unknown").put("doNotRetry",true);
        return report();
    }
    private void monitor()throws Exception{
        probe.stage="monitor";
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        long end=now()+3000;
        try{
            while(now()<end&&data.size()<4096){
                byte[] b=receive();
                data.write(b,0,Math.min(4096-data.size(),b.length));
            }
        }finally{
            byte[] b=data.toByteArray();
            result.put("bootLog",new String(b,StandardCharsets.UTF_8)).put("truncated",b.length==4096)
                .put("bootModeAfterWrite",EspProbe.bootMode(new String(b,StandardCharsets.ISO_8859_1)));
        }
    }
    private JSONObject report()throws Exception{
        String text=probe.bootText();
        byte[] raw=probe.raw.toByteArray();
        int resets=EspProbe.resets(text);
        result.put("diagnosis",probe.diagnosis()).put("bootMode",EspProbe.bootMode(text))
            .put("resetCount",resets).put("suspectedResetLoop",resets>=2)
            .put("brownout",text.toLowerCase(Locale.ROOT).contains("brownout"))
            .put("received",probe.received).put("bootOffset",probe.bootOffset).put("syncOffset",probe.syncOffset)
            .put("firstRxMs",probe.firstRxMs).put("firstBootRxMs",probe.firstBootRxMs).put("firstReplyMs",probe.firstReplyMs)
            .put("attempts",probe.attempts).put("syncTxBytes",46*probe.attempts)
            .put("sync",probe.parser.replies>0).put("syncReplies",probe.parser.replies)
            .put("invalidFrames",probe.parser.invalid).put("partialFrame",probe.parser.partial())
            .put("events",new JSONArray(probe.events))
            .put("preview",text.substring(0,Math.min(text.length(),1024)).replaceAll("[^\\x20-\\x7e\\n\\r\\t]","."));
        if(probe.parser.lastError>=0)result.put("romError",probe.parser.lastError);
        if(!probe.error.isEmpty())result.put("serialError",probe.error);
        result.put("rawBase64",Base64.getEncoder().encodeToString(raw)).put("rawTruncated",probe.received>raw.length);
        // Keep full trace locally. Bound the chat receipt even with a noisy UART.
        try{
            if(!DeviceActions.storage(a))throw new IOException("工作区未授权");
            File root=PhoneRuntime.project(a);
            Files.createDirectories(root.toPath());
            File file=Workspace.resolve(root,"esp-"+UUID.randomUUID()+".json");
            Files.write(file.toPath(),result.toString().getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE_NEW);
            result.put("traceFile",file.getName());
        }catch(Exception e){result.put("traceError","工作区未保存 · "+Hardware.message(e));}
        if(raw.length>8192)result.put("rawBase64",Base64.getEncoder().encodeToString(Arrays.copyOf(raw,8192)))
            .put("rawTruncated",true);
        return result;
    }
}
