package local.suixing.codex;
import android.app.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.content.*;
import android.net.wifi.*;
import android.bluetooth.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.*;
import java.util.*;
import java.text.SimpleDateFormat;
import org.json.*;

public class Main extends Activity {
    static final int bg=0xfff3f6f5, ink=0xff152f31, sub=0xff617575, green=0xff006955, mint=0xffd8f4e9, white=0xffffffff;
    volatile boolean foreground;
    volatile int pauseEpoch;
    boolean useWeb=true,released;
    WebUi ui;
    String rawStream="";
    void webLive(){if(ui!=null)ui.live(false);}
    Store store;Link link; Composer composer;DeviceActions devices;
    final Exchange exchange=new Exchange(this);
    LocalTerminal terminal,linux;
    TextView terminalButton;
    LinearLayout root;TextView status,count;EditText search;ListView list;
    List<JSONObject> all=new ArrayList<>(),filtered=new ArrayList<>();
    String mode="home",state="",opened="",query="";
    int generation=0;
    final Map<String,String> streams=new HashMap<>();
    final java.util.concurrent.ExecutorService reloadExec=java.util.concurrent.Executors.newSingleThreadExecutor();
    volatile boolean reloadQueued=false;
    LinearLayout failureActions;
    TextView liveUser,liveChecks,liveReply,chatState,access;
    LinearLayout footer;ImageView pendingPicture;
    static CharSequence formatted(String raw){
        if(raw.isEmpty()||raw.length()>16000)return raw;
        ReplyText reply=new ReplyText(raw);
        SpannableString s=new SpannableString(reply.text.toString());
        for(ReplyText.Range r:reply.ranges){
            Object style=r.code?new android.text.style.TypefaceSpan("monospace"):new android.text.style.StyleSpan(Typeface.BOLD);
            s.setSpan(style,r.start,r.end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return s;
    }
    String owner(){
        if(link==null||link.live==null||!link.allowed)return "";
        return link.owners.optString(opened,"");
    }
    String connectionLabel(){
        if(link==null||link.live==null)return "等待电脑连接";
        if("desktop".equals(owner()))return "电脑主控 · 发送后接手，已有任务继续";
        if(link.allowed&&current!=null&&opened.equals(current.optString("id"))&&current.optBoolean("busy"))
            return "正在回复 · 新消息将排队，可撤回";
        return link.allowed?"已连接 · 可发送":"电脑端仅允许查看";
    }
    void showChecks(String summary){
        liveChecks.setText(summary);
        liveChecks.setVisibility(summary.isEmpty()?View.GONE:View.VISIBLE);
        webLive();
    }
    String progress(String info){
        return liveChecks.getVisibility()==View.VISIBLE&&"正在思考…".equals(info)?"正在整理检查结果…":info;
    }
    void clearPending(){
        if(footer==null)return;
        rawStream="";showChecks("");pendingPicture.setVisibility(View.GONE);
        failureActions.setVisibility(View.GONE);liveUser.setVisibility(View.GONE);liveReply.setVisibility(View.GONE);
        if(Outbox.fresh(opened)){
            liveReply.setText("今天想聊点什么？\n\n第一条消息会在电脑上创建新对话。");
            liveReply.setVisibility(View.VISIBLE);
        }
        webLive();
    }
    void showError(JSONObject q){
        showPending(q);
        liveUser.setVisibility(View.GONE);
        liveReply.setTextIsSelectable(true);
        liveReply.setText("!  "+q.optString("error"));
        liveReply.setTextColor(0xffa13d23);
        failureActions.setVisibility(View.VISIBLE);rawStream="";webLive();
    }
    void showPending(JSONObject q){
        String stream=streams.getOrDefault(q.optString("thread"),"");
        liveReply.setTextIsSelectable(false);
        liveReply.setTextColor(ink);failureActions.setVisibility(View.GONE);
        String body=q.optString("text");
        String pic=q.optString("image");
        pendingPicture.setVisibility(pic.isEmpty()?View.GONE:View.VISIBLE);
        if(!pic.isEmpty()){
            pendingPicture.setImageBitmap(composer.decodeThumb(pic,dp(180)));
            pendingPicture.setOnClickListener(v->composer.preview());
        }
        if("voice".equals(q.optString("kind")))body="语音转文字";
        liveUser.setText(body);liveUser.setVisibility(body.isEmpty()?View.GONE:View.VISIBLE);
        showChecks(PhoneChecks.summary(q));
        liveReply.setVisibility(View.VISIBLE);
        rawStream=stream;
        liveReply.setText(stream.isEmpty()?progress(q.optString("status","等待电脑接收…")):formatted(stream));
        follow();
    }
    void follow(){
        if(ui!=null&&ui.ready){ui.live(true);return;}
        final ListView l=list;
        l.post(()->{if(l==list&&l.getCount()>0)l.setSelection(l.getCount()-1);});
    }
    void packet(String via,JSONObject answer,boolean refresh){
        state=via+" · 实时在线";
        displayState();
        if(answer!=null){
            if(foreground||!answer.has("device"))devices.incoming(answer);
            String id=answer.optString("thread"),phase=answer.optString("state");
            String stream=streams.getOrDefault(id,"");
            stream=answer.has("replace")?answer.optString("replace"):stream+answer.optString("append");
            if(answer.has("stream"))stream=answer.optString("stream");
            boolean terminal=phase.equals("done")||phase.equals("error");
            if(!terminal)streams.put(id,stream);
            if(composer.here()&&opened.equals(id)){
                if(terminal){
                    refresh=true;
                    if(answer.has("turn")&&current!=null)current.remove("rev");
                    if(answer.optBoolean("shared")&&phase.equals("done")&&!"已回复".equals(answer.optString("info")))toast(answer.optString("info"));
                    if(phase.equals("done")&&Outbox.fresh(id)&&answer.has("canonical")){
                        opened=answer.optString("canonical");
                        composer.waiting="";composer.acknowledged=false;
                        composer.edit.setEnabled(true);composer.edit.setHint("给 Codex 发消息");
                        composer.sendButton.setText("发送");
                        displayState();
                    }else{
                        composer.load();
                        if(phase.equals("error"))toast(answer.optString("info"));
                    }
                }else{
                    String info=progress(answer.optString("info"));
                    composer.ack(answer);
                    displayState();
                    boolean atBottom=list.getLastVisiblePosition()>=list.getCount()-1;
                    CharSequence next=stream.isEmpty()?info:formatted(stream);
                    if(!next.equals(liveReply.getText())){
                        liveReply.setText(next);
                        rawStream=stream;
                        if(ui!=null&&ui.ready)webLive();else if(atBottom)follow();
                    }
                }
            }
            if(terminal)streams.remove(id);
        }
        if(refresh)reload();
    }
    void newChat(){newChat("");}
    void newChat(String seed){
        try{
            JSONObject h=new JSONObject().put("id",Outbox.newId()).put("title","新对话").put("project","AI_projects");
            if(!seed.isEmpty())Composer.saveDraft(this,h.getString("id"),seed,"","");
            detail(h,false);
            EditText input=composer.edit;
            if(input.isEnabled()){
                input.requestFocus();
                input.postDelayed(()->{if(input.hasFocus())((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(input,1);},120);
            }
        }catch(Exception e){toast("新对话打开失败");}
    }
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    LinearLayout box(boolean row){
        LinearLayout l=new LinearLayout(this);l.setOrientation(row?0:1);if(row)l.setGravity(Gravity.CENTER_VERTICAL);return l;
    }
    void pad(View v,int h,int y){v.setPadding(dp(h),dp(y),dp(h),dp(y));}
    GradientDrawable pill(int c,int r){GradientDrawable d=new GradientDrawable();d.setColor(c);d.setCornerRadius(dp(r));return d;}
    TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);t.setIncludeFontPadding(false);
        t.setLineSpacing(dp(3),1);return t;
    }
    TextView button(String s,View.OnClickListener action){
        TextView v=text(s,14,green,true);v.setGravity(Gravity.CENTER);v.setBackground(pill(mint,14));
        v.setMinHeight(dp(44));pad(v,12,10);v.setOnClickListener(action);return v;
    }
    void flex(LinearLayout l,View v){l.addView(v,new LinearLayout.LayoutParams(l.getOrientation()==0?0:-1,l.getOrientation()==0?-2:0,1));}
    void gap(LinearLayout l,int n){l.addView(new Space(this),dp(n),dp(n));}
    String time(long ms){
        if(ms<=0)return "尚未同步";
        Date d=new Date(ms);SimpleDateFormat f=new SimpleDateFormat("yyyyMMdd",Locale.CHINA);
        return new SimpleDateFormat(f.format(d).equals(f.format(new Date()))?"HH:mm":"MM月dd日",Locale.CHINA).format(d);
    }
    String last(){return time(Pair.prefs(this).getLong("last",0));}
    boolean paired(){return Pair.prefs(this).contains("link");}
    void reset(String m){
        if(composer!=null&&composer.here())composer.save();
        if(ui!=null){ui.close();ui=null;}
        rawStream="";
        released=false;mode=m;generation++;root.removeAllViews();root.setFocusableInTouchMode(true);root.requestFocus();
        ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);
        gap(root,16);
    }
    void title(String name){
        LinearLayout line=box(true);line.addView(button("‹  返回",v->home()));gap(line,10);
        TextView t=text(name,18,ink,true);t.setMaxLines(1);t.setEllipsize(TextUtils.TruncateAt.END);flex(line,t);root.addView(line);gap(root,12);
    }
    public void onCreate(Bundle b){
        super.onCreate(b);getWindow().setStatusBarColor(bg);getWindow().setNavigationBarColor(bg);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        root=box(false);root.setBackgroundColor(bg);pad(root,16,0);setContentView(root);
        drivePending=b==null&&DriveNotice.accepts(this,getIntent());
        Object saved=getLastNonConfigurationInstance();
        Object[] sessions=saved instanceof Object[]?(Object[])saved:new Object[2];
        terminal=new LocalTerminal(this,sessions[0],false);
        linux=new LocalTerminal(this,sessions[1],true);
        LinuxKit.start(this);
        Outbox.migrate(this);store=SyncService.store(this);devices=new DeviceActions(this);devices.restore(b);composer=new Composer(this);home();reload();
        if(b!=null&&b.containsKey("chat"))try{detail(new JSONObject(b.getString("chat")),false);}catch(Exception ignored){}
        if(b!=null&&b.getBoolean("terminalVisible")&&terminal.hasSession())terminal.open();
        if(b!=null&&b.getBoolean("linuxVisible")&&linux.hasSession())linux.open();
    }
    boolean drivePending;
    protected void onNewIntent(Intent i){
        super.onNewIntent(i);
        if(DriveNotice.accepts(this,i)){drivePending=true;openDrive();}
    }
    void openDrive(){
        if(!drivePending||!foreground||ui==null||!ui.ready)return;
        drivePending=false;
        if(ui.full||devices.remote()){toast("请先结束当前操作，再打开外接文件");return;}
        try{ui.shelf.hardware("external");}catch(Exception e){toast("外接文件暂时不可用");}
    }
    public Object onRetainNonConfigurationInstance(){return new Object[]{terminal.session,linux.session};}
    public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(level>=TRIM_MEMORY_RUNNING_LOW){
            ChatMedia.trim();
            if(!foreground&&ui!=null&&level>=TRIM_MEMORY_BACKGROUND)ui.releasePage();
        }
    }
    public void onLowMemory(){
        super.onLowMemory();ChatMedia.trim();
        if(!foreground&&ui!=null)ui.releasePage();
    }
    protected void onDestroy(){
        if(ui!=null){ui.close();ui=null;}
        if(terminal!=null)terminal.destroy(isChangingConfigurations());
        if(linux!=null)linux.destroy(isChangingConfigurations());
        if(link!=null&&link.screen==this)link.screen=null;
        reloadExec.shutdown();
        super.onDestroy();
    }
    protected void onStart(){
        super.onStart();
        link=SyncService.enter(this);
        link.screen=this;
    }
    protected void onResume(){
        super.onResume();foreground=true;
        if(released){
            released=false;
            if(mode.equals("home"))home();
            else if(mode.equals("detail"))detail(current,false);
        }
        if(ui!=null){ui.view.onResume();ui.hardware.resume();}
        state=link.live==null?"":link.live.via+" · 实时在线";
        getSystemService(NotificationManager.class).cancel(SyncService.EVENT);
        if(mode.equals("connect"))connect();else displayState();
        openDrive();
        link.prompt(this);
        reload();
    }
    protected void onPause(){foreground=false;pauseEpoch++;if(ui!=null)ui.pause();composer.pause();super.onPause();}
    protected void onStop(){
        if(link!=null&&!SyncService.requested)exchange.interrupted(link);
        SyncService.leave();super.onStop();
    }
    JSONObject current;
    TextView chatTitle;
    protected void onSaveInstanceState(Bundle out){
        out.putBoolean("terminalVisible",terminal.visible());
        out.putBoolean("linuxVisible",linux.visible());
        devices.save(out);
        if(mode.equals("detail")&&current!=null)out.putString("chat",current.toString());
        super.onSaveInstanceState(out);
    }
    protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==ExternalFiles.PICK){if(ui!=null)ui.hardware.picked(result==RESULT_OK?data:null);return;}
        if(code==80&&result==RESULT_OK&&data!=null){
            String key=data.getStringExtra("key"),chat=data.getStringExtra("chat");
            try{
                if(key==null||!key.matches("shot-[0-9a-f-]{36}"))return;
                String pic=Composer.read(this,key).getString("image");
                boolean same=composer.here()&&opened.equals(chat)&&composer.waiting.isEmpty()&&composer.picture.isEmpty();
                String target=same?opened:Outbox.newId();
                String text=same?composer.edit.getText().toString():"";
                if(same)composer.picture=pic;
                String name=same?composer.attachedName:"",body=same?composer.attachedBody:"";
                composer.io.execute(()->{
                    try{
                        Composer.saveDraft(this,target,text,pic,"",name,body);
                        Composer.write(this,key,null);
                        runOnUiThread(()->{
                            if(isDestroyed())return;
                            if(!same)try{detail(new JSONObject().put("id",target).put("title","照片草稿").put("project","AI_projects"),false);}catch(Exception ignored){}
                            else if(target.equals(opened))composer.load();
                            toast("照片已放入草稿，确认后再发送");
                        });
                    }catch(Exception e){runOnUiThread(()->toast("照片草稿保存失败"));}
                });
            }catch(Exception e){toast("读取照片失败");}
        }
        if(code==44)composer.result(result==RESULT_OK);
        if(code==47&&result==RESULT_OK&&data!=null)composer.galleryResult(data);
    }
    public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        permissionResult(code,results);
    }
    void permissionResult(int code,int[] results){
        if(code==45&&composer.here()){
            if(results.length>0&&results[0]==0)composer.voice();else {devices.fail("未授权录音");toast("未授权录音，可继续输入文字");}
        }
        if(code==46&&composer.here()){
            if(results.length>0&&results[0]==0)composer.camera();
            else {devices.fail("未授权拍照");toast("未授权相机，仍可从相册选择");}
        }
        if(code==DriveNotice.REQUEST){
            if(results.length>0&&results[0]==0)DriveNotice.enable(this);
            else toast("未允许通知，仍可从应用打开外接文件");
        }
        if(code==48)devices.storagePermission(devices.hasStorage());
        if((code==49||code==50)&&"connect".equals(mode))connect();
    }
    public void onBackPressed(){if(ui!=null&&ui.back())return;if(!mode.equals("home"))home();else super.onBackPressed();}
    void radioOff(){runOnUiThread(()->{if(mode.equals("connect"))toast("蓝牙服务未启动，请检查蓝牙权限");});}
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    void displayState(){
        String msg=!paired()?"等待 USB 配对":state.isEmpty()?"等待电脑连接":state;
        int color=state.contains("实时在线")?(link!=null&&link.allowed?green:0xff9a6700):state.contains("断开")||state.contains("失败")?0xffa13d23:sub;
        String dot=(state.contains("实时在线")||!paired()||state.isEmpty()?"●  ":"")+msg;
        if(!mode.equals("connect")&&state.contains("实时在线"))dot=link!=null&&link.allowed?"●  已连接":"●  仅查看";
        Link.Live live=link==null?null:link.live;
        if(!mode.equals("connect")){
            dot=live==null?(paired()?"●  离线":"连接电脑"):!link.allowed?"●  仅查看":"●  "+live.via+" 已连";
            color=live==null?sub:link.allowed?green:0xff915613;
        }
        if(status!=null){
            status.setText(dot);status.setTextColor(color);
            if(mode.equals("home"))status.setBackground(pill(live==null?white:link.allowed?mint:0xffffefd6,22));
        }
        if(mode.equals("detail")&&chatState!=null){
            String who=owner();
            chatState.setText("phone".equals(who)?"●  手机主控":"desktop".equals(who)?"●  电脑主控":dot);
            chatState.setTextColor(color);
            if(composer.here()&&!composer.waiting.isEmpty()&&"desktop".equals(who)){
                composer.steerButton.setVisibility(View.GONE);
                composer.note.setText("电脑已接管 · 任务继续");
            }
        }
        if(composer!=null&&composer.here()&&composer.edit!=null){
            if(composer.edit.isEnabled()&&composer.waiting.isEmpty()&&composer.failed.isEmpty()&&composer.sendButton.isEnabled()){
                composer.sendButton.setText("desktop".equals(owner())?"接手发送":"发送");
                if(composer.edit.length()<6000)composer.note.setText(connectionLabel());
            }
            if(!composer.waiting.isEmpty()&&(link==null||link.live==null)){
                composer.steerButton.setVisibility(View.GONE);
                composer.note.setText(composer.acknowledged?"电脑已收到 · 等待重连":"送达待确认 · 等待重连");
                if(streams.getOrDefault(opened,"").isEmpty()){liveReply.setText("等待重连，消息不会自动重发");webLive();}
            }
        }
    }
    void report(String s,boolean refresh){
        runOnUiThread(()->{if(isDestroyed())return;state=s;displayState();if(refresh)reload();});
    }
    void reload(){
        if(reloadQueued||isDestroyed()||reloadExec.isShutdown())return;
        reloadQueued=true;
        reloadExec.execute(()->{
            reloadQueued=false;
            try{
                List<JSONObject> rows=Outbox.merge(this,store.headers());
                runOnUiThread(()->{if(isDestroyed()||released)return;all=rows;
                    if(mode.equals("home"))filter();
                    if(mode.equals("detail")&&!Outbox.fresh(opened)){
                        if(ui!=null&&ui.full&&!opened.equals(ui.chat)){ui.reloadAfterClose=true;return;}
                        for(JSONObject h:rows)if(opened.equals(h.optString("id"))){
                            if(!opened.equals(current.optString("id"))||!current.optString("rev").equals(h.optString("rev")))detail(h,true);
                            return;
                        }
                        if(current==null||!Outbox.fresh(current.optString("id")))home();
                    }});
            }catch(Exception e){report("离线记录读取失败",false);}
        });
    }
    void canvas(){
        if(ui!=null&&ui.ready)ui.shelf.open();
        else toast("应用中心尚未就绪，请稍后再试");
    }
    void moreTools(){
        ArrayList<String> keys=new ArrayList<>(Arrays.asList("connect","work","stat","web"));
        ArrayList<String> labels=new ArrayList<>(Arrays.asList("连接与权限","工作区与文件收发","设备检查","浏览器"));
        keys.add("drive");labels.add("外接存储通知");
        if(LinuxKit.available(this)){keys.add("linux");labels.add("Linux 终端 · Debian");}
        if(PhoneRuntime.full(this)){keys.add("term");labels.add("本机终端");}
        if(composer.here()){keys.add("mic");labels.add("语音输入");}
        new AlertDialog.Builder(this).setTitle("更多").setItems(labels.toArray(new String[0]),(d,i)->{
            if(i==0)connect();else if("linux".equals(keys.get(i)))linux.open();else if("drive".equals(keys.get(i)))DriveNotice.configure(this);else composer.runTile(keys.get(i));
        }).show();
    }
    void createTool(){
        EditText prompt=new EditText(this);prompt.setHint("例如，做一个番茄计时器");prompt.setMaxLines(5);
        LinearLayout field=box(false);pad(field,20,8);field.addView(prompt);
        new AlertDialog.Builder(this).setTitle("想做一个什么工具？").setView(field)
            .setMessage("生成后先预览，再点「添加应用」。")
            .setNegativeButton("取消",null).setPositiveButton("写入新对话",(d,i)->{
                String idea=prompt.getText().toString().trim();
                if(idea.isEmpty())return;
                newChat("请为随行制作一个适合手机离线使用的应用，用一个完整的 HTML 代码块交付。"+
                    (PhoneRuntime.full(this)?"":"仅用 HTML、CSS 和 JavaScript，不使用 Python。")+idea);
            }).show();
    }
    void home(){
        reset("home");
        LinearLayout row=box(true);flex(row,text("随行",24,ink,true));
        status=button("",v->connect());status.setTextSize(12);status.setSingleLine();row.addView(status);gap(row,6);
        terminalButton=button("更多",v->moreTools());terminalButton.setTextSize(13);
        row.addView(terminalButton);terminal.renderState();root.addView(row);displayState();gap(root,12);
        LinearLayout searchBox=box(true);searchBox.setBackground(pill(white,15));
        search=new EditText(this);search.setSingleLine();search.setHint("搜索会话标题或项目");search.setHintTextColor(sub);search.setTextSize(15);
        search.setTextColor(ink);search.setBackground(null);pad(search,15,12);search.setText(query);flex(searchBox,search);
        TextView clearSearch=text("✕",14,sub,true);pad(clearSearch,14,10);clearSearch.setVisibility(query.isEmpty()?View.GONE:View.VISIBLE);
        clearSearch.setOnClickListener(v->search.setText(""));searchBox.addView(clearSearch);root.addView(searchBox);
        gap(root,10);LinearLayout sec=box(true);count=text("",12,sub,true);count.setSingleLine();flex(sec,count);
        TextView add=button("＋ 新对话",v->newChat());add.setBackground(pill(green,22));add.setTextColor(white);
        sec.addView(add);
        root.addView(sec);gap(root,6);list=new ListView(this);list.setDivider(new ColorDrawable(bg));list.setDividerHeight(dp(9));list.setSelector(android.R.color.transparent);
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return filtered.size();}
            public Object getItem(int i){return filtered.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                LinearLayout card;TextView[] vh;
                if(old!=null){card=(LinearLayout)old;vh=(TextView[])card.getTag();}
                else{
                    card=box(false);card.setBackground(pill(white,16));pad(card,15,14);
                    LinearLayout top=box(true);
                    TextView p=text("",11,green,true);p.setSingleLine();p.setEllipsize(TextUtils.TruncateAt.END);
                    pad(p,8,3);top.addView(p);top.addView(new Space(Main.this),new LinearLayout.LayoutParams(0,0,1));
                    TextView dt=text("",12,sub,false);top.addView(dt);card.addView(top);gap(card,7);
                    TextView name=text("",17,ink,true);name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);card.addView(name);
                    gap(card,5);TextView desc=text("",14,sub,false);desc.setMaxLines(2);desc.setEllipsize(TextUtils.TruncateAt.END);card.addView(desc);
                    vh=new TextView[]{p,dt,name,desc};card.setTag(vh);
                }
                JSONObject h=filtered.get(i);String flag=h.optString("flag");
                vh[0].setText(flag.isEmpty()?(h.optBoolean("busy")?"正在回复":h.optString("project")):flag);
                boolean err=flag.equals("未发送"),draft=flag.equals("草稿");
                vh[0].setTextColor(err?0xffa13d23:draft?0xff9a6700:green);
                vh[0].setBackground(pill(err?0xfffdebe6:draft?0xfffef3db:mint,8));
                vh[1].setText(time(h.optLong("time")));
                vh[2].setText(h.optString("title"));
                vh[3].setText(h.optString("preview"));
                return card;
            }
        });
        list.setOnItemClickListener((p,v,i,id)->detail(filtered.get(i),false));flex(root,list);
        if(useWeb)ui=WebUi.mount(this,null);
        if(ui==null)emptyHome();
        else{
            LinearLayout tabs=box(true);pad(tabs,0,8);
            TextView chats=button("对话",v->listToTop());chats.setSelected(true);flex(tabs,chats);gap(tabs,6);
            TextView apps=button("应用",v->canvas());apps.setBackground(pill(white,14));flex(tabs,apps);
            root.addView(tabs);
        }
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){query=s.toString();clearSearch.setVisibility(query.isEmpty()?View.GONE:View.VISIBLE);filter();}
            public void afterTextChanged(Editable e){}
        });filter();if(composer!=null)reload();
    }
    void listToTop(){
        if(ui!=null&&ui.ready)ui.view.scrollTo(0,0);else list.setSelection(0);
    }
    void emptyHome(){
        TextView empty=text("",16,sub,false);
        empty.setGravity(Gravity.CENTER);flex(root,empty);list.setEmptyView(empty);
    }
    void filter(){
        filtered.clear();String q=query.trim().toLowerCase(Locale.ROOT);
        for(JSONObject h:all)if((h.optString("title")+" "+h.optString("project")).toLowerCase(Locale.ROOT).contains(q))filtered.add(h);
        count.setText(query.isEmpty()?"最近对话 · "+all.size():"找到 "+filtered.size());
        if(ui!=null)ui.home();
        ((BaseAdapter)list.getAdapter()).notifyDataSetChanged();
        if(list.getEmptyView()!=null)((TextView)list.getEmptyView()).setText(all.size()==0?"点「＋ 新对话」开始":"没有匹配的会话");
    }
    void detail(JSONObject h,boolean refresh){
        current=h;
        if(refresh&&ui!=null&&ui.ready&&h.optString("id").equals(ui.chat)){
            final WebUi target=ui;
            final int ticket=++generation;
            String id=ui.chat;
            chatTitle.setText(h.optString("title"));displayState();
            reloadExec.execute(()->{
                try{
                    JSONArray messages=store.messages(id);
                    runOnUiThread(()->{if(ui==target&&ticket==generation)target.history(messages);});
                }catch(Exception e){report("会话读取失败",false);}
            });
            return;
        }
        int pos=refresh?list.getFirstVisiblePosition():0;
        boolean bottom=!refresh||list.getLastVisiblePosition()>=list.getCount()-1;
        reset("detail");opened=h.optString("id");int ticket=generation;String id=opened;
        LinearLayout bar=box(true);bar.addView(button("‹  返回",v->home()));gap(bar,12);LinearLayout heading=box(false);
        TextView label=text(h.optString("title"),17,ink,true);label.setSingleLine();label.setEllipsize(TextUtils.TruncateAt.END);
        chatTitle=label;heading.addView(label);chatState=text("",12,green,false);heading.addView(chatState);flex(bar,heading);
        access=button("",v->ChatAccess.options(this,id));access.setTextSize(13);pad(access,9,10);
        ChatAccess.render(this,id);bar.addView(access);gap(bar,6);
        bar.addView(button("＋",v->newChat()));
        root.addView(bar);gap(root,10);
        list=new ListView(this);list.setDivider(new ColorDrawable(bg));list.setDividerHeight(dp(14));
        footer=box(false);liveUser=text("",16,ink,false);liveUser.setBackground(pill(mint,16));pad(liveUser,14,13);
        liveReply=text("",16,ink,false);liveReply.setBackground(pill(white,16));pad(liveReply,14,13);
        liveChecks=text("",14,green,false);pad(liveChecks,12,8);liveChecks.setVisibility(View.GONE);
        pendingPicture=new ImageView(this);pendingPicture.setAdjustViewBounds(true);pendingPicture.setMaxHeight(dp(180));
        pendingPicture.setVisibility(View.GONE);footer.addView(pendingPicture);
        liveReply.setTextIsSelectable(true);footer.addView(liveUser);gap(footer,8);footer.addView(liveChecks);footer.addView(liveReply);gap(footer,6);
        failureActions=box(true);
        failureActions.addView(button("编辑",v->{composer.edit.requestFocus();((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(composer.edit,1);}));
        gap(failureActions,8);failureActions.addView(button("删除未发消息",v->new AlertDialog.Builder(this).setTitle("删除这条未发消息？").setMessage("不会删除原会话。").setNegativeButton("保留",null).setPositiveButton("删除",(d,i)->composer.discard()).show()));
        footer.addView(failureActions);
        list.addFooterView(footer,null,false);
        list.setSelector(android.R.color.transparent);flex(root,list);
        if(useWeb)ui=WebUi.mount(this,id);
        composer.attach(id);
        if(link!=null)link.prompt(this);
        displayState();
        new Thread(()->{
            try{
                JSONArray msgs=store.messages(id);
                runOnUiThread(()->{
                    if(generation!=ticket)return;
                    if(ui!=null){ui.history(msgs);if(ui!=null&&ui.ready)return;}
                    final GradientDrawable userBg=pill(mint,16),botBg=pill(white,16);
                    list.setAdapter(new BaseAdapter(){
                        final Set<String> expanded=new HashSet<>();
                        public int getCount(){return msgs.length();}
                        public Object getItem(int i){return msgs.opt(i);}
                        public long getItemId(int i){return i;}
                        public View getView(int i,View old,ViewGroup parent){
                            LinearLayout l;TextView[] vh;
                            LinearLayout media;
                            if(old!=null){l=(LinearLayout)old;vh=(TextView[])l.getTag();media=(LinearLayout)l.getChildAt(2);}
                            else{
                                l=box(false);LinearLayout head=box(true);
                                TextView tag=text("",12,sub,true);flex(head,tag);
                                TextView copy=text("复制",12,green,true);pad(copy,8,2);head.addView(copy);
                                l.addView(head);gap(l,6);
                                media=box(false);l.addView(media);
                                TextView bubble=text("",16,ink,false);bubble.setTextIsSelectable(true);pad(bubble,14,13);l.addView(bubble);
                                TextView evidence=text("",14,green,false);pad(evidence,12,10);l.addView(evidence);
                                TextView action=button("▶  打开演示",v->{});l.addView(action);
                                vh=new TextView[]{tag,bubble,copy,evidence,action};l.setTag(vh);
                            }
                            JSONObject m=msgs.optJSONObject(i);boolean user="u".equals(m.optString("role"));
                            final String content=m.optString("text");
                            l.setPadding(user?dp(18):0,0,user?0:dp(8),dp(4));
                            vh[0].setText((user?"你":"Codex")+"   ·   "+time(m.optLong("time")));
                            vh[0].setGravity(user?Gravity.END:Gravity.START);
                            vh[2].setVisibility(user?View.GONE:View.VISIBLE);
                            vh[2].setOnClickListener(v->{
                                ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("codex",content));
                                toast("已复制");
                            });
                            ChatMedia.bind(Main.this,media,id,m);
                            String demo=user?"":WebPolicy.demo(content);
                            vh[4].setVisibility(demo.isEmpty()?View.GONE:View.VISIBLE);
                            vh[4].setOnClickListener(v->Browser.open(Main.this,demo));
                            String shown=demo.isEmpty()?content:content.replace(demo,"[可交互的网页演示]");
                            vh[1].setText(user?content:formatted(shown));
                            vh[1].setBackground(user?userBg:botBg);
                            String checks=m.optString("checks"),turn=m.optString("turn");
                            TextView evidence=vh[3];
                            evidence.setVisibility(checks.isEmpty()?View.GONE:View.VISIBLE);
                            evidence.setText(checks.isEmpty()?"":expanded.contains(turn)?"收起手机检查  ⌃\n"+checks:"查看手机检查  ›");
                            evidence.setOnClickListener(checks.isEmpty()?null:v->{
                                boolean atEnd=i==msgs.length()-1&&liveUser.getVisibility()!=View.VISIBLE;
                                if(!expanded.remove(turn))expanded.add(turn);
                                notifyDataSetChanged();
                                if(atEnd)follow();
                            });
                            return l;
                        }
                    });
                    if(bottom)list.setSelection(Math.max(msgs.length()-(liveUser.getVisibility()==View.VISIBLE?0:1),0));else list.setSelection(pos);
                });
            }catch(Exception e){runOnUiThread(()->toast("会话读取失败"));}
        }).start();
    }
    void card(LinearLayout l,String t,String s){
        LinearLayout card=box(false);card.setBackground(pill(white,17));pad(card,15,14);card.addView(text(t,16,ink,true));gap(card,7);
        TextView body=text(s,14,sub,false);body.setTextIsSelectable(true);card.addView(body);l.addView(card);gap(l,10);
    }
    void explain(String reason,String[] permissions,int code){
        new AlertDialog.Builder(this).setTitle("允许随行使用此功能？").setMessage(reason)
            .setNegativeButton("暂不",(d,i)->permissionResult(code,new int[0]))
            .setOnCancelListener(d->permissionResult(code,new int[0]))
            .setPositiveButton("继续",(d,i)->requestPermissions(permissions,code)).show();
    }
    void connect(){
        reset("connect");title("连接电脑");ScrollView scroll=new ScrollView(this);LinearLayout l=box(false);scroll.addView(l);flex(root,scroll);
        status=text("",14,green,true);l.addView(status);displayState();gap(l,12);
        Switch keep=new Switch(this);keep.setText("后台保持连接");keep.setTextColor(ink);
        keep.setChecked(SyncService.requested);l.addView(keep);
        keep.setOnCheckedChangeListener((v,on)->{
            SyncService.enable(this,on);v.setChecked(SyncService.requested);
            if(on&&SyncService.requested&&Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0)
                explain("通知栏会显示同步状态和停止按钮。",new String[]{"android.permission.POST_NOTIFICATIONS"},51);
        });
        l.addView(text("切换应用或锁屏时继续同步。通知栏可随时停止。需要你确认的操作会等你回到对话。",13,sub,false));gap(l,16);
        CheckBox checks=new CheckBox(this);checks.setText("允许 Codex 在手机对话中自动检查");checks.setTextColor(ink);
        checks.setChecked(PhoneChecks.enabled(this));l.addView(checks);
        checks.setOnCheckedChangeListener((v,on)->Pair.prefs(this).edit().putBoolean(PhoneChecks.SETTING,on).apply());
        l.addView(text("按需返回电量、空间、传感器类型、USB 外设、内置 Python 版本、应用名称和用途、项目文件名、大小及校验值。运行代码的授权在聊天顶部单独设置。",13,sub,false));gap(l,16);
        String ip="暂未连接";try{int a=((WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE)).getConnectionInfo().getIpAddress();
            if(a!=0)ip=android.text.format.Formatter.formatIpAddress(a);}catch(Exception ignored){}
        card(l,"USB   /   "+(paired()?"已配对":"首次配对"),"用数据线连接电脑，允许 USB 调试。打开电脑端「随行同步」，首次使用时点击配对。");
        card(l,"Wi-Fi   /   "+ip,"电脑端选择 Wi-Fi，填写上面的手机地址。两台设备需要能在局域网内互通。");
        BluetoothAdapter adapter=BluetoothAdapter.getDefaultAdapter();
        boolean needBt=Build.VERSION.SDK_INT>=31&&checkSelfPermission("android.permission.BLUETOOTH_CONNECT")!=0;
        if(adapter!=null){
            String bt=needBt?"需要附近设备权限":adapter.isEnabled()?"已开启":"未开启";
            card(l,"蓝牙   /   "+bt,"在系统设置中与电脑配对，再回到此页。电脑端选择已配对的手机。");
            if(needBt)l.addView(button("允许连接蓝牙设备",v->explain("使用附近设备权限连接已配对的电脑。USB 和 Wi-Fi 不需要此权限。",new String[]{"android.permission.BLUETOOTH_CONNECT"},50)));
            l.addView(button("打开蓝牙设置",v->{
                try{startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));}
                catch(Exception e){toast("请在系统设置中打开蓝牙");}
            }));
        }
        gap(l,10);
        String storage=PhoneRuntime.scoped()?"应用专属，卸载前请导出":devices.hasStorage()?"已授权":"打开工作区时申请";
        boolean micOk=checkSelfPermission("android.permission.RECORD_AUDIO")==0;
        card(l,"本机环境",(PhoneRuntime.full(this)?"完整版 · Python 和 Android Shell":"兼容版 · 不含 Python 和终端")
            +"\n工作区："+storage+"\n麦克风录音："+(micOk?"已授权":"未授权"));
        if(!micOk)l.addView(button("申请麦克风权限",v->explain("用于录制语音，交给配对电脑转成文字。",new String[]{"android.permission.RECORD_AUDIO"},49)));
        gap(l,16);l.addView(text("电脑已打开的会话沿用电脑端权限，部分授权需在电脑确认。排队时可撤回，开始后请在电脑停止。离线时可查看加密副本。",13,sub,false));gap(l,16);
        if(paired())l.addView(button("解除电脑配对并清空本机副本",v->new AlertDialog.Builder(this).setTitle("解除配对？")
            .setMessage("将清空本应用的配对、离线聊天、应用和专属工作区。请先导出重要文件。电脑上的原始聊天不受影响。")
            .setNegativeButton("取消",null).setPositiveButton("解除并清空",(d,i)->{
                ((android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE)).clearApplicationUserData();
            }).show()));gap(l,24);
    }
}
