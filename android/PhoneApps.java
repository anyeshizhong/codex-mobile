package local.suixing.codex;

import android.app.AlertDialog;
import java.io.IOException;
import java.util.UUID;
import org.json.*;

/** Route only a live phone-originated turn. The peer supplies no code or file paths. */
final class PhoneApps {
    final DeviceActions owner;
    final Main a;
    final JSONObject request;
    final String tid;
    final WebUi ui;
    String op,id,title;
    int version;
    JSONObject data,state;
    WebPolicy.Preview demo;
    boolean builtin;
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
            if(call&&!PhoneRuntime.full(a))throw new IOException("兼容版不支持 Python 计算");
            if(call){
                data=d.getJSONObject("input");
                if(data.toString().getBytes("UTF-8").length>4096)throw new IOException("应用输入过长");
            }
            builtin="pendulum".equals(id)||"meter".equals(id);
            if(builtin&&version!=1)throw new IOException("内置应用版本不匹配");
            if("meter".equals(id)){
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
            if(!call)state=Composer.read(a,AppRegistry.SETTINGS).optJSONObject(id);
            a.runOnUiThread(this::authorize);
        }catch(Exception e){error(e.getClass()==IOException.class?e.getMessage():"应用请求无效");}
    }
    void authorize(){
        if(!here()){error("请回到发起请求的对话");return;}
        if("open".equals(op)&&(ui==null||!ui.ready||ui.full||ui.dialog!=null&&ui.dialog.isShowing())){
            error("请先关闭当前应用或等待页面就绪");return;
        }
        boolean call="call".equals(op);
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
                        if("meter".equals(id))ui.shelf.monitor();
                        else ui.shelf.showRemote(id,title,demo,state);
                        finish("已请求在手机显示「"+title+"」，没有读取页面或传感器数据");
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
        else if(!JobSlot.offer(request,job))error("手机计算繁忙，请稍后重试");
    }
    void finish(String result){
        if(owner.req!=request)return;
        if(!live()){owner.fail("本次请求已结束");return;}
        owner.finish(result,null);
    }
}