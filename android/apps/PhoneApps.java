package local.suixing.codex;

import android.app.AlertDialog;
import java.io.IOException;
import java.util.UUID;
import org.json.*;

/** Route only a live phone-originated turn. Only relative paths below the selected SAF tree are accepted. */
final class PhoneApps {
    final DeviceActions owner;
    final Main a;
    final JSONObject request;
    final String tid;
    final WebUi ui;
    String op,id,title,serialOp="";
    int version;
    JSONObject data,state;
    WebPolicy.Preview demo;
    boolean builtin,hardware;
    int deviceId,captureEpoch;
    byte[] firmware;
    String tree="",folderHint="";
    boolean needsFolder;
    PhoneApps(DeviceActions owner,JSONObject request,String tid){
        this.owner=owner;this.request=request;this.tid=tid;
        a=owner.a;ui=a.ui;
    }
    static void dispatch(DeviceActions owner,JSONObject request,String tid){
        PhoneApps job=new PhoneApps(owner,request,tid);
        Composer.io.execute(job::prepare);
    }
    boolean live(){
        return !a.isDestroyed()&&owner.valid(request,tid);
    }
    boolean here(){
        return live()&&a.foreground&&a.composer.here()&&tid.equals(a.opened)&&a.ui==ui;
    }
    void error(String message){
        a.runOnUiThread(()->{if(owner.req==request)owner.fail(message);});
    }
    void prepare(){
        try{
            JSONObject pending=Outbox.pending(a,tid);
            if(!live()||pending.optInt("phoneTools")!=4||pending.optInt("appApi")!=1)
                throw new IOException("本轮不支持应用调用");
            JSONObject d=new JSONObject(request.getString("details"));
            op=d.getString("op");
            if(op.equals("list")&&d.length()==1){
                if(!PhoneChecks.enabled(a))throw new IOException("自动检查已关闭，未共享应用列表");
                String items=AppRegistry.capabilities(a,PhoneRuntime.full(a)).toString();
                a.runOnUiThread(()->{
                    if(here()&&PhoneChecks.enabled(a))finish(items);
                    else error("请在原对话中查询应用");
                });
                return;
            }
            boolean call="call".equals(op);
            if((!call&&!"open".equals(op))||d.length()!=(call?4:3))throw new IOException("应用参数错误");
            id=d.getString("id");version=d.getInt("version");
            if(version<1||version>1000000)throw new IOException("应用版本无效");
            hardware="external".equals(id)||"serial".equals(id);
            if(call&&!hardware&&!PhoneRuntime.full(a))throw new IOException("兼容版不支持 Python 计算");
            if(call){
                data=d.getJSONObject("input");
                if(data.toString().getBytes("UTF-8").length>4096)throw new IOException("应用输入过长");
            }
            builtin=hardware||"pendulum".equals(id)||"meter".equals(id);
            if(builtin&&version!=1)throw new IOException("内置应用版本不匹配");
            if(hardware){
                boolean serial="serial".equals(id);
                title=serial?"串口助手":"外接文件";
                if(call&&serial){
                    serialOp=SerialLink.operation(data);
                }else if(call){
                    if(data.length()!=(data.has("path")?2:1)||(data.has("path")&&!(data.get("path") instanceof String)))
                        throw new IOException("目录参数错误");
                    String action=data.getString("op");
                    if(!"list".equals(action)&&!"read".equals(action))throw new IOException("只支持列目录和读取文件");
                    ExternalFiles.parts(data.optString("path"));
                    tree=ExternalFiles.tree(a);
                    Drives drives=new Drives(a);
                    String state=drives.status(a,false).getString("state");
                    needsFolder=!"ready".equals(state);
                    if(drives.mounted.size()==1)folderHint="已识别 "+Drives.label(a,drives.mounted.get(0));
                    else if(drives.mounted.size()>1)folderHint="请从侧栏选择目标存储设备";
                    else if(drives.unsupported)folderHint="系统无法挂载存储卷，请检查卡的格式";
                    else if(drives.reader)folderHint="已识别读卡器，请确认系统已挂载存储卡";
                    else folderHint="请插入读卡器，在系统侧栏查找 SD 卡或 USB 存储";
                }
            }else if("meter".equals(id)){
                if(call)throw new IOException("设备实况只支持在手机上显示");
                title="设备实况";
            }else if("pendulum".equals(id)){
                if(ui==null)throw new IOException("请打开手机对话");
                if(call&&(data.length()!=1||!(data.opt("cm") instanceof Number)
                    ||!(data.getDouble("cm")>=20&&data.getDouble("cm")<=160)))
                    throw new IOException("请提供 20 到 160 之间的摆长 cm");
                title="单摆实验";
                demo=new WebPolicy.Preview("```python backend\n"+ui.resource("swing")+"\n```\n```html\n"+ui.resource("pendulum")+"\n```");
            }else{
                JSONObject entry=AppRegistry.get(a,id,version);
                title=entry.getString("title");
                demo=new WebPolicy.Preview(entry.getString("text"));
                if(demo.html.isEmpty())throw new IOException("应用文件不完整");
                if(call&&(demo.python.isEmpty()||entry.optString("description").isEmpty()))
                    throw new IOException("此应用仅支持打开");
                if(!demo.python.isEmpty()&&!PhoneRun.valid(new JSONObject().put("language","python")
                    .put("code",demo.python.replace("\r\n","\n"))))throw new IOException("应用代码格式无效");
            }
            if(demo!=null&&!demo.python.isEmpty()&&!PhoneRuntime.full(a))throw new IOException("此应用需要完整版");
            if(!call&&!hardware)state=Composer.read(a,AppRegistry.SETTINGS).optJSONObject(id);
            a.runOnUiThread(this::authorize);
        }catch(Exception e){error(e.getClass()==IOException.class?e.getMessage():"应用请求无效");}
    }
    void pickForChat(){
        if(!here()||ui.full){error("当前请求已失效");return;}
        ui.hardware.choose("",reason->{
            if(reason!=null){error(reason);return;}
            tree=ExternalFiles.tree(a);
            needsFolder=false;
            resumeRead(60);
        });
    }
    void resumeRead(int attempts){
        if(owner.req!=request)return;
        if(a.isDestroyed()||a.ui!=ui||!a.foreground||!tid.equals(a.opened)||ui.full){
            error("目录已保存，对话已切换，未读取数据");return;
        }
        if(here()){authorize();return;}
        if(attempts==0||request.optDouble("until")*1000<=System.currentTimeMillis()){
            error("目录已保存，请在恢复连接后重新提问");return;
        }
        ui.hardware.handler.postDelayed(()->resumeRead(attempts-1),250);
    }
    void authorize(){
        if(!here()){error("请回到发起请求的对话");return;}
        if("open".equals(op)&&(ui==null||!ui.ready||ui.full||ui.dialog!=null&&ui.dialog.isShowing())){
            error("请先关闭当前应用或等待页面就绪");return;
        }
        boolean call="call".equals(op);
        if(hardware&&call){
            if(ui==null||ui.full||!ui.ready){error("请在原对话中关闭工具后再读取");return;}
            boolean serial="serial".equals(id);
            if(!serial&&needsFolder){
                owner.consent=new AlertDialog.Builder(a).setTitle("选择要查看的文件夹")
                    .setMessage(folderHint+"\n请选择存放目标文件的子目录。随行按存储卷记住只读授权，同一卷只保留最近选择的目录。回传前会再询问你。")
                    .setNegativeButton("取消",(d,w)->error("已取消选择")).setOnCancelListener(d->error("已取消选择"))
                    .setPositiveButton("选择文件夹",(d,w)->pickForChat()).show();
                owner.consent.getButton(-1).setFilterTouchesWhenObscured(true);
                return;
            }
            String question=serial?"读取 CH340 最多 3 秒、4096 字节。打开串口可能使开发板重启。":
                ("list".equals(data.optString("op"))?"列出已授权目录的文件名和大小。":"读取已授权文件前 8 KiB 的文本。");
            boolean write="espFlash".equals(serialOp),probe="espCheck".equals(serialOp);
            boolean manual="manual".equals(data.optString("mode"));
            String entry=manual?"先按住 BOOT，点按 EN 后松开 BOOT，再确认。不会主动复位。":"将切换 DTR/RTS 自动复位。";
            if(write||probe){
                try{deviceId=SerialLink.find(a).getDeviceId();}
                catch(Exception e){error(Hardware.message(e));return;}
                title=write?"ESP32 烧录":"ESP32 预检";
                question="经典 ESP32 · CH340 #"+deviceId+" · 115200\n"
                    +(write?"将擦除并重写 0x10000 处的应用，断电或切换页面可能导致无法启动。请保持前台，勿拔线。完成后回传启动日志。":entry+"核对芯片和分区表，不擦写。")
                    +"\n从配对电脑接收 "+data.optString("name")+"\n应用 "+data.optInt("size")+" 字节，包 SHA-256\n"+data.optString("sha256");
            }
            if("espBoot".equals(serialOp))question="只监听 115200 8N1，不发送数据。看到「监听已开始」后 8 秒内按一次 EN。测试下载模式时，先按住 BOOT 再点按 EN，最后松开 BOOT。";
            if("espSync".equals(serialOp)||"espIdentify".equals(serialOp))
                question="仅限 ESP32。"+entry+"发送 ROM 同步请求"+("espIdentify".equals(serialOp)?"并读取芯片魔数":"")+"，不擦写。";
            if(serialOp.startsWith("esp"))question+="\n打开串口可能引起复位。原始诊断数据会保存到 CodexWork（最多 128 KiB），回传前 8 KiB 和分析结果。";
            if("exchange".equals(serialOp))question="将向 CH340 发送下方 text 中的一条命令并采集 3 秒响应。可能触发设备动作或复位，请核对命令。";
            if(!serial)question+="\n所选目录："+Drives.location(tree);
            AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle(write?"确认覆盖 ESP32 应用？":"允许「"+title+"」回传数据？");
            if(!serial)dialog.setNeutralButton("换目录",(d,w)->pickForChat());
            owner.consent=dialog
                .setMessage(question+"\n结果会发给当前模型。"+(write||probe?"":"\n"+data))
                .setNegativeButton("拒绝",(d,w)->error("已拒绝操作")).setOnCancelListener(d->error("已取消操作"))
                .setPositiveButton(write?"确认烧录一次":probe?"仅预检":"espBoot".equals(serialOp)?"开始监听":serialOp.startsWith("esp")?"仅握手诊断":"exchange".equals(serialOp)?"发送一次":"仅读取一次",(d,w)->{
                    if(!here()||ui.full){error("当前请求已失效");return;}
                    if(!serial){captureEpoch=a.pauseEpoch;execute();return;}
                    try{
                        android.hardware.usb.UsbDevice device=SerialLink.find(a);
                        if((write||probe)&&deviceId!=device.getDeviceId()){error("设备已更换");return;}
                        deviceId=device.getDeviceId();
                        ui.hardware.permission(device,ok->{
                            if(!ok){error("未授权 CH340");return;}
                            captureEpoch=a.pauseEpoch;
                            if(write||probe){
                                if(!here()||ui.full){error("请求已失效");return;}
                                try{a.exchange.fetch(this);}catch(Exception e){error(e.getMessage());}
                            }else execute();
                        });
                    }catch(Exception e){error(Hardware.message(e));}
                }).show();
            owner.consent.getButton(-1).setFilterTouchesWhenObscured(true);
            return;
        }
        if((builtin&&(!call||PhoneChecks.enabled(a)))||(!builtin&&demo.python.isEmpty())||ChatAccess.phone(tid)){
            execute();return;
        }
        String info=call?"将输入交给手机应用计算，结果会返回当前模型。\n"+data:
            "此应用可在交互时重复运行，关闭后结束。";
        if(!builtin)info+="\n代码拥有随行的文件和网络权限。仅运行可信应用。\n\n"+demo.python;
        owner.consent=new AlertDialog.Builder(a).setTitle((call?"调用":"打开")+"「"+title+"」？")
            .setMessage(info).setNegativeButton("拒绝",(d,w)->error("用户拒绝调用应用"))
            .setOnCancelListener(d->error("用户取消操作"))
            .setPositiveButton("仅本次允许",(d,w)->execute()).show();
        owner.consent.getButton(-1).setFilterTouchesWhenObscured(true);
    }
    void execute(){
        if(!here()){error("当前请求已失效");return;}
        Runnable job=()->{
            try{
                if(!builtin){
                    JSONObject entry=AppRegistry.get(a,id,version);
                    if("call".equals(op)&&entry.optString("description").isEmpty())throw new IOException("应用已关闭调用");
                }
                String rid=request.getString("rid");
                synchronized(Composer.class){
                    JSONObject q=Outbox.pending(a,tid);
                    if(!live()||!UUID.fromString(rid).toString().equals(rid))throw new IOException("请求已过期");
                    if(q.has("app-"+rid))throw new IOException("请求已经处理，未重复执行");
                    Composer.write(a,Outbox.key(tid),q.put("app-"+rid,true));
                }
                if("open".equals(op)){
                    a.runOnUiThread(()->{
                        if(!here()||ui.full){error("手机当前页面已切换");return;}
                        if(hardware){
                            try{ui.shelf.hardware(id);}catch(IOException e){error("工具加载失败");return;}
                        }else if("meter".equals(id))ui.shelf.monitor();
                        else ui.shelf.showRemote(id,title,demo,state);
                        finish("已请求在手机显示「"+title+"」，没有读取页面或传感器数据");
                    });
                    return;
                }
                if(hardware){
                    if(!here()||ui.full||a.pauseEpoch!=captureEpoch)throw new IOException("页面已切换，请重新确认");
                    JSONObject result="serial".equals(id)?SerialLink.capture(this,deviceId,SerialLink.baud(data)):
                        ExternalFiles.query(a,tree,data.getString("op"),data.optString("path"));
                    a.runOnUiThread(()->{
                        if(here()&&!ui.full&&a.pauseEpoch==captureEpoch)finish(result.toString());
                        else error("页面已切换，未发送结果");
                    });
                    return;
                }
                PhoneRuntime.Output result=PhoneRuntime.run(a,"python",WebPolicy.calculation(demo.python,data.toString()),this::live,true);
                if(result.status!=0||result.text.getBytes("UTF-8").length>16384)
                    throw new IOException("应用计算失败、超时或输出过长");
                String response=result.text;
                if(builtin)response=new JSONObject().put("seconds",new JSONObject(response).getDouble("seconds")).toString();
                String value=response;
                a.runOnUiThread(()->finish(value));
            }catch(Exception e){error(e.getClass()==IOException.class?e.getMessage():"应用运行失败");}
        };
        if("open".equals(op))Composer.io.execute(job);
        else if("espFlash".equals(serialOp)){
            android.view.View screen=a.getWindow().getDecorView();
            boolean previous=screen.getKeepScreenOn();
            screen.setKeepScreenOn(true);
            Hardware.FILE_IO.execute(()->{
                try{job.run();}
                finally{a.runOnUiThread(()->screen.setKeepScreenOn(previous));}
            });
        }
        else if(hardware)Hardware.FILE_IO.execute(job);
        else if(!JobSlot.offer(request,job))error("手机计算繁忙，请稍后重试");
    }
    void finish(String result){
        if(owner.req!=request)return;
        if(!live()){owner.fail("本次请求已结束");return;}
        owner.finish(result,null);
    }
}
