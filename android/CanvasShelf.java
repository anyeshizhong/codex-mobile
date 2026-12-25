package local.suixing.codex;

import android.app.AlertDialog;
import android.content.*;
import android.os.*;
import android.widget.*;
import java.util.*;
import org.json.*;

/** Local app launcher. AppRegistry owns installed code and metadata.
 * All reads and writes share the composer's single I/O queue. */
final class CanvasShelf {
    final WebUi ui;
    final Main a;
    static final String SETTINGS=AppRegistry.SETTINGS;
    static final int SAMPLE=-2, METER=-3;
    boolean visible;
    private int epoch;
    private String current="";
    private JSONObject pending;
    final Handler handler=new Handler(Looper.getMainLooper());
    final Runnable saveLater=this::flush;
    CanvasShelf(WebUi ui){this.ui=ui;a=ui.a;}

    interface Task {Runnable read()throws Exception;}
    void io(Task task){
        int ticket=++epoch;
        Composer.io.execute(()->{
            try{
                Runnable done=task.read();
                a.runOnUiThread(()->{
                    if(!ui.closed&&ticket==epoch&&a.foreground)done.run();
                });
            }catch(Exception ex){
                a.runOnUiThread(()->{if(!ui.closed&&ticket==epoch)a.toast(ex.getClass()==java.io.IOException.class?ex.getMessage():"应用未能读写，请重试");});
            }
        });
    }
    void hide(){visible=false;epoch++;}
    void open(){
        ui.stop();
        io(()->{
            JSONArray items=AppRegistry.list(a);
            return ()->{
                visible=true;ui.fullscreen(true);
                ui.send("shelf","items",items,"runtime",PhoneRuntime.full(a),"home",ui.chat==null);
            };
        });
    }
    void pin(int i,String title,JSONObject state){
        JSONObject row=ui.rows==null?null:ui.rows.optJSONObject(i);
        if(row==null||!"a".equals(row.optString("role")))return;
        WebPolicy.Preview demo=new WebPolicy.Preview(row.optString("text"));
        if(demo.html.isEmpty())return;
        EditText field=new EditText(a);field.setSingleLine();
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(36)});
        field.setText(title);field.selectAll();
        EditText description=new EditText(a);description.setMaxLines(3);
        description.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(120)});
        description.setHint(demo.python.isEmpty()?"用途（可选）":"用途和输入参数（留空仅可打开）");
        LinearLayout fields=a.box(false);a.pad(fields,18,6);
        fields.addView(field);fields.addView(description);
        String source=(demo.python.isEmpty()?"":"```python backend\n"+demo.python+"```\n")+"```html\n"+demo.html+"\n```";
        int rev=ui.rev;
        ui.dialog=new AlertDialog.Builder(a).setTitle("添加到我的应用").setView(fields)
            .setMessage("应用保存在手机。Codex 可查询名称和用途。"+(demo.python.isEmpty()?"":"填写用途后，Codex 可请求调用此 Python 并接收结果。"))
            .setPositiveButton("添加",(d,w)->{
                if(ui.closed||ui.rev!=rev)return;
                String name=field.getText().toString().trim();
                if(name.isEmpty()){a.toast("请输入应用名称");return;}
                String desc=description.getText().toString().trim();
                io(()->{
                    JSONObject book=AppRegistry.index(a);
                    for(Iterator<String> it=book.keys();it.hasNext();){
                        String k=it.next();
                        JSONObject item=book.getJSONObject(k);
                        if(name.equals(item.getString("title"))){
                            return ()->new AlertDialog.Builder(a).setTitle("更新「"+name+"」？")
                                .setMessage("新版本会替换原程序，可以读取原来保存的参数。原对话不受影响。")
                                .setNegativeButton("取消",null)
                                .setPositiveButton("更新",(dlg,b)->{if(!ui.closed&&ui.rev==rev)store(k,item.optInt("version"),name,desc,source,state,i);}).show();
                        }
                    }
                    return ()->store("",0,name,desc,source,state,i);
                });
            }).setNegativeButton("取消",null).show();
    }
    void store(String old,int expected,String name,String desc,String source,JSONObject state,int index){
        io(()->{
            String key=AppRegistry.install(a,old,expected,name,desc,source,state);
            return ()->{
                if(ui.running==index)current=key;
                a.toast(old.isEmpty()?"已添加到我的应用":"应用已更新，保留原有设置");
            };
        });
    }
    void manage(String key,JSONObject entry)throws Exception{
        String title=entry.getString("title");int version=entry.getInt("version");
        EditText field=new EditText(a);field.setMaxLines(3);
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(120)});
        field.setText(entry.optString("description"));field.setHint("用途和输入参数");
        LinearLayout box=a.box(false);a.pad(box,20,12);box.addView(field);
        ui.dialog=new AlertDialog.Builder(a).setTitle(title+"  ·  v"+version)
            .setMessage(entry.getBoolean("python")?"填入用途后，Codex 可以请求调用此应用并读取计算结果。留空仅可打开。":"Codex 可以按名称和用途打开此应用。")
            .setView(box).setNegativeButton("取消",null)
            .setPositiveButton("保存",(d,w)->{
                String desc=field.getText().toString().trim();
                io(()->{AppRegistry.describe(a,key,version,desc);return this::open;});
            }).setNeutralButton("移除",(d,w)->{
                ui.dialog=new AlertDialog.Builder(a).setTitle("移除「"+title+"」？")
                    .setMessage("移除应用和参数，原对话不受影响。").setNegativeButton("保留",null)
                    .setPositiveButton("移除",(dlg,b)->io(()->{
                        AppRegistry.remove(a,key,version);
                        return this::open;
                    })).show();
            }).show();
    }
    void togglePin(String key){
        if(visible&&AppRegistry.id(key))io(()->{AppRegistry.organize(a,key,true);return this::open;});
    }
    void recent(String key){
        Composer.io.execute(()->{
            try{AppRegistry.organize(a,key,false);}catch(Exception ignored){}
        });
    }
    void entry(String key,boolean manage){
        if(!visible||!key.matches("[a-f0-9-]{36}"))return;
        io(()->{
            JSONObject entry=manage?AppRegistry.index(a).getJSONObject(key):AppRegistry.get(a,key,0);
            String title=entry.getString("title");
            WebPolicy.Preview demo=new WebPolicy.Preview(entry.optString("text"));
            JSONObject state=Composer.read(a,SETTINGS).optJSONObject(key);
            return ()->{
                if(!visible)return;
                if(manage){
                    try{manage(key,entry);}catch(Exception e){a.toast("应用信息不可用");}
                }else if(!demo.html.isEmpty()){
                    ui.requestRun(-4,demo,()->{
                        current=key;recent(key);ui.hardware.title=title;
                        ui.send("saved","title",title,"html",demo.html,"python",!demo.python.isEmpty(),
                            "state",state,"session",ui.session);
                    });
                }
            };
        });
    }
    void sample()throws Exception{
        if(!PhoneRuntime.full(a))return;
        WebPolicy.Preview sample=new WebPolicy.Preview("```python backend\n"+ui.resource("swing")+"\n```\n```html\n"+ui.resource("pendulum")+"\n```");
        io(()->{
            JSONObject state=Composer.read(a,SETTINGS).optJSONObject("pendulum");
            return ()->{
                ui.start(SAMPLE,sample);
                current="pendulum";
                ui.send("start","i",SAMPLE,"html",sample.html,"session",ui.session,"state",state);
            };
        });
    }
    static boolean valid(JSONObject data){return data!=null&&data.toString().length()<=4096;}
    void checkpoint(JSONObject data){
        if(current.isEmpty()||!valid(data))return;
        pending=data;
        handler.removeCallbacks(saveLater);handler.postDelayed(saveLater,450);
    }
    void flush(){
        handler.removeCallbacks(saveLater);
        if(current.isEmpty()||pending==null)return;
        String key=current;JSONObject state=pending;pending=null;
        Composer.io.execute(()->{
            try{
                AppRegistry.saveState(a,key,state);
            }catch(Exception ex){a.runOnUiThread(()->{if(!ui.closed)a.toast("画布参数保存失败");});}
        });
    }
    void stop(){
        epoch++;flush();current="";
        DeviceMonitor.shared.release(ui);
    }
    void showRemote(String key,String title,WebPolicy.Preview demo,JSONObject state){
        ui.start(-4,demo);ui.hardware.title=title;
        if(AppRegistry.id(key))recent(key);
        current=key;
        ui.fullscreen(true);
        ui.send("saved","title",title,"html",demo.html,"python",!demo.python.isEmpty(),
            "state",state,"session",ui.session);
    }
    void hardware(String id)throws java.io.IOException{
        boolean serial="serial".equals(id);
        int index=serial?Hardware.SERIAL:Hardware.FILES;
        String title=serial?"串口助手":"外接文件";
        String html=ui.resource(serial?"serial":"external");
        ui.start(index,new WebPolicy.Preview(""));
        ui.hardware.title=title;ui.fullscreen(true);
        ui.send("saved","i",index,"title",title,"html",html,"python",false,"session",ui.session);
    }
    void monitor(){
        ui.stop();ui.running=METER;ui.fullscreen(true);
        ui.send("meter");
        DeviceMonitor.shared.acquire(ui);
    }
}
