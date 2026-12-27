package local.suixing.codex;
import android.bluetooth.*;
import android.content.*;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import javax.crypto.spec.SecretKeySpec;
import org.json.*;

class Link {
    static final int PORT=38473;
    static final UUID UUID_BT=UUID.fromString("320cefc2-0738-481d-971c-89933ab05f68");
    final Context ctx;
    final Store store;
    Main screen;
    final Map<String,JSONObject> waiting=new LinkedHashMap<>();
    void post(java.util.function.Consumer<Main> work){
        SyncService.main.post(()->{
            Main ui=screen;
            if(active&&ui!=null&&!ui.isDestroyed()&&ui.link==this)work.accept(ui);
        });
    }
    void deliver(String via,JSONObject answer,boolean refresh){
        SyncService.main.post(()->{
            if(!active)return;
            Main ui=screen;
            if(answer!=null){
                String id=answer.optString("id");
                if(answer.has("device"))waiting.put(id,answer);
                else waiting.remove(id);
                if(ui==null||!ui.foreground)SyncService.signal(answer);
            }
            if(ui!=null&&!ui.isDestroyed()&&ui.link==this)ui.packet(via,answer,refresh);
        });
    }
    void prompt(Main ui){
        if(!ui.foreground||!allowed||live==null||ui.devices.remote())return;
        for(JSONObject a:waiting.values()){
            if(ui.opened.equals(a.optString("thread"))&&ui.composer.here()){
                ui.devices.incoming(a);
                if(ui.devices.remote())return;
            }
        }
    }
    volatile boolean active=true;
    volatile ServerSocket tcp;
    volatile BluetoothServerSocket radio;
    volatile Live live;
    volatile boolean allowed;
    volatile JSONObject owners=new JSONObject();
    final ExecutorService writer=Executors.newSingleThreadExecutor();
    final ExecutorService checks=Executors.newSingleThreadExecutor();
    final Set<Closeable> clients=Collections.newSetFromMap(new ConcurrentHashMap<Closeable,Boolean>());
    final ScheduledExecutorService timers=Executors.newSingleThreadScheduledExecutor();
    static final Object lock=new Object();
    Link(Context c,Store data){ctx=c;store=data;}
    boolean registered;
    final BroadcastReceiver bluetoothState=new BroadcastReceiver(){
        public void onReceive(Context context,Intent intent){
            int state=intent.getIntExtra(BluetoothAdapter.EXTRA_STATE,-1);
            if(state==BluetoothAdapter.STATE_TURNING_OFF||state==BluetoothAdapter.STATE_OFF){
                close(radio);
                for(Closeable c:clients)if(c instanceof BluetoothSocket)close(c);
            }
        }
    };
    void start(){
        new Thread(()->{
            try(ServerSocket s=new ServerSocket()){
                tcp=s;if(!active)return;s.setReuseAddress(true);s.bind(new InetSocketAddress(PORT),4);
                while(active){
                    Socket c=s.accept();c.setSoTimeout(30000);
                    accept(c,c.getInputStream(),c.getOutputStream(),c.getInetAddress().isLoopbackAddress()?"USB":"Wi-Fi");
                }
            }catch(Exception e){if(active)post(ui->ui.report("网络端口不可用，请重新打开应用",false));}
        }).start();
        try{
            ctx.registerReceiver(bluetoothState,new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
            registered=true;
        }catch(SecurityException ignored){}
        new Thread(this::listenBluetooth,"suixing-bt").start();
    }
    void listenBluetooth(){
        BluetoothAdapter a=BluetoothAdapter.getDefaultAdapter();
        if(a==null)return;
        while(active){
            try{
                if((android.os.Build.VERSION.SDK_INT<31||ctx.checkSelfPermission("android.permission.BLUETOOTH_CONNECT")==0)&&a.isEnabled()){
                    try(BluetoothServerSocket s=a.listenUsingRfcommWithServiceRecord("Suixing",UUID_BT)){
                        radio=s;
                        while(active&&a.isEnabled()){
                            BluetoothSocket c=s.accept();
                            try{accept(c,c.getInputStream(),c.getOutputStream(),"蓝牙");}
                            catch(Exception e){close(c);}
                        }
                    }finally{radio=null;}
                }
            }catch(SecurityException denied){if(active)post(ui->ui.radioOff());return;}
            catch(IOException transientError){/* Adapter restart invalidates the RFCOMM listener. */}
            try{Thread.sleep(1500);}catch(InterruptedException e){return;}
        }
    }
    void close(Closeable c){try{if(c!=null)c.close();}catch(Exception ignore){}}
    void stop(){
        active=false;
        if(registered){ctx.unregisterReceiver(bluetoothState);registered=false;}
        close(tcp);close(radio);for(Closeable c:clients)close(c);
        timers.shutdownNow();writer.shutdownNow();checks.shutdownNow();
    }
    void queued(String tid){
        Live conn=live;
        if(active&&conn!=null)writer.execute(()->{
            try{conn.notifyMail(tid);}catch(Exception e){close(conn.socket);}
        });
    }
    void sendDevice(){
        Live conn=live;
        if(active&&conn!=null)writer.execute(()->{
            try{conn.notifyDevice();}catch(Exception e){close(conn.socket);}
        });
    }
    void exchange(JSONObject request)throws Exception{
        Live conn=live;
        if(!active||!allowed||conn==null)throw new IOException();
        writer.execute(()->{
            try{
                if(!active||conn!=live||!allowed)throw new IOException();
                conn.emit(new JSONObject().put("exchange",request));
            }catch(Exception e){
                close(conn.socket);
                post(ui->ui.exchange.interrupted(this));
            }
        });
    }
    void steer(String tid,String mid,String sid,String text){
        Live conn=live;
        if(active&&conn!=null&&allowed)writer.execute(()->{
            try{
                if(conn==live&&allowed)conn.emit(new JSONObject().put("steer",new JSONObject()
                    .put("thread",tid).put("mid",mid).put("id",sid).put("text",text)));
            }catch(Exception e){close(conn.socket);}
        });
    }
    void cancelWait(String id){
        Pair.prefs(ctx).edit().putBoolean("cancel-"+id,true).apply();
        Live conn=live;
        if(active&&conn!=null)writer.execute(()->{
            try{conn.emit(new JSONObject().put("cancelWait",id));}catch(Exception e){close(conn.socket);}
        });
    }
    final class Live {
        final Closeable socket;
        final DataInputStream src;
        final DataOutputStream dst;
        final SecretKeySpec aes;
        final byte[] prefix;
        final String via;
        long tx=1,rx=0;
        volatile long last=System.nanoTime();
        final Set<String> announced=new HashSet<>();
        final Set<String> checked=new LinkedHashSet<>();
        Live(Closeable socket,DataInputStream src,DataOutputStream dst,SecretKeySpec aes,byte[] nonce,byte[] hello,String via){
            this.socket=socket;this.src=src;this.dst=dst;this.aes=aes;this.via=via;
            prefix=ByteBuffer.allocate(64).put(nonce).put(hello,3,32).array();
        }
        byte[] tag(long n){return ByteBuffer.allocate(72).put(prefix).putLong(n).array();}
        synchronized void emit(JSONObject obj)throws Exception{
            byte[] raw=Pair.encrypt(aes,tag(tx),obj.toString().getBytes("UTF-8"));tx+=2;
            dst.writeInt(raw.length);dst.write(raw);dst.flush();
        }
        synchronized void notifyMail(String tid)throws Exception{
            JSONObject pending=Outbox.pending(ctx,tid);
            if(!pending.has("id")||!announced.add(pending.getString("id")))return;
            if("voice".equals(pending.optString("kind"))){pending.remove("text");pending.remove("image");pending.remove("path");pending.remove("body");}
            pending.remove("captures");pending.remove("checkReply");pending.remove("checkSummary");
            for(Iterator<String> keys=pending.keys();keys.hasNext();){String name=keys.next();if(name.startsWith("run-")||name.startsWith("app-"))keys.remove();}
            emit(new JSONObject().put("mail",pending));
        }
        synchronized void notifyDevice()throws Exception{
            JSONObject result;
            try{
                result=Composer.read(ctx,"deviceReply");
            }catch(Exception e){
                new File(ctx.getFilesDir(),"deviceReply").delete();
                return;
            }
            if(!result.has("rid")||!announced.contains(result.optString("mid")))return;
            emit(new JSONObject().put("deviceReply",result));
        }
        void loop()throws Exception{
            synchronized(this){
                synchronized(Link.this){
                    Live old=live;if(old!=null)close(old.socket);
                }
                JSONArray probes=Outbox.probes(ctx);
                for(int i=0;i<probes.length();i++)announced.add(probes.getJSONObject(i).getString("id"));
                JSONObject hello=new JSONObject().put("versions",store.versions()).put("mailbox",probes).put("handoff",1);
                if("USB".equals(via))try{
                    android.net.wifi.WifiManager wifi=(android.net.wifi.WifiManager)ctx.getSystemService(Context.WIFI_SERVICE);
                    int ip=wifi.getConnectionInfo().getIpAddress();
                    if(ip!=0)hello.put("wifi",android.text.format.Formatter.formatIpAddress(ip));
                }catch(Exception ignored){}
                emit(hello);

                for(String k:Pair.prefs(ctx).getAll().keySet())if(k.startsWith("cancel-"))
                    emit(new JSONObject().put("cancelWait",k.substring(7)));
                notifyDevice();
                synchronized(Link.this){if(!active)return;allowed=false;owners=new JSONObject();live=this;}
            }
            ScheduledFuture<?> watchdog=timers.scheduleAtFixedRate(()->{
                if(System.nanoTime()-last>40000000000L)close(socket);
            },15,10,TimeUnit.SECONDS);
            try{
                while(active&&live==this){
                    int n=src.readInt();if(n<28||n>16000000)throw new IOException();
                    byte[] wire=new byte[n];src.readFully(wire);
                    byte[] raw=Pair.decrypt(aes,tag(rx),wire);rx+=2;last=System.nanoTime();
                    JSONObject packet=unpack(raw);
                    if(!active||live!=this)return;
                    JSONObject file=packet.optJSONObject("exchange");
                    if(file!=null)post(ui->{
                        if(active&&live==this)ui.exchange.receive(Link.this,file);
                    });
                    if(packet.has("cancelAck"))Pair.prefs(ctx).edit().remove("cancel-"+packet.optString("cancelAck")).apply();
                    JSONObject steer=packet.optJSONObject("steerAck");
                    if(steer!=null)post(ui->{if(active&&live==this)ui.composer.steerAck(steer);});
                    if(packet.has("deviceAck")){
                        synchronized(Composer.class){
                            if(packet.optString("deviceAck").equals(Composer.read(ctx,"deviceReply").optString("rid")))
                                Composer.write(ctx,"deviceReply",null);
                        }
                    }
                    boolean refresh=packet.has("chats");
                    if(refresh)store.apply(packet);
                    if(packet.has("owners"))owners=packet.getJSONObject("owners");
                    if(packet.has("allow"))allowed=packet.getBoolean("allow");
                    JSONObject hwCall=packet.optJSONObject("hardwareCall");
                    if(hwCall!=null){
                        final String hwId=hwCall.optString("id","");
                        if(!allowed){
                            try{
                                emit(new JSONObject().put("hardwareReply",new JSONObject().put("id",hwId)
                                    .put("ok",false).put("error","电脑未获手机硬件调用授权（请在电脑端勾选允许授权）")));
                            }catch(Exception ignored){}
                        }else{
                            checks.execute(()->{
                                JSONObject hwReply=HardwareService.dispatch(ctx,hwCall);
                                if(active&&live==this&&allowed){
                                    try{emit(new JSONObject().put("hardwareReply",hwReply));}
                                    catch(Exception ignored){}
                                }
                            });
                        }
                    }
                    JSONObject answer=packet.optJSONObject("answer");
                    if(answer!=null&&!Outbox.reply(ctx,store,answer))answer.remove("id");
                    JSONObject req=answer!=null&&answer.has("id")?answer.optJSONObject("device"):null;
                    if(req!=null&&"phone_check".equals(req.optString("action"))&&allowed&&checked.add(req.optString("rid"))){
                        if(checked.size()>128)checked.remove(checked.iterator().next());
                        checks.execute(()->{
                            try{PhoneChecks.handle(Link.this,this,answer,req);}
                            catch(Exception e){
                                android.util.Log.w("Suixing","Phone check interrupted: "+e.getClass().getSimpleName());
                                if(active&&live==this&&allowed)try{
                                    emit(new JSONObject().put("deviceReply",new JSONObject().put("mid",answer.getString("id"))
                                        .put("rid",req.getString("rid")).put("error","本机检查中断，请稍后重试")));
                                }catch(Exception ignored){}
                            }
                        });
                    }
                    if(refresh||answer!=null||packet.has("allow")||packet.has("owners"))
                        deliver(via,answer!=null&&answer.has("id")?answer:null,refresh);
                    emit(new JSONObject().put("ack",rx));
                }
            }finally{
                watchdog.cancel(false);
                synchronized(Link.this){
                    if(live==this){
                        live=null;allowed=false;
                        post(ui->{
                            ui.exchange.interrupted(Link.this);
                            if(live==null)waiting.clear();
                            if(active&&live==null)ui.report("连接断开 · 自动重连中",false);
                        });
                    }
                }
            }
        }
    }
    static JSONObject unpack(byte[] zipped)throws Exception{
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(GZIPInputStream gzip=new GZIPInputStream(new ByteArrayInputStream(zipped))){
            byte[] b=new byte[16384];int n;
            while((n=gzip.read(b))!=-1){buf.write(b,0,n);if(buf.size()>48000000)throw new IOException();}
        }
        return new JSONObject(buf.toString("UTF-8"));
    }
    void accept(Closeable c,InputStream in,OutputStream out,String via){
        if(!active||clients.size()>=3){close(c);return;}
        clients.add(c);
        ScheduledFuture<?> deadline=timers.schedule(()->close(c),100,TimeUnit.SECONDS);
        new Thread(()->{
            boolean authenticated=false;
            try{
                byte[] k=Pair.key(ctx);if(k==null)return;
                SecretKeySpec aes=new SecretKeySpec(k,"AES");
                DataInputStream src=new DataInputStream(new BufferedInputStream(in));
                DataOutputStream dst=new DataOutputStream(new BufferedOutputStream(out));
                byte[] nonce=Pair.bytes(32);dst.write(nonce);dst.flush();
                byte[] hello=read(src,aes,nonce,0,100);
                if(hello.length==35&&hello[0]==83&&hello[1]==88&&hello[2]==51){
                    deadline.cancel(false);
                    authenticated=true;
                    new Live(c,src,dst,aes,nonce,hello,via).loop();
                    return;
                }
                boolean v2=Arrays.equals(hello,new byte[]{83,88,50});
                if(!v2&&!Arrays.equals(hello,new byte[]{83,88,49}))return;
                authenticated=true;
                synchronized(lock){
                    if(!active||!Arrays.equals(k,Pair.key(ctx)))return;
                    post(ui->ui.report(via+" · 正在同步…",false));
                    JSONObject manifest=store.versions();
                    if(v2){
                        JSONObject pending=Composer.read(ctx,"pending");
                        if("voice".equals(pending.optString("kind"))){pending.remove("text");pending.remove("image");pending.remove("path");pending.remove("body");}
                        manifest=new JSONObject().put("versions",manifest).put("mail",pending);
                    }
                    send(dst,aes,nonce,1,manifest.toString());
                    byte[] zipped=read(src,aes,nonce,2,16000000);
                    JSONObject delta=unpack(zipped);
                    if(!active||!Arrays.equals(k,Pair.key(ctx)))return;
                    store.apply(delta);
                    JSONObject answer=delta.optJSONObject("answer");
                    if(answer!=null)Outbox.reply(ctx,store,answer);
                    if(answer!=null)post(ui->ui.packet(via,answer,true));
                    int n=delta.getJSONArray("chats").length();
                    send(dst,aes,nonce,3,"OK");
                    boolean changed=n>0||delta.getJSONArray("drop").length()>0;
                    post(ui->ui.report(via+" · "+(n==0?"已是最新":"已更新 "+n+" 个会话"),changed));
                }
            }catch(Exception e){if(authenticated)post(ui->{
                if(live==null)waiting.clear();
                            if(active&&live==null)ui.report("连接断开 · 自动重连中",false);
            });}
            finally{deadline.cancel(false);clients.remove(c);close(c);}
        }).start();
    }
    static byte[] aad(byte[] nonce,int seq){byte[] b=Arrays.copyOf(nonce,33);b[32]=(byte)seq;return b;}
    static void send(DataOutputStream d,SecretKeySpec k,byte[] nonce,int seq,String text)throws Exception{
        byte[] raw=Pair.encrypt(k,aad(nonce,seq),text.getBytes("UTF-8"));
        d.writeInt(raw.length);d.write(raw);d.flush();
    }
    static byte[] read(DataInputStream d,SecretKeySpec k,byte[] nonce,int seq,int max)throws Exception{
        int n=d.readInt();if(n<28||n>max)throw new IOException();
        byte[] raw=new byte[n];d.readFully(raw);return Pair.decrypt(k,aad(nonce,seq),raw);
    }
}
