package local.suixing.codex;

import android.app.*;
import android.graphics.*;
import android.util.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.UUID;
import org.json.*;

final class ChatMedia {
    private static final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(5*1024*1024){
        protected int sizeOf(String key,Bitmap b){return b.getByteCount();}
    };
    static void trim(){cache.evictAll();}
    static void bind(Main a,LinearLayout holder,String chat,JSONObject m){
        holder.removeAllViews();
        String turn=m.optString("turn");
        JSONArray refs=m.optJSONArray("refs");
        if(refs==null){
            if(m.has("photos"))holder.addView(a.text("照片 · 本机没有这张图片的副本",13,Main.sub,false));
            return;
        }
        for(int i=0;i<refs.length();i++){
            String ref=refs.optString(i),key=chat+":"+turn+":"+ref;
            ImageView view=new ImageView(a);
            view.setBackground(a.pill(Main.mint,14));view.setScaleType(ImageView.ScaleType.FIT_CENTER);
            view.setContentDescription("查看照片");view.setTag(key);
            holder.addView(view,new LinearLayout.LayoutParams(-1,a.dp(190)));
            a.gap(holder,6);
            view.setOnClickListener(v->open(a,chat,turn,ref,key));
            Bitmap old=cache.get(key);
            if(old!=null){view.setImageBitmap(old);continue;}
            a.composer.io.execute(()->{
                if(cache.get(key)==null)try{
                    byte[] jpg=a.store.photo(chat,turn,ref);
                    BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=2;
                    Bitmap thumb=BitmapFactory.decodeByteArray(jpg,0,jpg.length,options);
                    if(thumb!=null)cache.put(key,thumb);
                }catch(Exception ignored){}
                a.runOnUiThread(()->{
                    if(a.isDestroyed()||view.getParent()!=holder)return;
                    Bitmap thumb=cache.get(key);
                    if(thumb!=null)view.setImageBitmap(thumb);
                    else view.setImageResource(android.R.drawable.ic_dialog_alert);
                });
            });
        }
    }
    static void open(Main a,String chat,String turn,String ref,String key){
        a.composer.io.execute(()->{
            try{
                byte[] jpg=a.store.photo(chat,turn,ref);
                Bitmap bmp=BitmapFactory.decodeByteArray(jpg,0,jpg.length);
                if(bmp==null)throw new IOException();
                a.runOnUiThread(()->{
                    if(a.isDestroyed()||!a.foreground||!chat.equals(a.opened))return;
                    Dialog d=new Dialog(a,android.R.style.Theme_Material_NoActionBar_Fullscreen);
                    LinearLayout page=a.box(false);page.setBackgroundColor(0xff101c1d);a.pad(page,12,14);
                    LinearLayout bar=a.box(true);bar.addView(a.button("‹ 返回",v->d.dismiss()));
                    TextView meta=a.text(bmp.getWidth()+" × "+bmp.getHeight(),13,Main.white,false);
                    meta.setGravity(Gravity.CENTER);a.flex(bar,meta);
                    bar.addView(a.button("移除副本",v->new AlertDialog.Builder(a).setMessage("移除这张照片的手机副本？聊天文字和已发出的消息不受影响。")
                        .setNegativeButton("取消",null).setPositiveButton("移除",(dlg,i)->{
                            a.store.db.delete("pictures","chat=? AND turn=? AND ref=?",new String[]{chat,turn,ref});
                            cache.remove(key);d.dismiss();
                            if(a.composer.here()&&chat.equals(a.opened))a.detail(a.current,true);
                        }).show()));
                    page.addView(bar);a.flex(page,new Zoom(a,bmp));
                    LinearLayout actions=a.box(true);
                    a.flex(actions,a.button("保存到工作区",v->a.devices.withStorage(()->save(a,jpg))));
                    a.gap(actions,8);
                    a.flex(actions,a.button("再次引用",v->{
                        if(!a.composer.here()||!chat.equals(a.opened)||!a.composer.edit.isEnabled()||!a.composer.picture.isEmpty()){
                            a.toast("请等待当前回复，或先移除草稿中的照片");return;
                        }
                        a.composer.picture=Base64.encodeToString(jpg,Base64.NO_WRAP);
                        a.composer.showImage();a.composer.save();d.dismiss();a.toast("已放入草稿");
                    }));
                    page.addView(actions);d.setContentView(page);d.show();
                });
            }catch(Exception e){a.runOnUiThread(()->a.toast("无法读取本机图片"));}
        });
    }
    static void save(Main a,byte[] jpg){
        a.composer.io.execute(()->{
            try{
                File dir=PhoneRuntime.project(a);
                if(Files.isSymbolicLink(dir.toPath()))throw new IOException();
                Files.createDirectories(dir.toPath());
                String name="photo-"+UUID.randomUUID().toString().substring(0,10)+".jpg";
                Files.write(new File(dir,name).toPath(),jpg,StandardOpenOption.CREATE_NEW);
                a.runOnUiThread(()->a.toast("已保存至 CodexWork/"+name));
            }catch(Exception e){a.runOnUiThread(()->a.toast("未能保存到工作区"));}
        });
    }
    static final class Zoom extends View {
        final Bitmap image;
        float factor=1,dx,dy,lastX,lastY;
        final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        final ScaleGestureDetector pinch;
        Zoom(Main a,Bitmap b){
            super(a);image=b;setContentDescription("双指缩放，拖动查看");
            pinch=new ScaleGestureDetector(a,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                public boolean onScale(ScaleGestureDetector d){
                    factor=Math.max(1,Math.min(6,factor*d.getScaleFactor()));invalidate();return true;
                }
            });
        }
        public boolean onTouchEvent(MotionEvent e){
            pinch.onTouchEvent(e);
            if(e.getActionMasked()==MotionEvent.ACTION_MOVE&&e.getPointerCount()==1){
                dx+=e.getX()-lastX;dy+=e.getY()-lastY;invalidate();
            }
            lastX=e.getX();lastY=e.getY();return true;
        }
        protected void onDraw(Canvas c){
            float w=getWidth(),h=getHeight(),s=factor*Math.min(w/image.getWidth(),h/image.getHeight());
            float x=Math.max(0,(s*image.getWidth()-w)/2),y=Math.max(0,(s*image.getHeight()-h)/2);
            dx=Math.max(-x,Math.min(x,dx));dy=Math.max(-y,Math.min(y,dy));
            c.translate(w/2+dx,h/2+dy);c.scale(s,s);
            c.drawBitmap(image,-image.getWidth()/2f,-image.getHeight()/2f,paint);
        }
    }
}