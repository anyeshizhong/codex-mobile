package local.suixing.codex;

import android.app.*;
import android.content.*;
import android.hardware.usb.*;
import android.os.*;
import android.util.Base64;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;

/** Only the native host can grant access. Every callback belongs to one displayed app. */
final class Hardware {
    static final int FILES=-5, SERIAL=-6, SAVED=-4;
    static final ExecutorService FILE_IO=Executors.newSingleThreadExecutor();
    static final ExecutorService PORT_IO=Executors.newSingleThreadExecutor();
    final WebUi ui;
    final Main a;
    final Handler handler=new Handler(Looper.getMainLooper());
    String grant="",title="";
    boolean busy,picking;
    int pickerRequest;
    SerialLink link;
    BroadcastReceiver receiver;
    Runnable afterResume;
    Hardware(WebUi ui){this.ui=ui;a=ui.a;}

    boolean systemPrompt(){return picking||receiver!=null||afterResume!=null;}
    void resume(){
        Runnable action=afterResume;afterResume=null;
        if(action!=null)action.run();
    }
    void whenVisible(Runnable action){
        if(a.foreground)action.run();else afterResume=action;
    }
    void unregister(){
        if(receiver!=null){a.unregisterReceiver(receiver);receiver=null;}
    }
    void permission(UsbDevice device,Consumer<Boolean> done){
        UsbManager usb=a.getSystemService(UsbManager.class);
        if(systemPrompt()||!a.foreground){done.accept(false);return;}
        if(usb.hasPermission(device)){done.accept(true);return;}
        String action=a.getPackageName()+".usb."+UUID.randomUUID();
        receiver=new BroadcastReceiver(){
            public void onReceive(Context c,Intent intent){
                if(!action.equals(intent.getAction())||this!=receiver)return;
                unregister();
                whenVisible(()->done.accept(usb.hasPermission(device)));
            }
        };
        try{
            IntentFilter filter=new IntentFilter(action);
            if(Build.VERSION.SDK_INT>=33)a.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED);
            else a.registerReceiver(receiver,filter);
            PendingIntent result=PendingIntent.getBroadcast(a,0,new Intent(action).setPackage(a.getPackageName()),
                PendingIntent.FLAG_ONE_SHOT|PendingIntent.FLAG_IMMUTABLE);
            usb.requestPermission(device,result);
        }catch(Exception e){
            try{unregister();}catch(Exception ignored){receiver=null;}
            done.accept(false);
        }
    }
    void disconnect(){
        handler.removeCallbacks(pump);
        SerialLink old=link;link=null;
        if(old!=null)PORT_IO.execute(old::close);
    }
    void stop(){
        disconnect();unregister();afterResume=null;grant="";title="";busy=false;picking=false;
    }
    final Runnable pump=new Runnable(){
        public void run(){
            if(link==null||ui.closed||!a.foreground)return;
            try{
                byte[] bytes=link.drain();
                if(bytes.length>0)ui.send("hardware","session",ui.session,"bytes",Base64.encodeToString(bytes,Base64.NO_WRAP));
                handler.postDelayed(this,32);
            }catch(Exception e){
                disconnect();ui.send("hardware","session",ui.session,"lost",message(e));
            }
        }
    };
    static String message(Exception e){
        if(e instanceof SecurityException)return "DENIED · 权限不足";
        if(e instanceof IOException&&e.getMessage()!=null)return e.getMessage();
        return "操作失败，请检查设备、授权和参数";
    }
    void reply(int ticket,int request,Object result,String error){
        if(ui.closed||ui.session!=ticket)return;
        busy=false;
        if(a.foreground)ui.send("hardware","session",ticket,"request",request,"value",result,"error",error);
    }
    void choose(int request){
        pickerRequest=request;picking=true;
        try{a.startActivityForResult(ExternalFiles.picker(),ExternalFiles.PICK);}
        catch(Exception e){picking=false;reply(ui.session,request,null,"UNSUPPORTED · 系统没有目录选择器");}
    }
    void picked(Intent data){
        if(!picking)return;
        picking=false;int ticket=ui.session,request=pickerRequest;
        whenVisible(()->{
            try{
                ExternalFiles.remember(a,data);grant="";
                reply(ticket,request,true,null);
            }catch(Exception e){reply(ticket,request,null,message(e));}
        });
    }
    void ask(String why,Runnable yes,Runnable no){
        ui.dialog=new AlertDialog.Builder(a).setTitle("授权「"+title+"」？").setMessage(why)
            .setNegativeButton("拒绝",(d,i)->no.run()).setOnCancelListener(d->no.run())
            .setPositiveButton("仅本次打开",(d,i)->{if(a.foreground&&!ui.closed)yes.run();}).show();
        ui.dialog.getButton(-1).setFilterTouchesWhenObscured(true);
    }
    void handle(JSONObject msg){
        int ticket=ui.session,request=msg.optInt("request",-1),app=ui.running;
        if(!a.foreground||!ui.full||ticket!=msg.optInt("session",-1)||app!=msg.optInt("i",0)||request<1)return;
        if(app!=SAVED&&app!=FILES&&app!=SERIAL)return;
        if(busy){ui.send("hardware","session",ticket,"request",request,"error","BUSY · 请等待本次操作结束");return;}
        busy=true;
        Runnable denied=()->reply(ticket,request,null,"DENIED · 未授权");
        try{
            String op=msg.getString("method");
            JSONObject args=msg.getJSONObject("args");
            if(args.toString().length()>8192)throw new IOException("参数过长");
            if(app==FILES&&op.equals("pick")){choose(request);return;}
            if(app==FILES&&op.equals("forget")){
                ExternalFiles.forget(a);grant="";reply(ticket,request,true,null);return;
            }
            if(app!=SERIAL&&(op.equals("list")||op.equals("read"))){
                String tree=ExternalFiles.tree(a),path=args.getString("path");
                if(tree.isEmpty())throw new IOException("DENIED · 请先在「外接文件」选择目录");
                Runnable query=()->{
                    grant=tree;
                    FILE_IO.execute(()->{
                        try{
                            JSONObject result=ExternalFiles.query(a,tree,op,path);
                            handler.post(()->reply(ticket,request,result,null));
                        }catch(Exception e){handler.post(()->reply(ticket,request,null,message(e)));}
                    });
                };
                if(app==FILES||tree.equals(grant))query.run();
                else ask("允许读取「外接文件」已选目录及其子目录的名称和文本？请仅授权可信应用。",query,denied);
                return;
            }
            if(app==FILES)throw new IOException("仅支持只读文件操作");
            if(op.equals("close")){disconnect();reply(ticket,request,true,null);return;}
            if(op.equals("open")){
                if(link!=null)throw new IOException("BUSY · 请先关闭当前串口");
                int baud=SerialLink.baud(args);
                UsbDevice device=SerialLink.find(a);
                Runnable open=()->permission(device,allowed->{
                    if(!allowed){denied.run();return;}
                    PORT_IO.execute(()->{
                        try{
                            if(ticket!=ui.session||!a.foreground)return;
                            SerialLink next=SerialLink.open(a,device.getDeviceId(),baud);
                            handler.post(()->{
                                if(ui.closed||ui.session!=ticket||!a.foreground){PORT_IO.execute(next::close);return;}
                                link=next;reply(ticket,request,true,null);handler.postDelayed(pump,32);
                            });
                        }catch(Exception e){handler.post(()->reply(ticket,request,null,message(e)));}
                    });
                });
                if(app==SERIAL)open.run();
                else ask("允许以 "+baud+" 连接 CH340 并收发数据、控制 DTR/RTS？控制线变化可能使开发板重启。",open,denied);
                return;
            }
            SerialLink current=link;
            if(current==null)throw new IOException("CLOSED · 请先连接串口");
            PORT_IO.execute(()->{
                try{
                    if(ticket!=ui.session||!a.foreground)return;
                    current.command(op,args);
                    handler.post(()->reply(ticket,request,true,null));
                }catch(Exception e){handler.post(()->reply(ticket,request,null,message(e)));}
            });
        }catch(Exception e){reply(ticket,request,null,message(e));}
    }
}
