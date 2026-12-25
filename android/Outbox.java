package local.suixing.codex;
import android.content.*;
import java.io.File;
import java.util.*;
import org.json.*;

/** One encrypted pending item per conversation. Reconnect transmits IDs only. */
final class Outbox {
    static String key(String tid){return "sending-"+UUID.fromString(tid);}
    static boolean fresh(String tid){return tid.startsWith("00000000-0000-0000-");}
    static String newId(){return "00000000-0000-0000-"+UUID.randomUUID().toString().substring(19);}
    static JSONObject pending(Context c,String tid)throws Exception{return Composer.read(c,key(tid));}
    static void migrate(Context c){
        try{
            JSONObject old=Composer.read(c,"pending");
            if(!old.has("id"))return;
            String tid=old.getString("thread");
            if(!pending(c,tid).has("id"))Composer.write(c,key(tid),old);
            Composer.write(c,"pending",null);
        }catch(Exception ignored){}
    }
    static JSONObject scan(Context c,String file){
        // A single unreadable draft must never block sign-in or other conversations.
        try{return Composer.read(c,file);}
        catch(Exception e){
            android.util.Log.w("Suixing","Skipped unreadable local item: "+e.getClass().getSimpleName());
            return new JSONObject();
        }
    }
    static JSONArray probes(Context c)throws Exception{
        JSONArray out=new JSONArray();
        for(String file:c.fileList())if(file.startsWith("sending-")&&!file.endsWith(".part")){
            JSONObject q=scan(c,file);
            if(q.has("id"))out.put(new JSONObject().put("id",q.getString("id")).put("thread",q.getString("thread"))
                .put("kind",q.getString("kind")).put("appApi",q.optInt("appApi",0)).put("phoneTools",q.optInt("phoneTools",2)));
        }
        return out;
    }
    static void clearDevice(Context c,String mid)throws Exception{
        if(mid.equals(Composer.read(c,"deviceReply").optString("mid")))Composer.write(c,"deviceReply",null);
    }
    static void fail(Context c,JSONObject q,String reason)throws Exception{
        String tid=q.getString("thread");
        q.put("error",reason);q.remove("audio");
        Composer.write(c,Composer.draft(tid),q);
        Composer.write(c,key(tid),null);
        clearDevice(c,q.getString("id"));
    }
    static boolean reply(Context a,Store store,JSONObject answer)throws Exception{
        synchronized(Composer.class){
            String tid=answer.getString("thread"),state=answer.getString("state");
            JSONObject q=pending(a,tid);
            if(!answer.getString("id").equals(q.optString("id")))return false;
            if(state.equals("done")){
                if(q.has("captures")||!q.optString("image").isEmpty()){
                    try{
                        store.savePhotos(q,answer.getString("canonical"),answer.getString("turn"));
                    }catch(Exception error){
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(()->
                            android.widget.Toast.makeText(a,"消息已送达，照片未能保存到本机记录",android.widget.Toast.LENGTH_LONG).show());
                    }
                }
                if(fresh(tid)&&answer.has("canonical"))ChatAccess.migrate(tid,answer.getString("canonical"));
                if(!PhoneChecks.summary(q).isEmpty()&&answer.has("turn")&&answer.has("canonical")){
                    try{store.saveCheck(answer.getString("canonical"),answer.getString("turn"),PhoneChecks.summary(q));}
                    catch(Exception e){android.util.Log.w("Suixing","Could not save check summary");}
                }
                if("voice".equals(q.optString("kind"))){
                    String old=q.optString("text");
                    q.put("text",old+(old.isEmpty()?"":"\n")+answer.getString("text"));
                    q.remove("audio");q.remove("error");Composer.write(a,Composer.draft(tid),q);
                }else Composer.write(a,Composer.draft(tid),null);
                Composer.write(a,key(tid),null);clearDevice(a,q.getString("id"));
            }else if(state.equals("error")){
                fail(a,q,answer.optString("info","未发送"));
            }else if(!q.optString("status").equals(answer.optString("info"))||!q.optBoolean("ack")
                     ||q.optBoolean("steerable")!=answer.optBoolean("steerable")
                     ||!state.equals(q.optString("stage"))||q.optBoolean("shared")!=answer.optBoolean("shared")){
                q.put("status",answer.optString("info")).put("ack",true);
                q.put("stage",state).put("shared",answer.optBoolean("shared")).put("steerable",answer.optBoolean("steerable"));
                if(answer.has("canonical"))q.put("canonical",answer.optString("canonical"));
                Composer.write(a,key(tid),q);
            }
            return true;
        }
    }
    static List<JSONObject> merge(Context c,List<JSONObject> rows)throws Exception{
        Map<String,JSONObject> unique=new LinkedHashMap<>();
        for(JSONObject row:rows)unique.put(row.getString("id"),new JSONObject(row.toString()));
        Set<String> seen=new HashSet<>();
        List<JSONObject> local=new ArrayList<>();
        for(String prefix:new String[]{"sending-","draft-"}){
            for(String file:c.fileList()){
                if(!file.startsWith(prefix)||file.endsWith(".part"))continue;
                String id=file.substring(prefix.length());
                if(seen.contains(id))continue;
                JSONObject q=scan(c,file);
                if(q.length()==0)continue;
                seen.add(id);
                boolean pending=prefix.equals("sending-");
                String body=q.optString("text","").trim().replace('\n',' ');
                if(body.isEmpty())body=q.has("audio")?"语音":"照片";
                JSONObject h=unique.remove(id);
                if(h==null)h=new JSONObject().put("id",id).put("title",body.substring(0,Math.min(36,body.length()))).put("project","AI_projects");
                String flag=pending?(q.optBoolean("ack")?"电脑已收到":"同步中"):q.has("error")?"未发送":"草稿";
                h.put("preview",body.substring(0,Math.min(90,body.length()))).put("flag",flag)
                 .put("time",q.optLong("time",new File(c.getFilesDir(),file).lastModified()));
                local.add(h);
            }
        }
        local.sort((x,y)->Long.compare(y.optLong("time"),x.optLong("time")));
        local.addAll(unique.values());
        return local;
    }
}
