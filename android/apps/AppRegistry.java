package local.suixing.codex;

import android.content.Context;
import java.io.IOException;
import java.util.*;
import org.json.*;

/** Encrypted metadata only on the directory path. Publish code before its index. */
final class AppRegistry {
    static final String BOOK="canvas-book", SETTINGS="canvas-settings";
    static final int LIMIT=100;
    static boolean id(String key){
        try{return UUID.fromString(key).toString().equals(key);}
        catch(Exception bad){return false;}
    }
    static String filename(String key,int version)throws IOException{
        if(!id(key)||version<1)throw new IOException("应用标识无效");
        return "app-"+key+"-"+version;
    }
    private static void commit(Context c,JSONObject items)throws Exception{
        Composer.write(c,BOOK,new JSONObject().put("schema",10).put("items",items));
    }
    static synchronized JSONObject index(Context c)throws Exception{
        JSONObject old=Composer.read(c,BOOK);
        if(old.has("schema")){
            if(old.getInt("schema")!=10)throw new IOException("应用目录版本不兼容");
            return old.getJSONObject("items");
        }
        JSONObject items=new JSONObject();
        for(Iterator<String> it=old.keys();it.hasNext();){
            String key=it.next();
            JSONObject v=old.getJSONObject(key);
            String file=filename(key,1),text=v.getString("text");
            Composer.write(c,file,new JSONObject().put("text",text));
            if(!text.equals(Composer.read(c,file).getString("text")))throw new IOException("旧应用迁移未完成");
            items.put(key,meta(v.getString("title"),"",v.getBoolean("python"),1));
        }
        if(items.length()!=0)commit(c,items);
        return items;
    }
    static JSONObject meta(String title,String description,boolean python,int version)throws Exception{
        return new JSONObject().put("title",title).put("description",description)
            .put("python",python).put("version",version);
    }
    static synchronized JSONObject get(Context c,String key,int version)throws Exception{
        JSONObject v=index(c).optJSONObject(key);
        if(v==null)throw new IOException("应用已移除，请重新查询");
        int current=v.getInt("version");
        if(version!=0&&current!=version)throw new IOException("应用已更新，请重新查询版本");
        return v.put("text",Composer.read(c,filename(key,current)).getString("text"));
    }
    static synchronized String install(Context c,String old,int expected,String name,String desc,String source,JSONObject state)throws Exception{
        JSONObject items=index(c);
        if(old.isEmpty()&&items.length()>=LIMIT)throw new IOException("最多安装 100 个应用");
        for(Iterator<String> it=items.keys();it.hasNext();){
            String k=it.next();
            if(!k.equals(old)&&name.equals(items.getJSONObject(k).getString("title")))throw new IOException("同名应用已存在");
        }
        String key=old.isEmpty()?UUID.randomUUID().toString():old;
        if(!old.isEmpty()&&(!items.has(old)||items.getJSONObject(old).getInt("version")!=expected))
            throw new IOException("应用已更改，请重新确认");
        WebPolicy.Preview demo=new WebPolicy.Preview(source);
        if(demo.html.isEmpty())throw new IOException("应用缺少可用页面");
        int version=expected+1;
        JSONObject entry=meta(name,desc,!demo.python.isEmpty(),version);
        if(expected>0){
            JSONObject previous=items.getJSONObject(key);
            entry.put("pinned",previous.optBoolean("pinned")).put("recent",previous.optLong("recent"));
        }
        String path=filename(key,version);
        Composer.write(c,path,new JSONObject().put("text",source));
        if(!source.equals(Composer.read(c,path).getString("text")))throw new IOException("应用保存失败");
        if(old.isEmpty()&&CanvasShelf.valid(state))saveState(c,key,state);
        items.put(key,entry);
        commit(c,items);
        if(expected>0)c.deleteFile(filename(key,expected));
        return key;
    }
    static synchronized void organize(Context c,String key,boolean toggle)throws Exception{
        JSONObject items=index(c),item=items.getJSONObject(key);
        if(toggle)item.put("pinned",!item.optBoolean("pinned"));
        else item.put("recent",System.currentTimeMillis());
        commit(c,items);
    }
    static synchronized void describe(Context c,String key,int version,String desc)throws Exception{
        JSONObject items=index(c);
        JSONObject item=items.optJSONObject(key);
        if(item==null||item.getInt("version")!=version)throw new IOException("应用版本已变化");
        item.put("description",desc);commit(c,items);
    }
    static synchronized void remove(Context c,String key,int version)throws Exception{
        JSONObject items=index(c);
        if(!items.has(key)||items.getJSONObject(key).getInt("version")!=version)
            throw new IOException("应用已更改，请重新打开列表");
        String file=filename(key,version);
        items.remove(key);commit(c,items);c.deleteFile(file);
        saveState(c,key,null);
    }
    static synchronized void saveState(Context c,String key,JSONObject state)throws Exception{
        JSONObject settings=Composer.read(c,SETTINGS);
        settings.put(key,state);Composer.write(c,SETTINGS,settings);
    }
    static synchronized JSONArray list(Context c)throws Exception{
        JSONObject items=index(c);
        JSONArray result=new JSONArray();
        for(Iterator<String> it=items.keys();it.hasNext();){
            String key=it.next();
            result.put(items.getJSONObject(key).put("key",key));
        }
        return result;
    }
    static JSONArray capabilities(Context c,boolean runtime)throws Exception{
        JSONArray apps=list(c);
        if(runtime)apps.put(meta("单摆实验","input: {cm: 20..160}, returns seconds",true,1).put("key","pendulum"));
        apps.put(meta("设备实况","手机前台显示倾斜和 USB 列表，不返回传感器数据",false,1).put("key","meter"));
        for(int i=0;i<apps.length();i++){
            JSONObject item=apps.getJSONObject(i);
            if(!runtime&&item.getBoolean("python")){apps.remove(i--);continue;}
            item.remove("pinned");item.remove("recent");
            item.put("id",item.remove("key"));
            boolean callable=runtime&&item.getBoolean("python")&&(!item.optString("description").isEmpty());
            item.remove("python");
            item.put("actions",callable?"open,call":"open");
        }
        apps.put(meta("外接文件","SD 卡或 U 盘，input: {op: list 或 read, path: 相对路径}，根目录用空字符串",false,1)
            .put("id","external").put("actions","open,call"));
        apps.put(meta("串口助手","CH340，默认采集 3 秒，input: {baudRate:115200}；op=exchange 加 text 发送一行并接收；espBoot 只监听 8 秒，espSync 下载握手，espIdentify 握手后读芯片魔数；espSync、espIdentify、espCheck 可加 mode=manual 不主动复位，默认 auto。经典 ESP32 应用包 espCheck 预检或 espFlash 烧录，提供 name、size、sha256，必须单次确认。预检须 preflightPassed=true 且无 error",false,1)
            .put("id","serial").put("actions","open,call"));
        return apps;
    }
}
