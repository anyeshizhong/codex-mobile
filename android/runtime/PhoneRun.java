package local.suixing.codex;

import org.json.*;
import java.io.IOException;
import java.util.UUID;

final class PhoneRun {
    static boolean valid(JSONObject data){
        if(data.length()!=2||!(data.opt("language") instanceof String)||!(data.opt("code") instanceof String))return false;
        String lang=data.optString("language"),code=data.optString("code");
        if(!lang.equals("sh")&&!lang.equals("python"))return false;
        if(code.trim().isEmpty()||code.length()>8000)return false;
        for(int i=0;i<code.length();i++){
            char c=code.charAt(i);
            if((Character.isISOControl(c)&&c!='\n'&&c!='\t')||Character.getType(c)==Character.FORMAT)return false;
        }
        return true;
    }
    static void start(DeviceActions owner,JSONObject request,String tid,JSONObject data){
        Main a=owner.a;
        if(!owner.valid(request,tid)||!tid.equals(a.opened)||!a.composer.here()){if(owner.req==request)owner.fail("请求已失效");return;}
        String rid=request.optString("rid"),mid=request.optString("mid");
        String lang=data.optString("language"),name=lang.equals("python")?"Python":"Shell";
        a.composer.note.setText("正在手机上运行 "+name+"…");
        if(!JobSlot.offer(request,()->{
            try{
                synchronized(Composer.class){
                    JSONObject q=Outbox.pending(a,tid);
                    if(!owner.valid(request,tid)||!UUID.fromString(rid).toString().equals(rid)||q.optInt("phoneTools")!=4)
                        throw new IOException("运行请求已失效");
                    if(q.has("run-"+rid))throw new IOException("此操作已开始过，未重复运行，请核对结果");
                    Composer.write(a,Outbox.key(tid),q.put("run-"+rid,true));
                }
                PhoneRuntime.Output result=PhoneRuntime.run(a,lang,data.getString("code"),()->owner.valid(request,tid));
                String line=name+(result.status==0?" · 运行完成":result.status==124?" · 超时或中止":" · 运行失败");
                String body=line+"，退出状态 "+result.status+"\n"+(result.text.isEmpty()?"无输出":result.text);
                String summary;
                synchronized(Composer.class){
                    JSONObject q=Outbox.pending(a,tid);
                    if(!mid.equals(q.optString("id")))throw new IOException("任务已停止");
                    String old=PhoneChecks.summary(q);
                    String log=old.isEmpty()?line:old+"\n"+line;
                    while(log.split("\n").length>6)log=log.substring(log.indexOf('\n')+1);
                    summary=log;
                    Composer.write(a,Outbox.key(tid),q.put("checkSummary",log));
                }
                a.runOnUiThread(()->{
                    if(owner.req!=request)return;
                    if(tid.equals(a.opened)&&a.composer.here())a.showChecks(summary);
                    owner.finish(body,null);
                });
            }catch(Exception e){
                a.runOnUiThread(()->{
                    if(owner.req==request)owner.fail(e.getClass()==IOException.class?e.getMessage():"手机运行中断，请先核对结果");
                });
            }
        }))owner.fail("手机计算繁忙，请稍后重试");
    }
}
