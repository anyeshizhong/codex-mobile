package local.suixing.codex;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.media.*;
import android.os.*;
import android.provider.MediaStore;
import android.text.*;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;
import java.nio.file.Files;

final class Composer {
    static final String NEW="00000000-0000-0000-0000-000000000001";
    final Main a;
    EditText edit;TextView note,sendButton,fileChip,plusBtn;ImageView thumb;
    LinearLayout toolGrid;
    String tid="",picture="",attachedName="",attachedBody="";
    String waiting="",failed="",failedText="";boolean acknowledged=false;
    boolean shared=false,sharedRunning=false;
    TextView steerButton;
    String steeringId="";
    AlertDialog steeringDialog;
    EditText steeringField;
    MediaRecorder recorder;MediaPlayer player;AlertDialog dialog;
    File audio;long started;
    final Handler handler=new Handler(Looper.getMainLooper());
    static final ExecutorService io=Executors.newSingleThreadExecutor(r->new Thread(r,"sx-storage"));
    final Runnable stop=()->finishRecording(true);
    Composer(Main m){a=m;audio=new File(a.getCacheDir(),"record.m4a");}
    static synchronized JSONObject read(Context c,String name)throws Exception{
        File f=new File(c.getFilesDir(),name);
        if(!f.exists())return new JSONObject();
        byte[] raw=Pair.open(Pair.storage(),name.getBytes("UTF-8"),Files.readAllBytes(f.toPath()));
        return new JSONObject(new String(raw,"UTF-8"));
    }
    static synchronized void write(Context c,String name,JSONObject item)throws Exception{
        File f=new File(c.getFilesDir(),name);
        if(item==null){Files.deleteIfExists(f.toPath());return;}
        File tmp=new File(c.getFilesDir(),name+".part");
        Files.write(tmp.toPath(),Pair.seal(Pair.storage(),name.getBytes("UTF-8"),item.toString().getBytes("UTF-8")));
        if(!tmp.renameTo(f))throw new IOException();
    }
    static String draft(String id){return "draft-"+UUID.fromString(id);}
    static void saveDraft(Context c,String id,String text,String pic,String failure)throws Exception{
        saveDraft(c,id,text,pic,failure,"","");
    }
    static void saveDraft(Context c,String id,String text,String pic,String failure,String path,String body)throws Exception{
        JSONObject d=new JSONObject().put("text",text).put("image",pic).put("time",System.currentTimeMillis());
        if(!failure.isEmpty())d.put("error",failure);
        if(!path.isEmpty())d.put("path",path).put("body",body);
        write(c,draft(id),text.isEmpty()&&pic.isEmpty()&&path.isEmpty()?null:d);
    }
    void save(){
        if(edit==null||tid.isEmpty()||!edit.isEnabled())return;
        final String path=attachedName,body=attachedBody;
        final String targetTid=tid,text=edit.getText().toString(),pic=picture,fail=text.equals(failedText)?failed:"";
        io.execute(()->{
            try{saveDraft(a,targetTid,text,pic,fail,path,body);}
            catch(Exception e){a.runOnUiThread(()->{if(!a.isDestroyed())a.toast("草稿保存失败");});}
        });
    }
    void attach(String id){
        tid=id;attachedName="";attachedBody="";picture="";waiting="";failed="";acknowledged=false;
        LinearLayout meta=a.box(true);a.gap(a.root,6);
        thumb=new ImageView(a);thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);thumb.setVisibility(View.GONE);
        meta.addView(thumb,a.dp(40),a.dp(40));thumb.setOnClickListener(v->preview());
        fileChip=a.text("",12,Main.green,true);fileChip.setBackground(a.pill(Main.mint,10));a.pad(fileChip,9,5);
        fileChip.setVisibility(View.GONE);fileChip.setOnClickListener(v->{attachedName="";attachedBody="";fileChip.setVisibility(View.GONE);});
        meta.addView(fileChip);a.gap(meta,6);
        note=a.text("",12,Main.sub,false);note.setMaxLines(2);a.flex(meta,note);
        steerButton=a.button("追加指令",v->steer());steerButton.setVisibility(View.GONE);
        meta.addView(steerButton);
        a.root.addView(meta);a.gap(a.root,5);
        LinearLayout bottom=a.box(true);
        plusBtn=a.button("＋",v->toggleGrid());a.pad(plusBtn,12,10);
        bottom.addView(plusBtn);a.gap(bottom,6);
        edit=new EditText(a);edit.setTextSize(15);edit.setTextColor(Main.ink);
        edit.setMaxLines(5);edit.setHint("给 Codex 发消息");edit.setHintTextColor(Main.sub);
        edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        edit.setBackground(a.pill(Main.white,13));a.pad(edit,12,10);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8000)});
        edit.setOnFocusChangeListener((v,hasFocus)->{if(hasFocus&&toolGrid!=null)toolGrid.setVisibility(View.GONE);});
        edit.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int st,int c,int af){}
            public void onTextChanged(CharSequence s,int st,int b,int c){}
            public void afterTextChanged(Editable e){
                if(!edit.isEnabled()||e!=edit.getText()||!waiting.isEmpty())return;
                if(!failed.isEmpty()){
                    if(failedText.contentEquals(e))return;
                    failed="";sendButton.setText("发送");a.clearPending();
                }
                note.setText(e.length()>=6000?(e.length()+" / 8000 字"):a.connectionLabel());
            }
        });
        a.flex(bottom,edit);a.gap(bottom,6);
        sendButton=a.button("发送",v->{if(toolGrid!=null)toolGrid.setVisibility(View.GONE);if(waiting.isEmpty())confirm();else cancelWait();});
        sendButton.setTextColor(Main.white);sendButton.setBackground(a.pill(Main.green,14));
        bottom.addView(sendButton);a.root.addView(bottom);
        toolGrid=buildToolGrid();toolGrid.setVisibility(View.GONE);
        a.root.addView(toolGrid);a.gap(a.root,8);load();
    }
    void toggleGrid(){
        if(toolGrid==null)return;
        boolean show=toolGrid.getVisibility()!=View.VISIBLE;
        if(show){
            edit.clearFocus();
            ((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(edit.getWindowToken(),0);
        }
        toolGrid.setVisibility(show?View.VISIBLE:View.GONE);
    }
    LinearLayout buildToolGrid(){
        LinearLayout grid=a.box(false);a.pad(grid,0,8);
        String[][] row={{"拍照","cam"},{"相册","gal"},{"文件","file"},{"应用","canvas"},{"更多","more"}};
        LinearLayout line=a.box(true);
        for(int i=0;i<row.length;i++){
            final String key=row[i][1];
            TextView tile=a.text(row[i][0],13,Main.ink,true);
            tile.setGravity(Gravity.CENTER);tile.setBackground(a.pill(Main.white,12));a.pad(tile,4,13);
            tile.setOnClickListener(v->{toolGrid.setVisibility(View.GONE);runTile(key);});
            a.flex(line,tile);
            if(i<row.length-1)a.gap(line,4);
        }
        grid.addView(line);a.gap(grid,7);
        return grid;
    }
    void runTile(String key){
        if("canvas".equals(key))a.canvas();
        else if("more".equals(key))a.moreTools();
        else if("cam".equals(key))camera();
        else if("gal".equals(key))pickImage();
        else if("file".equals(key))a.devices.openFileBrowser(null);
        else if("mic".equals(key))voice();
        else if("term".equals(key))a.terminal.open();
        else if("work".equals(key))a.devices.openFileBrowser(PhoneRuntime.project(a).getAbsolutePath());
        else if("stat".equals(key))PhoneChecks.menu(a);
        else if("web".equals(key))Browser.open(a,null);
    }
    boolean here(){return a.mode.equals("detail")&&tid.equals(a.opened);}
    void load(){
        if(!here())return;
        final String targetTid=tid;
        io.execute(()->{
            try{
                final JSONObject q=Outbox.pending(a,targetTid);
                final boolean pending=q.has("id");
                final JSONObject d=pending?q:read(a,draft(targetTid));
                final String pic=d.optString("image","");
                final Bitmap thumbBmp=pic.isEmpty()?null:decodeThumb(pic);
                a.runOnUiThread(()->{
                    if(a.isDestroyed()||!here()||!tid.equals(targetTid))return;
                    picture=pic;
                    attachedName=d.optString("path");attachedBody=d.optString("body");
                    fileChip.setVisibility(attachedName.isEmpty()?View.GONE:View.VISIBLE);
                    if(!attachedName.isEmpty())fileChip.setText("📄 "+new File(attachedName).getName()+"  ✕");
                    failed=d.optString("error","");failedText=d.optString("text","");
                    edit.setEnabled(false);edit.setText(pending?"":failedText);edit.setSelection(edit.length());edit.setEnabled(!pending);
                    edit.setHint(pending?"等待回复，可切换对话":"给 Codex 发消息");
                    waiting=pending?q.optString("id"):"";acknowledged=q.optBoolean("ack");
                    sendButton.setEnabled(true);sendButton.setAlpha(1f);
                    shared=pending&&q.optBoolean("shared");
                    sharedRunning=shared&&"running".equals(q.optString("stage"));
                    steerButton.setVisibility(pending&&q.optBoolean("steerable")?View.VISIBLE:View.GONE);
                    sendButton.setText(pending?(sharedRunning?"断开工具":shared?"撤回":acknowledged?"停止":"取消"):failed.isEmpty()?"发送":"重试");
                    note.setText(pending?delivery(q.optString("status")):failed.isEmpty()?a.connectionLabel():"未完成 · "+failed);
                    if(!pending&&failed.isEmpty()&&"desktop".equals(a.owner()))sendButton.setText("接手发送");
                    if(pending){
                        a.showPending(q);
                        a.displayState();
                        edit.clearFocus();
                        ((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(edit.getWindowToken(),0);
                    }else if(!failed.isEmpty())a.showError(d);
                    else a.clearPending();
                    thumb.setVisibility(picture.isEmpty()?View.GONE:View.VISIBLE);
                    if(thumbBmp!=null)thumb.setImageBitmap(thumbBmp);
                });
            }catch(Exception e){a.runOnUiThread(()->{if(!a.isDestroyed()&&here()&&tid.equals(targetTid)){
                sendButton.setEnabled(true);sendButton.setAlpha(1f);sendButton.setText("发送");
                note.setText("草稿读取失败，原件已保留");}});}
        });
    }
    void cancelWait(){
        if(waiting.isEmpty())return;
        final String id=waiting,targetTid=tid;
        final boolean acked=acknowledged;
        if(shared){
            if(sharedRunning){
                a.toast("将关闭本轮手机工具，电脑任务继续");
            }else if(a.link==null||a.link.live==null){
                a.toast("已记录撤回请求，重连后核对结果");
            }else a.toast("正在请求撤回，若已开始将继续同步");
            if(a.link!=null)a.link.cancelWait(id);
            return;
        }
        sendButton.setEnabled(false);sendButton.setAlpha(0.6f);
        io.execute(()->{
            try{
                synchronized(Composer.class){
                    JSONObject q=Outbox.pending(a,targetTid);
                    if(!id.equals(q.optString("id")))return;
                    if(a.link!=null)a.link.cancelWait(id);
                    Outbox.fail(a,q,acked?"已请求停止 · 重试前请核对历史":"已请求取消 · 重试前请核对历史");
                }
                a.runOnUiThread(()->{
                    if(a.isDestroyed())return;
                    a.streams.remove(targetTid);if(tid.equals(targetTid))load();
                    a.toast(a.link!=null&&a.link.live!=null?"已请求停止，保留原文":"已保留原文，重连后请求停止");
                });
            }catch(Exception e){a.runOnUiThread(()->{if(!a.isDestroyed()){sendButton.setEnabled(true);sendButton.setAlpha(1f);a.toast("操作失败，请重试");}});}
        });
    }
    void discard(){
        if(!waiting.isEmpty())return;
        failed="";failedText="";edit.setText("");picture="";attachedName="";attachedBody="";save();load();
    }
    String delivery(String info){
        if(!acknowledged)return "同步中 · 等待电脑确认";
        return info.isEmpty()?"电脑已收到":"电脑已收到 · "+a.progress(info);
    }
    void ack(JSONObject answer){
        acknowledged=true;shared=answer.optBoolean("shared");
        sharedRunning=shared&&"running".equals(answer.optString("state"));
        sendButton.setText(sharedRunning?"断开工具":shared?"撤回":"停止");note.setText(delivery(answer.optString("info")));
        steerButton.setVisibility(answer.optBoolean("steerable")?View.VISIBLE:View.GONE);
    }
    void steer(){
        final String mid=waiting,thread=tid;
        if(mid.isEmpty()||shared||"desktop".equals(a.owner()))return;
        EditText field=new EditText(a);field.setHint("补充要求或调整方向");field.setMaxLines(6);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8000)});
        AlertDialog box=new AlertDialog.Builder(a).setTitle("追加到当前任务").setView(field)
            .setNegativeButton("取消",null).setPositiveButton("追加",null).show();
        steeringDialog=box;steeringField=field;steeringId="";
        box.getButton(-1).setOnClickListener(v->{
            String text=field.getText().toString().trim();
            if(text.isEmpty())return;
            if(!mid.equals(waiting)||!thread.equals(tid)){a.toast("原任务已结束，请复制到输入框再发送");return;}
            if(a.link==null||a.link.live==null||!a.link.allowed){a.toast("请等待电脑连接");return;}
            String id=UUID.randomUUID().toString();steeringId=id;
            v.setEnabled(false);field.setEnabled(false);box.getButton(-1).setText("等待确认");
            a.link.steer(thread,mid,id,text);
            handler.postDelayed(()->{
                if(steeringId.equals(id)&&box.isShowing()){
                    field.setEnabled(true);box.getButton(-1).setText("未确认");
                    a.toast("追加未确认，请核对历史，勿重复发送");
                }
            },15000);
        });
    }
    void steerAck(JSONObject ack){
        if(!steeringId.equals(ack.optString("id")))return;
        steeringId="";
        if(ack.optBoolean("accepted")){
            if(steeringDialog!=null)steeringDialog.dismiss();
            a.toast("已追加到当前任务");
        }else{
            if(steeringDialog!=null&&steeringDialog.isShowing()){
                steeringDialog.getButton(-1).setText("未追加");
                if(steeringField!=null)steeringField.setEnabled(true);
            }
            a.toast(ack.isNull("accepted")?"追加未确认，请核对原会话":"追加失败，请核对当前任务");
        }
    }
    Bitmap image(){
        byte[] b=Base64.decode(picture,2);return BitmapFactory.decodeByteArray(b,0,b.length);
    }
    Bitmap decodeThumb(String pic){return decodeThumb(pic,a.dp(40));}
    Bitmap decodeThumb(String pic,int target){
        byte[] b=Base64.decode(pic,2);
        BitmapFactory.Options opt=new BitmapFactory.Options();opt.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(b,0,b.length,opt);
        target=Math.max(1,target);
        while(Math.max(opt.outWidth,opt.outHeight)/Math.max(1,opt.inSampleSize)>target*2)opt.inSampleSize=Math.max(1,opt.inSampleSize)*2;
        opt.inJustDecodeBounds=false;
        return BitmapFactory.decodeByteArray(b,0,b.length,opt);
    }
    void showImage(){
        thumb.setVisibility(picture.isEmpty()?View.GONE:View.VISIBLE);
        if(!picture.isEmpty())thumb.setImageBitmap(decodeThumb(picture));
    }
    void preview(){
        ImageView i=new ImageView(a);i.setAdjustViewBounds(true);i.setImageBitmap(image());
        AlertDialog.Builder b=new AlertDialog.Builder(a).setView(i).setNegativeButton("关闭",null);
        if(edit.isEnabled())b.setPositiveButton("移除照片",(d,j)->{picture="";showImage();save();});b.show();
    }
    void pickImage(){
        if(!edit.isEnabled())return;
        Intent i=new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        try{a.startActivityForResult(Intent.createChooser(i,"选择相册图片"),47);}
        catch(Exception e){a.toast("无法打开相册");}
    }
    void galleryResult(Intent data){
        final android.net.Uri uri=data.getData();
        if(uri==null||!here())return;
        note.setText("正在处理图片…");
        io.execute(()->{
            try(InputStream in=a.getContentResolver().openInputStream(uri)){
                if(in==null)throw new IOException();
                ByteArrayOutputStream raw=new ByteArrayOutputStream();
                byte[] buf=new byte[8192];int n;
                while((n=in.read(buf))!=-1)raw.write(buf,0,n);
                String encoded=compressJpeg(raw.toByteArray());
                a.runOnUiThread(()->{
                    if(a.isDestroyed()||!here())return;
                    picture=encoded;showImage();save();note.setText("点缩略图预览或移除");
                });
            }catch(Exception e){a.runOnUiThread(()->{if(!a.isDestroyed())a.toast("图片读取失败");});}
        });
    }
    void attachImageFile(File f){
        if(!here()||edit==null||!edit.isEnabled()){a.toast("请先打开可输入的对话再附加图片");return;}
        io.execute(()->{
            try{
                String encoded=compressJpeg(Files.readAllBytes(f.toPath()));
                a.runOnUiThread(()->{
                    if(a.isDestroyed()||!here())return;
                    picture=encoded;showImage();save();note.setText("已添加图片: "+f.getName());
                });
            }catch(Exception e){a.runOnUiThread(()->{if(!a.isDestroyed())a.toast("图片压缩失败");});}
        });
    }
    String compressJpeg(byte[] bytes)throws IOException{
        BitmapFactory.Options opt=new BitmapFactory.Options();opt.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,opt);
        while(Math.max(opt.outWidth,opt.outHeight)/Math.max(1,opt.inSampleSize)>1800)opt.inSampleSize=Math.max(1,opt.inSampleSize)*2;
        opt.inJustDecodeBounds=false;Bitmap b=BitmapFactory.decodeByteArray(bytes,0,bytes.length,opt);
        if(b==null)throw new IOException();
        float scale=Math.min(1f,1280f/Math.max(b.getWidth(),b.getHeight()));
        Matrix m=new Matrix();m.postScale(scale,scale);
        Bitmap scaled=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);
        if(scaled!=b)b.recycle();
        ByteArrayOutputStream out=new ByteArrayOutputStream();scaled.compress(Bitmap.CompressFormat.JPEG,78,out);
        if(out.size()>700000){out.reset();scaled.compress(Bitmap.CompressFormat.JPEG,58,out);}
        scaled.recycle();
        if(out.size()>1000000)throw new IOException();
        return Base64.encodeToString(out.toByteArray(),2);
    }
    void attachFile(File f,String content){
        if(!here()||edit==null||!edit.isEnabled()){a.toast("请先打开可输入的对话再附加文件");return;}
        if(content.length()+edit.length()+f.getAbsolutePath().length()>7760){
            a.toast("附件和消息过长，请缩短内容或长按文件发送原件");return;
        }
        attachedName=f.getAbsolutePath();attachedBody=content;
        fileChip.setText("📄 "+f.getName()+" ("+DeviceActions.formatSize(content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)+")  ✕");
        fileChip.setVisibility(View.VISIBLE);
        a.toast("已附加文件，点发送即可提交");
    }
    void appendText(String s){
        String cur=edit.getText().toString();
        if(!edit.isEnabled()||cur.length()+s.length()+(cur.isEmpty()?0:1)>8000){
            a.toast("输入框忙或内容超过 8000 字，未插入");return;
        }
        edit.setText(cur.isEmpty()?s:(cur+"\n"+s));
        edit.setSelection(edit.length());
    }
    void camera(){
        if(!edit.isEnabled()&&!"camera".equals(a.devices.action()))return;
        if(a.checkSelfPermission("android.permission.CAMERA")!=PackageManager.PERMISSION_GRANTED){
            a.explain("拍摄照片放进草稿，确认后才会发送。",new String[]{"android.permission.CAMERA"},46);return;
        }
        save();File file=Photo.file(a);file.delete();
        Intent i=new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT,Photo.URI)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.setClipData(ClipData.newRawUri("photo",Photo.URI));
        try{a.startActivityForResult(i,44);}catch(Exception e){a.devices.fail("无法打开相机");a.toast("无法打开相机");}
    }
    void result(boolean ok){
        a.revokeUriPermission(Photo.URI,3);
        File file=Photo.file(a);
        try{
            if(!ok||!here()){a.devices.fail("已取消拍摄");return;}
            String path=file.getAbsolutePath();
            BitmapFactory.Options opt=new BitmapFactory.Options();opt.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(path,opt);
            while(Math.max(opt.outWidth,opt.outHeight)/Math.max(1,opt.inSampleSize)>1800)opt.inSampleSize=Math.max(1,opt.inSampleSize)*2;
            opt.inJustDecodeBounds=false;Bitmap b=BitmapFactory.decodeFile(path,opt);
            if(b==null)throw new IOException();
            int rotation=new ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
            Matrix m=new Matrix();m.postRotate(rotation==6?90:rotation==8?270:rotation==3?180:0);
            float scale=Math.min(1f,1280f/Math.max(b.getWidth(),b.getHeight()));m.postScale(scale,scale);
            Bitmap scaled=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);
            if(scaled!=b)b.recycle();
            b=scaled;
            ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.JPEG,78,out);
            if(out.size()>700000){out.reset();b.compress(Bitmap.CompressFormat.JPEG,58,out);}
            if(out.size()>1000000)throw new IOException();
            if(a.devices.remote()){
                String data=Base64.encodeToString(out.toByteArray(),2);
                ImageView preview=new ImageView(a);preview.setAdjustViewBounds(true);preview.setImageBitmap(b);
                new AlertDialog.Builder(a).setTitle("将这张照片发送给 Codex？").setView(preview)
                    .setNegativeButton("取消",(d,i)->a.devices.fail("用户取消发送照片"))
                    .setOnCancelListener(d->a.devices.fail("用户取消发送照片"))
                    .setPositiveButton("发送照片",(d,i)->a.devices.finish(data,null)).show();
                return;
            }
            picture=Base64.encodeToString(out.toByteArray(),2);showImage();save();note.setText("点缩略图预览或移除");
        }catch(Exception e){a.devices.fail("照片读取失败，请重拍");a.toast("照片读取失败，请重拍");}finally{file.delete();}
    }
    void confirm(){
        String command=edit.getText().toString().trim().replace(" ","");
        if(attachedName.isEmpty()&&picture.isEmpty()&&command.matches("(?i)(请|帮我)?(打开|启动)(?:本机终端|终端|Termux)[。！!]?")){
            edit.setText("");save();a.terminal.open();return;
        }
        if(edit.getText().toString().trim().isEmpty()&&picture.isEmpty()&&attachedName.isEmpty()){a.toast("请输入内容、选图或附加文件");return;}
        if(a.link==null||a.link.live==null){unsent("连接断开 · 未发送");return;}
        if(!a.link.allowed){unsent("电脑暂停接收 · 未发送");return;}
        if(picture.isEmpty()&&!failed.contains("核对")&&!failed.contains("停止")){queue(null);return;}
        if(picture.isEmpty()){
            new AlertDialog.Builder(a).setTitle("确认重新发送？").setMessage("原消息可能已送达。请先核对聊天记录，以免重复发送。")
                .setNegativeButton("取消",null).setPositiveButton("重新发送",(d,i)->queue(null)).show();return;
        }
        new AlertDialog.Builder(a).setTitle("发送照片给 Codex？")
            .setMessage("照片和文字将通过配对电脑提交。")
            .setNegativeButton("取消",null).setPositiveButton("发送",(d,i)->queue(null)).show();
    }
    void unsent(String reason){
        final String path=attachedName,body=attachedBody;
        final String targetTid=tid,text=edit.getText().toString(),pic=picture;
        io.execute(()->{
            try{
                saveDraft(a,targetTid,text,pic,reason,path,body);
                a.runOnUiThread(()->{if(!a.isDestroyed()&&tid.equals(targetTid)&&text.contentEquals(edit.getText()))load();});
            }catch(Exception e){a.runOnUiThread(()->{if(!a.isDestroyed())a.toast("草稿保存失败");});}
        });
    }
    void queue(String recording){
        String rawText=edit.getText().toString();
        if(recording==null&&!attachedName.isEmpty()){
            String header="[手机文件: "+attachedName+"]\n```\n";
            int room=7800-rawText.length()-header.length()-10;
            if(attachedBody.length()>room){a.toast("文件太长，无法完整发送。请缩短文本或让 Codex 读取工作区文件。");return;}
            String body=attachedBody;
            rawText=(rawText.isEmpty()?"请查看以下手机文件：":rawText)+"\n\n"+header+body+"\n```";

        }
        final String targetTid=tid,text=rawText,pic=picture,path=attachedName,body=attachedBody;
        note.setText("待发送 · 正在保存");sendButton.setEnabled(false);sendButton.setAlpha(0.6f);sendButton.setText("发送中…");
        io.execute(()->{
            try{
                final String mid;
                synchronized(Composer.class){
                    if(Outbox.pending(a,targetTid).has("id")){
                        a.runOnUiThread(()->{if(!a.isDestroyed()){a.toast("仅此对话正在处理，点停止可取消");load();}});
                        return;
                    }
                    if(recording==null)saveDraft(a,targetTid,text,pic,"");
                    JSONObject q=new JSONObject().put("thread",targetTid).put("id",UUID.randomUUID().toString())
                        .put("text",text).put("image",pic)
                        .put("kind",recording!=null?"voice":Outbox.fresh(targetTid)?"new":"message")
                        .put("phoneTools",4).put("appApi",1).put("fullPC",recording==null&&ChatAccess.pc(targetTid))
                        .put("time",System.currentTimeMillis()).put("status",recording==null?"正在发送…":"准备转写…");
                    if(recording!=null)q.put("audio",recording).put("path",path).put("body",body);
                    write(a,Outbox.key(targetTid),q);
                    mid=q.getString("id");
                    handler.postDelayed(()->checkDelivery(targetTid,mid),15000);
                }
                a.runOnUiThread(()->{
                    if(a.isDestroyed())return;
                    a.streams.remove(targetTid);if(tid.equals(targetTid))load();if(a.link!=null)a.link.queued(targetTid);
                });
            }catch(Exception e){
                a.runOnUiThread(()->{if(!a.isDestroyed()){sendButton.setEnabled(true);sendButton.setAlpha(1f);sendButton.setText("发送");a.toast("保存失败");}});
            }
        });
    }
    void checkDelivery(String id,String mid){
        io.execute(()->{
            try{
                synchronized(Composer.class){
                    JSONObject q=Outbox.pending(a,id);
                    if(!mid.equals(q.optString("id"))||q.optBoolean("ack"))return;
                    if(a.link!=null)a.link.cancelWait(mid);
                    Outbox.fail(a,q,"未确认送达 · 重试前请核对");
                }
                a.runOnUiThread(()->{
                    if(!a.isDestroyed()&&here()&&tid.equals(id))load();
                    else if(!a.isDestroyed()&&a.mode.equals("home"))a.reload();
                });
            }catch(Exception ignored){}
        });
    }
    void voice(){
        if(!a.devices.remote()&&(a.link==null||a.link.live==null||!a.link.allowed)){
            a.toast("请先连接电脑，再录音转写");return;
        }
        if(!edit.isEnabled()&&!"microphone".equals(a.devices.action()))return;
        if(a.checkSelfPermission("android.permission.RECORD_AUDIO")!=PackageManager.PERMISSION_GRANTED){
            a.explain("录制语音后可先试听，确认后交给配对电脑转写。",new String[]{"android.permission.RECORD_AUDIO"},45);return;
        }
        new AlertDialog.Builder(a).setTitle("录制语音").setMessage("最多 25 秒。录音后可试听，转写由电脑离线完成。")
            .setNegativeButton("取消",(d,i)->a.devices.fail("已取消录音")).setOnCancelListener(d->a.devices.fail("已取消录音"))
            .setPositiveButton("开始录音",(d,i)->begin()).show();
    }
    void begin(){
        try{
            recorder=new MediaRecorder();recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(16000);recorder.setAudioEncodingBitRate(48000);recorder.setOutputFile(audio.getAbsolutePath());
            recorder.prepare();recorder.start();started=SystemClock.elapsedRealtime();
            dialog=new AlertDialog.Builder(a).setTitle("正在录音 · 最长 25 秒").setCancelable(false)
                .setNegativeButton("取消",(d,i)->finishRecording(false)).setPositiveButton("停止",(d,i)->finishRecording(true)).show();
            handler.postDelayed(stop,25000);
        }catch(Exception e){finishRecording(false);a.devices.fail("录音失败");a.toast("请检查麦克风权限或是否被占用");}
    }
    void finishRecording(boolean use){
        handler.removeCallbacks(stop);
        if(recorder==null)return;
        try{recorder.stop();}catch(Exception e){use=false;a.toast("录音过短或录制失败");}
        recorder.release();recorder=null;if(dialog!=null){dialog.dismiss();dialog=null;}
        if(!use){audio.delete();a.devices.fail("录音已取消或过短");return;}
        long secs=Math.max(1,(SystemClock.elapsedRealtime()-started)/1000);
        boolean request=a.devices.remote();
        dialog=new AlertDialog.Builder(a).setTitle("已录制 "+secs+" 秒").setMessage(request?"确认后录音由电脑离线转写，文字会发送给 Codex。":"转写后会填入输入框，确认文字后再发送。")
            .setNegativeButton("丢弃",(d,i)->a.devices.fail("已取消录音")).setNeutralButton("试听",null)
            .setOnCancelListener(d->a.devices.fail("已取消录音"))
            .setPositiveButton(request?"转写并发送":"转成文字",(d,i)->{try{
                String data=Base64.encodeToString(Files.readAllBytes(audio.toPath()),2);
                if(request)a.devices.finish(data,null);else queue(data);
            }catch(Exception e){a.devices.fail("读取录音失败");a.toast("读取录音失败");}})
            .setOnDismissListener(d->{releasePlayer();audio.delete();}).show();
        dialog.getButton(-3).setOnClickListener(v->{try{
            releasePlayer();player=new MediaPlayer();player.setDataSource(audio.getAbsolutePath());player.prepare();player.start();
        }catch(Exception e){a.toast("试听失败");}});
    }
    void releasePlayer(){if(player!=null){player.release();player=null;}}
    void pause(){if(here())save();if(recorder!=null)finishRecording(false);if(dialog!=null){dialog.dismiss();dialog=null;}releasePlayer();}
}
