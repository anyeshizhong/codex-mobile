package local.suixing.codex;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

final class DeviceActions {
    static final String READ_PERM="android.permission.READ_EXTERNAL_STORAGE", WRITE_PERM="android.permission.WRITE_EXTERNAL_STORAGE";
    final Main a;
    volatile JSONObject req;
    String last="",approvedMid="",approvedFile="",approvedRun="";
    long approvedUntil;
    AlertDialog consent;
    Runnable pendingStorageAction;
    DeviceActions(Main m){a=m;}
    boolean remote(){return req!=null;}
    String action(){return remote()?req.optString("action"):"";}
    static String label(String code){
        switch(code){
            case "approval":return "电脑请求本次授权";
            case "camera":return "相机拍照";
            case "microphone":return "录音转写";
            case "file_list":return "浏览手机目录";
            case "file_read":return "读取手机文件";
            case "file_write":return "写入手机文件";
            case "phone_apps":return "使用手机应用";
            case "phone_run":return "在手机上运行";
            default:return "";
        }
    }
    void restore(Bundle b){
        if(b==null||!b.containsKey("request"))return;
        try{
            JSONObject saved=new JSONObject(b.getString("request"));
            if(Arrays.asList("camera","microphone").contains(saved.optString("action"))){
                req=saved;last=req.getString("rid");
            }
        }catch(Exception ignored){}
    }
    void save(Bundle b){
        if(req!=null&&("camera".equals(action())||"microphone".equals(action())))b.putString("request",req.toString());
    }
    boolean hasStorage(){return storage(a);}
    static boolean storage(Context a){
        if(PhoneRuntime.scoped())return true;
        return a.checkSelfPermission(READ_PERM)==PackageManager.PERMISSION_GRANTED
            && a.checkSelfPermission(WRITE_PERM)==PackageManager.PERMISSION_GRANTED;
    }
    void withStorage(Runnable next){
        if(hasStorage()){next.run();return;}
        pendingStorageAction=next;
        try{a.explain("此版本 Android 需要存储权限才能在工作区读写项目和收发文件。",new String[]{READ_PERM,WRITE_PERM},48);}
        catch(Exception e){pendingStorageAction=null;a.toast("无法申请存储权限");}
    }
    void storagePermission(boolean granted){
        Runnable next=pendingStorageAction;pendingStorageAction=null;
        if(!granted){
            if(remote())fail("未授予存储权限");
            a.toast("未授予存储权限，无法读写文件夹");
            return;
        }
        if(next!=null)next.run();
    }
    boolean valid(JSONObject r,String tid){
        try{
            return req==r&&a.link!=null&&a.link.active&&a.link.allowed&&a.link.live!=null
                &&r.optDouble("until",0)*1000>System.currentTimeMillis()
                &&r.getString("mid").equals(Outbox.pending(a,tid).optString("id"));
        }catch(Exception e){return false;}
    }
    void incoming(JSONObject answer){
        String phase=answer.optString("state");
        if(phase.equals("error")||phase.equals("done")){
            if(req!=null&&answer.optString("id").equals(req.optString("mid"))){
                JobSlot.cancel(req);req=null;
                if(consent!=null){consent.dismiss();consent=null;}
            }
            return;
        }
        JSONObject r=answer.optJSONObject("device");
        if(r==null||last.equals(r.optString("rid"))||remote())return;
        String code=r.optString("action");
        if(label(code).isEmpty()||!r.optString("mid").equals(answer.optString("id")))return;
        try{
            if(!r.getString("mid").equals(Outbox.pending(a,answer.optString("thread")).optString("id")))return;
            if(r.getString("rid").equals(Composer.read(a,"deviceReply").optString("rid")))return;
        }catch(Exception e){return;}
        req=r;last=r.optString("rid");
        if(!valid(r,answer.optString("thread"))){fail("手机请求已失效");return;}
        if(!a.composer.here()||!a.opened.equals(answer.optString("thread"))){
            fail("请在发起请求的聊天页面操作");return;
        }
        if("phone_apps".equals(code)){
            PhoneApps.dispatch(this,r,a.opened);
            return;
        }
        if("approval".equals(code)){
            String details=r.optString("details","");
            if(details.isEmpty()||details.length()>14000){fail("授权信息不完整");return;}
            if((r.has("fileConsent")||r.has("runConsent"))&&ChatAccess.phone(a.opened)){
                finish("allow_once",null);return;
            }
            TextView body=a.text(details,14,Main.ink,false);body.setTextIsSelectable(true);a.pad(body,18,12);
            ScrollView scroll=new ScrollView(a);scroll.addView(body);
            consent=new AlertDialog.Builder(a).setTitle("仅批准下面这项操作？").setView(scroll)
                .setNegativeButton("拒绝",(d,i)->fail("拒绝授权"))
                .setOnCancelListener(d->fail("用户取消授权"))
                .setPositiveButton("仅本次允许",(d,i)->{
                    if(req!=r)return;
                    approvedMid=r.optString("mid");approvedFile=r.optString("fileConsent","");
                    approvedRun=r.optString("runConsent","");
                    approvedUntil=SystemClock.elapsedRealtime()+30000;
                    finish("allow_once",null);
                }).show();
            consent.getButton(-1).setFilterTouchesWhenObscured(true);
            return;
        }
        if(code.startsWith("file_")||"phone_run".equals(code)){
            handleRemoteWorkspace(code,r.optString("details",""));
            return;
        }
        boolean cam=code.equals("camera");
        String text=cam?"由你按下快门，确认后才能把照片发给当前对话。":"由你启动录音，可试听、取消或确认转写。只有转写文字会提交给 Codex。";
        consent=new AlertDialog.Builder(a).setTitle(label(code)).setMessage(text)
            .setNegativeButton("拒绝",(d,i)->fail("用户已取消"))
            .setOnCancelListener(d->fail("用户已取消"))
            .setPositiveButton(cam?"打开相机":"继续",(d,i)->{
                if(cam)a.composer.camera();else a.composer.voice();
            }).show();
    }
    void handleRemoteWorkspace(String code,String rawDetails){
        try{
            final JSONObject d=new JSONObject(rawDetails.isEmpty()?"{}":rawDetails);
            JSONObject request=req;
            String tid=a.opened;
            boolean run="phone_run".equals(code);
            if(run&&!PhoneRun.valid(d)){fail("不支持的运行参数");return;}
            Runnable exec=()->{
                if(!valid(request,tid)||!a.composer.here()||!tid.equals(a.opened)){
                    if(req==request)fail("请求已过期或对话已切换");
                    return;
                }
                if(run)withStorage(()->PhoneRun.start(this,request,tid,d));
                else withStorage(()->new Thread(()->runFileOp(code,d)).start());
            };
            boolean match=run?approvedRun.equals(rawDetails):code.equals("file_"+d.optString("op"))&&approvedFile.equals(rawDetails);
            boolean once=match&&!rawDetails.isEmpty()&&approvedMid.equals(req.optString("mid"))&&SystemClock.elapsedRealtime()<approvedUntil;
            approvedMid="";approvedFile="";approvedRun="";
            if(once||ChatAccess.phone(tid)){exec.run();return;}
            String summary=run
                ?("在 CodexWork 中运行 "+d.getString("language")+"，最多 20 秒。可访问随行数据和网络，输出会发给模型。\n\n"+d.getString("code"))
                :("操作: "+label(code)+"\n路径: "+d.optString("path")+(d.has("content")&&!d.optString("content").isEmpty()?"\n\n内容预览:\n"+d.optString("content"):""));
            TextView body=a.text(summary,13,Main.ink,false);body.setTypeface(Typeface.MONOSPACE);
            body.setTextIsSelectable(true);a.pad(body,18,12);
            ScrollView scroll=new ScrollView(a);scroll.addView(body);
            consent=new AlertDialog.Builder(a).setTitle(label(code)).setView(scroll)
                .setNegativeButton("拒绝",(dlg,i)->fail("用户拒绝操作"))
                .setOnCancelListener(dlg->fail("用户取消操作"))
                .setPositiveButton("仅本次允许",(dlg,i)->exec.run()).show();
            consent.getButton(-1).setFilterTouchesWhenObscured(true);
        }catch(Exception e){fail("参数解析失败");}
    }
    void runFileOp(String code,JSONObject d){
        try{
            String rawPath=d.optString("path","").trim();
            File root=PhoneRuntime.project(a);
            File f=PhoneRuntime.scoped()?Workspace.resolve(root,rawPath):
                new File(rawPath.isEmpty()?Environment.getExternalStorageDirectory().getAbsolutePath():rawPath);
            if(PhoneRuntime.scoped())PhoneRuntime.mkdir(root);
            final String path=f.getAbsolutePath();
            if("file_list".equals(code)){
                if(!f.exists()||!f.isDirectory()){a.runOnUiThread(()->fail("目录不存在: "+path));return;}
                File[] items=f.listFiles();
                if(items==null){a.runOnUiThread(()->fail("无权读取目录: "+path));return;}
                Arrays.sort(items,(x,y)->x.isDirectory()!=y.isDirectory()?(x.isDirectory()?-1:1):x.getName().compareToIgnoreCase(y.getName()));
                StringBuilder sb=new StringBuilder("目录: ").append(f.getAbsolutePath()).append("\n");
                int count=0;
                for(File it:items){
                    if(count++>=200){sb.append("... 仅显示前 200 项");break;}
                    sb.append(it.isDirectory()?"[DIR]  ":"[FILE] ").append(it.getName());
                    if(!it.isDirectory())sb.append("  (").append(it.length()).append(" B)");
                    sb.append("\n");
                }
                final String res=sb.toString();
                a.runOnUiThread(()->finish(res,null));
            }else if("file_read".equals(code)){
                if(!f.exists()||!f.isFile()){a.runOnUiThread(()->fail("文件不存在: "+path));return;}
                if(f.length()>65536){a.runOnUiThread(()->fail("文件超过 64KB，请分段读取"));return;}
                final String res=readText(f);
                a.runOnUiThread(()->finish(res,null));
            }else if("file_write".equals(code)){
                File parent=f.getParentFile();
                if(parent!=null&&!parent.exists()&&!parent.mkdirs()){a.runOnUiThread(()->fail("无法创建目录"));return;}
                byte[] data=d.optString("content","").getBytes(StandardCharsets.UTF_8);
                Files.write(f.toPath(),data,java.nio.file.StandardOpenOption.CREATE_NEW);
                final String msg="已写入 "+f.getAbsolutePath()+" ("+data.length+" B)";
                a.runOnUiThread(()->finish(msg,null));
            }
        }catch(java.nio.file.FileAlreadyExistsException e){a.runOnUiThread(()->fail("文件已存在，未覆盖。请换一个文件名"));}
        catch(Exception e){a.runOnUiThread(()->fail("文件操作失败: "+e.getMessage()));}
    }
    void fail(String reason){finish(null,reason);}
    void finish(String result,String error){
        if(req==null)return;
        try{
            JSONObject reply=new JSONObject().put("rid",req.getString("rid")).put("mid",req.getString("mid"));
            if(error!=null)reply.put("error",error);else reply.put("data",result);
            if(error==null&&"camera".equals(action())&&result!=null){
                synchronized(Composer.class){
                    JSONObject q=Outbox.pending(a,a.opened);
                    if(!reply.getString("mid").equals(q.optString("id"))){req=null;a.toast("对话已切换，未发送照片");return;}
                    JSONObject captures=q.optJSONObject("captures");
                    if(captures==null)captures=new JSONObject();
                    captures.put(req.getString("rid"),result);
                    Composer.write(a,Outbox.key(a.opened),q.put("captures",captures));
                }
            }
            Composer.write(a,"deviceReply",reply);
            req=null;
            if(a.link!=null)a.link.sendDevice();
            a.toast(error!=null?error:"已确认，正在回传");
        }catch(Exception e){a.toast("保存设备结果失败");}
    }
    void openFileBrowser(String startDir){
        withStorage(()->{
            File sd=PhoneRuntime.scoped()?PhoneRuntime.project(a):Environment.getExternalStorageDirectory();
            File init=startDir!=null?new File(startDir):sd;
            if(!init.exists()){init.mkdirs();}
            showFolder(init.exists()?init:sd);
        });
    }
    void showFolder(File dir){
        if(Files.isSymbolicLink(dir.toPath())){a.toast("不能打开链接目录");return;}
        LinearLayout box=a.box(false);a.pad(box,14,10);
        TextView pathView=a.text(dir.getAbsolutePath(),12,Main.sub,true);box.addView(pathView);a.gap(box,6);
        LinearLayout shortcuts=a.box(true);
        String sd=Environment.getExternalStorageDirectory().getAbsolutePath();
        if(!PhoneRuntime.scoped())for(String[] item:new String[][]{{"SD卡",sd},{"工作区",sd+"/CodexWork"},{"下载",sd+"/Download"},{"相册",sd+"/DCIM/Camera"}}){
            TextView chip=a.text(item[0],11,Main.green,true);chip.setBackground(a.pill(Main.mint,8));a.pad(chip,8,5);
            final String p=item[1];
            shortcuts.addView(chip);a.gap(shortcuts,6);
            chip.setTag(p);
        }
        box.addView(shortcuts);a.gap(box,8);
        box.addView(a.text("长按文件发原件到电脑 · 上限 1 MiB",12,Main.sub,false));
        ListView lv=new ListView(a);
        File[] raw=dir.listFiles();
        List<File> items=new ArrayList<>();
        if(dir.getParentFile()!=null&&(!PhoneRuntime.scoped()||!dir.equals(PhoneRuntime.project(a))))items.add(null);
        if(raw!=null){
            Arrays.sort(raw,(x,y)->x.isDirectory()!=y.isDirectory()?(x.isDirectory()?-1:1):x.getName().compareToIgnoreCase(y.getName()));
            for(File entry:raw)if(!Files.isSymbolicLink(entry.toPath()))items.add(entry);
        }
        lv.setAdapter(new BaseAdapter(){
            public int getCount(){return items.size();}
            public Object getItem(int i){return items.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                TextView tv=old!=null?(TextView)old:a.text("",14,Main.ink,false);
                a.pad(tv,8,10);
                File f=items.get(i);
                if(f==null){tv.setText("↩  返回上级目录");tv.setTextColor(Main.green);}
                else if(f.isDirectory()){tv.setText("📁  "+f.getName());tv.setTextColor(Main.ink);}
                else{tv.setText((isImage(f.getName())?"🖼  ":"📄  ")+f.getName()+"  ("+formatSize(f.length())+")");tv.setTextColor(Main.ink);}
                return tv;
            }
        });
        box.addView(lv,new LinearLayout.LayoutParams(-1,a.dp(300)));
        AlertDialog dlg=new AlertDialog.Builder(a).setTitle("手机文件与代码目录").setView(box)
            .setPositiveButton("从电脑取",(d,i)->a.exchange.start("list","",null))
            .setNeutralButton("新建文件",(d,i)->createNewFile(dir))
            .setNegativeButton("关闭",null).show();
        for(int idx=0;idx<shortcuts.getChildCount();idx++){
            View v=shortcuts.getChildAt(idx);
            if(v instanceof TextView&&v.getTag() instanceof String){
                final String target=(String)v.getTag();
                v.setOnClickListener(btn->{
                    dlg.dismiss();
                    File tf=new File(target);
                    if(!tf.exists())tf.mkdirs();
                    showFolder(tf);
                });
            }
        }
        lv.setOnItemLongClickListener((p,v,i,id)->{
            File f=items.get(i);
            if(f!=null&&f.isFile()){dlg.dismiss();a.exchange.send(f);}
            return true;
        });
        lv.setOnItemClickListener((p,v,i,id)->{
            File f=items.get(i);
            if(f==null){dlg.dismiss();showFolder(dir.getParentFile());return;}
            if(f.isDirectory()){dlg.dismiss();showFolder(f);return;}
            dlg.dismiss();
            if(f.getName().toLowerCase(Locale.ROOT).matches(".*[.]html?")){
                if(f.length()>128000||!f.isFile()||Files.isSymbolicLink(f.toPath())){a.toast("仅支持 128 KB 以内的单页 HTML");return;}
                new AlertDialog.Builder(a).setTitle(f.getName()).setItems(new String[]{"离线预览","编辑源文件"},(d,k)->{
                    if(k==1){openFileEditor(f);return;}
                    try{Browser.open(a,readText(f));}catch(Exception e){a.toast("无法打开这个 HTML 文件");}
                }).show();
            }else if(isImage(f.getName()))a.composer.attachImageFile(f);
            else openFileEditor(f);
        });
    }
    static boolean isImage(String name){
        String n=name.toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg")||n.endsWith(".jpeg")||n.endsWith(".png")||n.endsWith(".webp");
    }
    static String formatSize(long len){
        return len<1024?(len+" B"):len<1048576?((len/1024)+" KB"):String.format(Locale.US,"%.1f MB",len/1048576f);
    }
    void createNewFile(File dir){
        EditText name=new EditText(a);name.setHint("文件名（如 hello.py）或目录名/");name.setSingleLine();
        new AlertDialog.Builder(a).setTitle("新建到 "+dir.getName()).setView(name)
            .setNegativeButton("取消",null)
            .setPositiveButton("创建",(d,i)->{
                String n=name.getText().toString().trim();
                if(n.isEmpty())return;
                if(!Workspace.validEntry(n)){a.toast("请填写单个文件或目录名");return;}
                try{
                    if(n.endsWith("/")){new File(dir,n.substring(0,n.length()-1)).mkdirs();showFolder(dir);}
                    else{File f=new File(dir,n);if(!f.createNewFile()){a.toast("文件已存在");return;}openFileEditor(f);}
                }catch(Exception e){a.toast("创建失败: "+e.getMessage());}
            }).show();
    }
    static String readText(File f)throws IOException{
        String s=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(Files.readAllBytes(f.toPath()))).toString();
        if(s.indexOf(0)>=0||f.getName().toLowerCase(Locale.ROOT).endsWith(".bin"))throw new IOException("请使用原件收发");
        return s;
    }
    void openFileEditor(File f){
        if(f.length()>65536){a.toast("文件超过 64KB，暂不支持直接编辑");return;}
        String content="";
        try{content=readText(f);}
        catch(Exception e){a.toast("无法作为 UTF-8 文本打开，请长按文件发原件");return;}
        EditText editor=new EditText(a);editor.setText(content);editor.setTextSize(12);
        editor.setTypeface(Typeface.MONOSPACE);editor.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        a.pad(editor,12,10);
        ScrollView sc=new ScrollView(a);sc.addView(editor);
        new AlertDialog.Builder(a).setTitle(f.getName()).setView(sc)
            .setNegativeButton("关闭",null)
            .setNeutralButton("发给 Codex",(d,i)->a.composer.attachFile(f,editor.getText().toString()))
            .setPositiveButton("保存",(d,i)->{
                try{
                    Files.write(f.toPath(),editor.getText().toString().getBytes(StandardCharsets.UTF_8));
                    a.toast("已保存 "+f.getName());
                }catch(Exception e){a.toast("保存失败");}
            }).show();
    }
}
