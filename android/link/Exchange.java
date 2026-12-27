package local.suixing.codex;

import android.app.AlertDialog;
import android.os.*;
import android.util.Base64;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** One foreground transfer at a time, unrelated to the chat outbox. */
final class Exchange {
    static final int LIMIT=1024*1024;
    final Main a;
    Link owner;
    String id="",op="",name="",sha="";
    Exchange(Main m){a=m;}
    static String digest(byte[] data)throws Exception{
        StringBuilder s=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(data))s.append(String.format(Locale.US,"%02x",b&255));
        return s.toString();
    }
    void send(File f){
        if(f.length()>LIMIT||!f.isFile()){a.toast("请选择不超过 1 MiB 的普通文件");return;}
        new AlertDialog.Builder(a).setTitle("原件发到配对电脑？")
            .setMessage(f.getAbsolutePath()+"\n\n保存到电脑 Exchange 目录，不提交给模型。")
            .setNegativeButton("取消",null).setPositiveButton("发送",(d,i)->start("put",f.getName(),f)).show();
    }
    void interrupted(Link link){
        if(owner==link&&owner!=null)end("传输中断，请先核对收发目录再重试");
    }
    private PhoneApps firmware;
    void fetch(PhoneApps app)throws Exception{
        if(owner!=null||a.link==null||!a.link.active||a.link.live==null||!a.link.allowed)
            throw new IOException("电脑未连接或正在传输文件");
        firmware=app;
        start("get",app.data.getString("name"),null);
    }
    void end(String message){
        PhoneApps waiting=firmware;firmware=null;
        if(waiting!=null)waiting.error(message==null?"固件传输失败":message);
        owner=null;id="";
        if(message!=null&&!a.isDestroyed())a.toast(message);
    }
    void start(String action,String filename,File source){
        if(owner!=null){a.toast("正在收发文件，请稍候");return;}
        final Link conn=a.link;
        if(conn==null||!conn.active||conn.live==null||!conn.allowed){a.toast("请先连接电脑并允许收发");return;}
        final String token=UUID.randomUUID().toString();
        owner=conn;op=action;name=filename;id=token;
        a.toast("list".equals(action)?"正在读取电脑收发目录…":"正在传输 "+name);
        a.composer.handler.postDelayed(()->{if(token.equals(id))end("收发超时，请核对目录和电脑随行版本");},60000);
        new Thread(()->{
            try{
                JSONObject req=new JSONObject().put("id",token).put("op",action).put("name",filename);
                if(source!=null){
                    if(Files.isSymbolicLink(source.toPath()))throw new IOException();
                    byte[] data;
                    try(InputStream in=Files.newInputStream(source.toPath())){
                        ByteArrayOutputStream out=new ByteArrayOutputStream();
                        byte[] buf=new byte[16384];int n;
                        while((n=in.read(buf))!=-1){
                            if(out.size()+n>LIMIT)throw new IOException();
                            out.write(buf,0,n);
                        }
                        data=out.toByteArray();
                    }
                    req.put("data",Base64.encodeToString(data,Base64.NO_WRAP)).put("sha256",digest(data));
                }
                a.runOnUiThread(()->{
                    if(!token.equals(id))return;
                    sha=req.optString("sha256");
                    try{conn.exchange(req);}catch(Exception e){interrupted(conn);}
                });
            }catch(Exception e){a.runOnUiThread(()->{if(token.equals(id))end("读取原件失败");});}
        }).start();
    }
    void receive(Link link,JSONObject packet){
        if(owner!=link||!id.equals(packet.optString("id")))return;
        if(packet.has("error")){end(packet.optString("error"));return;}
        if("list".equals(op)){
            end(null);
            JSONArray items=packet.optJSONArray("names");
            if(items==null||items.length()==0){a.toast("请将不超过 1 MiB 的文件放入电脑 Exchange 目录");return;}
            String[] names=new String[items.length()];
            for(int i=0;i<names.length;i++)names[i]=items.optString(i);
            new AlertDialog.Builder(a).setTitle(packet.optBoolean("more")?"取到工作区 · 前 200 项":"取到手机工作区")
                .setItems(names,(d,i)->{
                    if(new File(PhoneRuntime.project(a),names[i]).exists()){
                        a.toast("工作区已有同名文件，请先在电脑上改名");return;
                    }
                    start("get",names[i],null);
                }).setNegativeButton("取消",null).show();
            return;
        }
        if(!name.equals(packet.optString("name"))){end("文件名不符");return;}
        if("put".equals(op)){
            end(sha.equals(packet.optString("sha256"))?"电脑已保存并校验 "+name:"电脑未确认，请核对目录");
            return;
        }
        if(firmware!=null){
            PhoneApps target=firmware;firmware=null;end(null);
            Hardware.FILE_IO.execute(()->{
                try{
                    String encoded=packet.getString("data");
                    if(encoded.length()>1398104)throw new IOException();
                    byte[] bytes=Base64.decode(encoded,Base64.NO_WRAP);
                    if(bytes.length!=target.data.getInt("size")+EspFlash.TABLE||
                        !digest(bytes).equals(target.data.getString("sha256")))throw new IOException();
                    target.firmware=bytes;
                    a.runOnUiThread(target::execute);
                }catch(Exception e){target.error("固件包与确认信息不符，未烧录");}
            });
            return;
        }
        final String filename=name;
        end(null);
        new Thread(()->{
            try{
                if(filename.isEmpty()||filename.startsWith(".")||filename.contains("/")||filename.contains("\\"))throw new IOException();
                if(packet.getString("data").length()>1398104)throw new IOException();
                byte[] data=Base64.decode(packet.getString("data"),Base64.NO_WRAP);
                if(data.length>LIMIT||!digest(data).equals(packet.getString("sha256")))throw new IOException();
                File root=PhoneRuntime.project(a);
                if(Files.isSymbolicLink(root.toPath()))throw new IOException();
                Files.createDirectories(root.toPath());
                File file=new File(root,filename);
                if(!file.getCanonicalFile().getParentFile().equals(root.getCanonicalFile()))throw new IOException();
                try(OutputStream out=Files.newOutputStream(file.toPath(),StandardOpenOption.CREATE_NEW)){
                    try{out.write(data);out.flush();}catch(IOException err){file.delete();throw err;}
                }
                a.runOnUiThread(()->{
                    if(a.isDestroyed())return;
                    a.toast("已校验并保存至 CodexWork");
                    if(a.link==link&&link.active)a.devices.showFolder(root);
                });
            }catch(FileAlreadyExistsException e){a.runOnUiThread(()->a.toast("手机已有同名文件，未覆盖"));}
            catch(Exception e){a.runOnUiThread(()->a.toast("校验或保存失败，请检查工作区"));}
        }).start();
    }
}
