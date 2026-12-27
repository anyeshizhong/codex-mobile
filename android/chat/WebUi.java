package local.suixing.codex;

import android.app.AlertDialog;
import android.content.*;
import android.net.Uri;
import android.util.Base64;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.json.*;

/** Only the packaged page receives a port. Preview frames have opaque origins. */
final class WebUi {
    static final String ORIGIN="https://ui.suixing.invalid";
    final Main a;
    final ListView fallback;
    final WebView view;
    final String chat;
    WebMessagePort port;
    boolean closed,ready;
    JSONArray rows;
    int rev;
    String lastHome="",lastLive="",lastImage="";
    volatile int session;
    int running=-1;
    boolean busy;
    AlertDialog dialog;
    WebPolicy.Preview active;
    final CanvasShelf shelf;
    final Hardware hardware;
    JSONArray deferred;
    final Map<View,Integer> hidden=new IdentityHashMap<>();
    boolean full,reloadAfterClose;
    void releasePage(){
        if(closed||a.foreground||hardware.systemPrompt())return;
        close();a.ui=null;a.released=true;
        a.generation++;
        a.list.setAdapter(null);
        rows=deferred=null;
        a.all=new ArrayList<>();a.filtered.clear();
    }
    private boolean desk;
    private int previousBars;
    private final BroadcastReceiver power=new BroadcastReceiver(){
        public void onReceive(Context context,Intent intent){desk(false);}
    };
    void desk(boolean on){
        if(on==desk)return;
        Window window=a.getWindow();
        View decor=window.getDecorView();
        if(on){
            if(!full||!a.foreground||!a.getSystemService(android.os.BatteryManager.class).isCharging()){
                a.toast("请接通电源后再开启常亮");return;
            }
            try{a.registerReceiver(power,new IntentFilter(Intent.ACTION_POWER_DISCONNECTED));}
            catch(RuntimeException unavailable){a.toast("暂时无法开启常亮");return;}
            previousBars=decor.getSystemUiVisibility();
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            decor.setSystemUiVisibility(previousBars|View.SYSTEM_UI_FLAG_FULLSCREEN|
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }else{
            a.unregisterReceiver(power);
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            decor.setSystemUiVisibility(previousBars);
        }
        desk=on;send("desk","on",on);
    }
    void fullscreen(boolean on){
        if(!on)desk(false);
        if(full==on)return;
        full=on;
        if(on){
            ((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(a.root.getWindowToken(),0);
            a.root.requestFocus();
            for(int j=0;j<a.root.getChildCount();j++){
                View other=a.root.getChildAt(j);
                if(other!=view&&other.getVisibility()!=View.GONE){
                    hidden.put(other,other.getVisibility());other.setVisibility(View.GONE);
                }
            }
        }else{
            for(Map.Entry<View,Integer> entry:hidden.entrySet())entry.getKey().setVisibility(entry.getValue());
            hidden.clear();
        }
        a.pad(a.root,on?0:16,0);
        if(!on&&reloadAfterClose&&!closed){
            reloadAfterClose=false;deferred=null;a.reload();
        }else if(!on&&deferred!=null&&!closed){
            JSONArray next=deferred;deferred=null;history(next);
        }
    }
    boolean back(){
        if(!full)return false;
        send("back");return true;
    }
    static WebUi mount(Main a,String chat){
        WebUi ui=null;
        try{
            ui=new WebUi(a,chat);
            ui.load();
            return ui;
        }catch(RuntimeException|LinkageError|IOException ex){
            if(ui!=null)ui.close();
            return null;
        }
    }
    WebUi(Main a,String chat){
        this.a=a;this.chat=chat;fallback=a.list;
        shelf=new CanvasShelf(this);hardware=new Hardware(this);
        view=new WebView(a);
        view.setBackgroundColor(Main.bg);
        a.flex(a.root,view);
        view.setVisibility(View.GONE);
    }
    String resource(String name)throws IOException{
        try(InputStream input=a.getResources().openRawResource(a.getResources().getIdentifier(name,"raw",a.getPackageName()));
            ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];int n;
            while((n=input.read(buf))!=-1)out.write(buf,0,n);
            return out.toString("UTF-8");
        }
    }
    void load()throws IOException{
        WebSettings s=view.getSettings();
        s.setAllowFileAccess(false);s.setAllowContentAccess(false);
        s.setGeolocationEnabled(false);s.setBlockNetworkLoads(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);s.setJavaScriptEnabled(true);
        s.setSupportMultipleWindows(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view,false);
        view.setWebViewClient(new WebViewClient(){
            public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
                return new WebResourceResponse("text/plain","utf-8",new ByteArrayInputStream(new byte[0]));
            }
            public void onPageFinished(WebView v,String url){
                if(closed||port!=null||!(ORIGIN+"/").equals(url))return;
                try{
                    WebMessagePort[] pair=v.createWebMessageChannel();
                    port=pair[0];
                    port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){
                        public void onMessage(WebMessagePort p,WebMessage m){
                            if(closed||p!=port)return;
                            try{receive(new JSONObject(m.getData()));}
                            catch(Exception ex){a.toast("操作未完成，请重新打开对话");}
                        }
                    });
                    v.postWebMessage(new WebMessage("init",new WebMessagePort[]{pair[1]}),Uri.parse(ORIGIN));
                }catch(RuntimeException ex){fail();}
            }
            public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){fail();return true;}
        });
        view.loadDataWithBaseURL(ORIGIN+"/",resource("conversation"),"text/html","UTF-8",null);
        view.postDelayed(()->{if(!closed&&!ready)fail();},6000);
    }
    void fail(){
        if(closed)return;
        close();a.ui=null;a.useWeb=false;
        if(chat==null){a.emptyHome();a.filter();}
        else a.detail(a.current,true);
        a.toast("网页暂时不可用，已切回文字视图");
    }
    void close(){
        if(closed)return;
        closed=true;stop();fullscreen(false);
        if(port!=null)try{port.close();}catch(RuntimeException ignored){}
        a.root.removeView(view);view.destroy();
        fallback.setVisibility(View.VISIBLE);
    }
    void pause(){
        if(closed)return;
        if(hardware.systemPrompt()){hardware.disconnect();desk(false);view.onPause();return;}
        stop();shelf.hide();send("pause");fullscreen(false);view.onPause();
    }
    void stop(){
        session++;hardware.stop();desk(false);JobSlot.cancel(this);shelf.stop();running=-1;active=null;busy=false;
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }
    void send(String kind,Object... values){
        if(closed||!ready)return;
        try{
            JSONObject packet=new JSONObject().put("kind",kind).put("rev",rev);
            for(int i=0;i<values.length;i+=2)packet.put((String)values[i],values[i+1]);
            port.postMessage(new WebMessage(packet.toString()));
        }catch(Exception ex){view.post(this::fail);}
    }
    void home(){
        if(!ready||chat!=null)return;
        JSONArray data=new JSONArray();
        for(JSONObject h:a.filtered){
            String flag=h.optString("flag");
            data.put(new JSONArray().put(h.optString("title")).put(h.optString("preview"))
                .put(flag.isEmpty()?(h.optBoolean("busy")?"正在回复":h.optString("project")):flag)
                .put(a.time(h.optLong("time"))));
        }
        String sig=a.all.size()+":"+data;
        if(sig.equals(lastHome))return;
        lastHome=sig;rev++;
        send("home","items",data,"empty",a.all.isEmpty()?"点「＋ 新对话」开始":"没有匹配的会话");
    }
    void history(JSONArray messages){
        if(full){deferred=messages;return;}
        rows=messages;rev++;stop();
        if(ready)page(rows.length(),true);
    }
    void page(int end,boolean reset){
        if(rows==null||end>rows.length()||end<0)return;
        JSONArray data=new JSONArray();
        int start=end,chars=0;
        try{
            while(start>0&&end-start<24&&chars<120000)chars+=rows.getJSONObject(--start).optString("text").length();
            for(int i=start;i<end;i++){
                JSONObject m=rows.getJSONObject(i);
                boolean user="u".equals(m.optString("role"));
                String text=m.optString("text");
                JSONObject item=new JSONObject().put("i",i).put("user",user).put("text",text)
                    .put("time",a.time(m.optLong("time"))).put("checks",m.optString("checks"))
                    .put("photos",m.optInt("photos")).put("count",m.has("refs")?m.getJSONArray("refs").length():0);
                if(!user){
                    WebPolicy.Preview demo=new WebPolicy.Preview(text);
                    if(!demo.html.isEmpty())item.put("page",demo.page).put("backend",demo.backend);
                }
                data.put(item);
            }
            send("history","runtime",PhoneRuntime.full(a),"items",data,"start",start,"reset",reset,"fresh",Outbox.fresh(chat));
        }catch(Exception e){fail();}
    }
    static String shown(TextView t){return t.getVisibility()==View.VISIBLE?t.getText().toString():"";}
    void live(boolean follow){
        if(!ready||chat==null||a.liveReply==null)return;
        String image=a.pendingPicture.getVisibility()==View.VISIBLE?a.composer.picture:"";
        if(!image.equals(lastImage)){lastImage=image;send("image","data",image);}
        JSONArray fields=new JSONArray().put(shown(a.liveUser)).put(shown(a.liveChecks))
            .put(a.rawStream.isEmpty()?shown(a.liveReply):a.rawStream).put(a.failureActions.getVisibility()==View.VISIBLE);
        String next=fields.toString();
        if(!follow&&lastLive.equals(next))return;
        lastLive=next;send("live","fields",fields,"follow",follow);
    }
    void receive(JSONObject msg)throws Exception{
        String op=msg.optString("op");
        if("ready".equals(op)&&!ready){
            ready=true;
            fallback.setVisibility(View.GONE);view.setVisibility(View.VISIBLE);
            if(chat==null)home();
            else {if(rows!=null){fallback.setAdapter(null);page(rows.length(),true);}live(true);}
            a.openDrive();return;
        }
        if(!ready)return;
        int i=msg.optInt("i",-1);
        if("hardware".equals(op)){hardware.handle(msg);return;}
        if("desk".equals(op)){desk(msg.optBoolean("on"));return;}
        if("stop".equals(op)){stop();return;}
        if("layer".equals(op)){
            if(!msg.optBoolean("on")){shelf.hide();fullscreen(false);}
            else if(a.foreground)fullscreen(true);
            return;
        }
        if(a.foreground&&shelf.visible){
            if("create".equals(op)){a.createTool();return;}
            if("favorite".equals(op)){shelf.togglePin(msg.optString("key"));return;}
            if("external".equals(op)||"serial".equals(op)){shelf.hardware(op);return;}
            if("meter".equals(op)){shelf.monitor();return;}
            if("camera".equals(op)){Browser.cameraSheet(a);return;}
            if("entry".equals(op)){shelf.entry(msg.optString("key"),msg.optBoolean("manage"));return;}
        }
        if(!shelf.visible&&rev!=msg.optInt("rev",-1))return;
        if(a.foreground){
            if("call".equals(op)){call(i,msg);return;}
            if("checkpoint".equals(op)){
                if(i==running&&session==msg.optInt("session",-1))shelf.checkpoint(msg.optJSONObject("state"));
                return;
            }
            if("start".equals(op)&&i==CanvasShelf.SAMPLE&&(shelf.visible||
                (chat!=null&&Outbox.fresh(chat)&&rows!=null&&rows.length()==0))){shelf.sample();return;}
            if("pin".equals(op)&&!shelf.visible){shelf.pin(i,msg.optString("title","新画布"),msg.optJSONObject("state"));return;}
        }
        if(shelf.visible)return;
        if(chat==null){
            if(a.foreground&&"open".equals(op)&&i>=0&&i<a.filtered.size())a.detail(a.filtered.get(i),false);
            return;
        }
        if("more".equals(op)){page(i,false);return;}
        JSONObject m=rows==null?null:rows.optJSONObject(i);
        if("thumb".equals(op)&&m!=null){photo(m,i,msg.getInt("j"),false);return;}
        if(!a.foreground||!chat.equals(a.opened))return;
        if("edit".equals(op)||"discard".equals(op)){
            if(a.failureActions.getVisibility()==View.VISIBLE)a.failureActions.getChildAt("edit".equals(op)?0:2).performClick();
        }else if("picture".equals(op))a.pendingPicture.performClick();
        else if(m!=null){
            String text=m.optString("text");
            if("photo".equals(op))photo(m,i,msg.getInt("j"),true);
            if("copy".equals(op)){
                int part=msg.optInt("part",-1);
                if(part>=0){
                    java.util.regex.Matcher f=WebPolicy.FENCE.matcher(text);
                    while(part-->=0)if(!f.find())return;
                    text=f.group(2);
                }
                ((ClipboardManager)a.getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Codex",text));
                a.toast("已复制");
            }
            if("start".equals(op)&&"a".equals(m.optString("role"))){
                WebPolicy.Preview demo=new WebPolicy.Preview(text);
                if(!demo.html.isEmpty())
                    requestRun(i,demo,()->{
                        hardware.title="本次对话中的临时应用";
                        send("start","i",i,"html",demo.html,"session",session);
                    });
            }
        }
    }
    void photo(JSONObject m,int i,int j,boolean open)throws Exception{
        String ref=m.getJSONArray("refs").getString(j),turn=m.getString("turn");
        if(open){ChatMedia.open(a,chat,turn,ref,chat+":"+turn+":"+ref);return;}
        int ticket=rev;
        a.composer.io.execute(()->{
            try{
                String data=Base64.encodeToString(a.store.photo(chat,turn,ref),Base64.NO_WRAP);
                a.runOnUiThread(()->{if(ticket==rev)send("thumb","i",i,"j",j,"data",data);});
            }catch(Exception ignored){}
        });
    }
    void requestRun(int i,WebPolicy.Preview demo,Runnable show){
        stop();
        if(!demo.python.isEmpty()&&!PhoneRuntime.full(a)){a.toast("此应用需要完整版");return;}
        if(demo.python.isEmpty()){start(i,demo);show.run();return;}
        try{
            if(!PhoneRun.valid(new JSONObject().put("language","python").put("code",demo.python.replace("\r\n","\n")))){
                a.toast("代码包含不可见控制字符，无法运行");return;
            }
        }catch(JSONException invalid){return;}
        int ticket=session;
        dialog=new AlertDialog.Builder(a).setTitle("在手机上运行这个演示？")
            .setMessage("仅信任来源时允许。此 Python 代码具有随行的文件和网络权限，每次交互都可能再次运行。停止演示或离开页面后失效。\n\n"+demo.python)
            .setPositiveButton("运行本次演示",(d,w)->{
                if(!closed&&a.foreground&&session==ticket){start(i,demo);show.run();}
            }).setNegativeButton("取消",null).show();
        dialog.getButton(-1).setFilterTouchesWhenObscured(true);
    }
    void start(int i,WebPolicy.Preview demo){
        stop();active=demo;running=i;
        ((android.view.inputmethod.InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE))
            .hideSoftInputFromWindow(a.root.getWindowToken(),0);
    }
    void call(int i,JSONObject msg)throws Exception{
        int ticket=session;
        if(active==null||active.python.isEmpty()||i!=running||ticket!=msg.getInt("session"))return;
        String input=msg.getString("input");
        int request=msg.getInt("request");
        if(!PhoneRuntime.full(a)){
            send("result","session",ticket,"request",request,"error","兼容版不支持 Python 计算");return;
        }
        if(busy||input.getBytes("UTF-8").length>4096){
            send("result","session",ticket,"request",request,"error","请稍后再试，输入上限为 4 KB");return;
        }
        String code=WebPolicy.calculation(active.python,input);
        busy=true;
        if(!JobSlot.offer(this,()->{
            String json=null;
            try{
                PhoneRuntime.Output result=PhoneRuntime.run(a,"python",code,()->session==ticket,true);
                if(result.status==0)json=result.text;
            }catch(Exception ignored){}
            final String output=json;
            a.runOnUiThread(()->{
                if(session!=ticket)return;
                busy=false;
                send("result","session",ticket,"request",request,"output",output);
            });
        })){
            busy=false;send("result","session",ticket,"request",request,"error","手机正在计算，请稍后重试");
        }
    }
}