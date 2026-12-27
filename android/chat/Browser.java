package local.suixing.codex;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.view.inputmethod.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.util.UUID;
import org.json.JSONObject;

/** User-opened web projects, isolated offline previews and a local camera example. */
public final class Browser extends Activity {
    LinearLayout root;
    FrameLayout body;
    EditText address;
    TextView label;
    WebView web;
    PermissionRequest pending;
    AlertDialog prompt;
    CameraPage lab;
    boolean visible,offline,granted,systemPrompt,deferredGrant;
    int epoch;
    String preview;
    boolean cameraOnly;
    static void cameraSheet(Main a){
        a.startActivityForResult(new Intent(a,Browser.class).putExtra("cameraOnly",true)
            .putExtra("chat",a.composer.here()?a.opened:""),80);
    }
    static void open(Main a,String html){
        if(html!=null&&html.length()>128000){a.toast("请使用小于 128,000 字的单页 HTML");return;}
        Intent i=new Intent(a,Browser.class);
        if(html!=null)i.putExtra("preview",html);
        i.putExtra("chat",a.composer.here()?a.opened:"");
        a.startActivityForResult(i,80);
    }
    int px(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    TextView text(String s,int size,int color){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;
    }
    TextView button(String s,View.OnClickListener click){
        TextView t=text(s,14,Main.green);t.setGravity(Gravity.CENTER);t.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable g=new GradientDrawable();g.setCornerRadius(px(13));g.setColor(Main.mint);
        t.setPadding(px(12),px(11),px(12),px(11));t.setBackground(g);t.setOnClickListener(click);return t;
    }
    public void onCreate(Bundle b){
        super.onCreate(b);getWindow().setStatusBarColor(Main.bg);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(Main.bg);
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(px(10),px(10),px(10),px(4));
        row.addView(button("‹ 返回",v->onBackPressed()));
        address=new EditText(this);address.setSingleLine();address.setTextSize(14);address.setTextColor(Main.ink);
        address.setHint("网址或 localhost:端口");address.setSelectAllOnFocus(true);
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);address.setOnEditorActionListener((v,id,e)->{go();return true;});
        row.addView(address,new LinearLayout.LayoutParams(0,-2,1));
        row.addView(button("打开",v->go()));root.addView(row);
        label=text("",12,Main.sub);label.setSingleLine();label.setPadding(px(16),0,px(12),px(8));root.addView(label);
        body=new FrameLayout(this);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        cameraOnly=getIntent().getBooleanExtra("cameraOnly",false);
        if(cameraOnly){
            row.setVisibility(View.GONE);
            label.setTextSize(16);label.setPadding(px(16),px(14),px(16),px(14));
            label.setOnClickListener(v->finish());
            camera();return;
        }
        preview=getIntent().getStringExtra("preview");
        if(preview!=null)showPreview();else home();
        root.setFocusableInTouchMode(true);root.requestFocus();
    }
    protected void onStart(){super.onStart();SyncService.enter(this);}
    protected void onStop(){SyncService.leave();super.onStop();}
    protected void onResume(){super.onResume();visible=true;if(web!=null)web.onResume();if(deferredGrant){deferredGrant=false;grant();}}
    protected void onPause(){
        visible=false;
        if(web!=null)web.onPause();
        if(granted){if(cameraOnly){clear();finish();}else{home();label.setText("离开页面时已关闭镜头");}}
        else if(!systemPrompt)deny();
        super.onPause();
    }
    protected void onDestroy(){clear();super.onDestroy();}
    public void onBackPressed(){
        if(cameraOnly){finish();return;}
        if(web!=null&&preview==null){if(!granted&&web.canGoBack())web.goBack();else home();}
        else finish();
    }
    void deny(){
        PermissionRequest req=pending;pending=null;
        if(prompt!=null){prompt.dismiss();prompt=null;}
        if(req!=null)req.deny();
    }
    void clear(){
        epoch++;deny();granted=false;offline=false;
        if(lab!=null){lab.close();lab=null;}
        body.removeAllViews();
        if(web!=null){WebView old=web;web=null;old.stopLoading();old.destroy();}
    }
    void home(){
        if(cameraOnly){clear();finish();return;}
        clear();address.setText("");label.setText("随行浏览器  ·  仅打开可信项目");
        LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);l.setPadding(px(20),px(24),px(20),px(16));
        TextView h=text("项目预览",24,Main.ink);h.setTypeface(Typeface.DEFAULT_BOLD);l.addView(h);
        TextView help=text("可打开 HTTPS 网站，也可以在本机终端启动 Web 服务，输入 127.0.0.1:端口。",15,Main.sub);
        help.setPadding(0,px(10),0,px(24));l.addView(help);
        l.addView(button("开启相机实验室",v->camera()));
        TextView hint=text("通过本机 TCP/IP 预览镜头，拍照后放入聊天草稿。使用前会单独询问相机权限。",13,Main.sub);
        hint.setPadding(0,px(9),0,px(24));l.addView(hint);
        l.addView(button("打开离线演示  ·  PWM 调光",v->{
            preview="<meta name=viewport content='width=device-width,initial-scale=1'><style>body{margin:28px;background:#102b2b;color:#eefaf6;font:16px sans-serif}div{background:#ffdb76;height:104px;width:104px;border-radius:50%;box-shadow:0 0 48px #ffcb58;margin:62px auto}input{width:100%}</style><h2>PWM 调光</h2><p>拖动滑块改变占空比</p><div id=led></div><input type=range value=60 oninput='sync(this.value)'><p id=val></p><small>本地仿真 · 未连接硬件</small><script>function sync(x){led.style.opacity=x/100;val.textContent='占空比 '+x+'%   ·   平均电压 '+(3.3*x/100).toFixed(2)+' V'}sync(60)</script>";
            showPreview();
        }));
        ScrollView scroll=new ScrollView(this);scroll.addView(l);body.addView(scroll);
    }
    void go(){
        String url=address.getText().toString().trim();
        if(!url.contains("://"))url=(url.matches("(?i)(localhost|127\\.0\\.0\\.1)([:/].*)?")?"http://":"https://")+url;
        if(WebPolicy.origin(url).isEmpty()){label.setText("仅支持 HTTPS 或手机本机 HTTP 地址");return;}
        ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(address.getWindowToken(),0);
        preview=null;clear();address.setText(url);
        if(createWeb())web.loadUrl(url);
    }
    void showPreview(){
        clear();offline=true;address.setText("");address.setHint("离线演示");label.setText("离线演示  ·  不允许网络、相机和文件访问");
        if(!createWeb())return;
        web.getSettings().setBlockNetworkLoads(true);
        String csp="<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data: blob:; media-src data: blob:; base-uri 'none'; form-action 'none'; frame-src 'none'\">";
        String raw="<!doctype html><meta charset=utf-8>"+csp+preview;
        web.loadData(android.util.Base64.encodeToString(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8),2),"text/html; charset=utf-8","base64");
    }
    void camera(){
        clear();int ticket=epoch;label.setText(cameraOnly?"×　正在打开相机…":"正在启动本机页面…");
        new Thread(()->{
            try(InputStream in=getResources().openRawResource(getResources().getIdentifier("camera","raw",getPackageName()));ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
                byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)bytes.write(buf,0,n);
                CameraPage page=new CameraPage(bytes.toByteArray(),data->runOnUiThread(()->draft(ticket,data)));
                runOnUiThread(()->{
                    if(ticket!=epoch||!visible||!createWeb()){page.close();return;}
                    lab=page;address.setText(page.origin);web.loadUrl(page.url);
                });
            }catch(Exception e){runOnUiThread(()->label.setText("本机页面未能启动"));}
        }).start();
    }
    void draft(int ticket,byte[] data){
        if(!visible||ticket!=epoch||lab==null||!granted)return;
        try{
            BitmapFactory.Options opt=new BitmapFactory.Options();opt.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(data,0,data.length,opt);
            if(opt.outWidth<=0||opt.outHeight<=0||Math.max(opt.outWidth,opt.outHeight)>1280)throw new IOException();
            String key="shot-"+UUID.randomUUID();
            Composer.write(this,key,new JSONObject().put("image",android.util.Base64.encodeToString(data,2)));
            setResult(RESULT_OK,new Intent().putExtra("key",key).putExtra("chat",getIntent().getStringExtra("chat")));
            finish();
        }catch(Exception e){label.setText("保存失败，请重新打开镜头");}
    }
    boolean createWeb(){
        try{web=new WebView(this);}catch(RuntimeException|LinkageError e){label.setText("无法启动系统 WebView，请更新组件");return false;}
        body.removeAllViews();body.addView(web);WebSettings s=web.getSettings();
        s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);s.setGeolocationEnabled(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(!offline);s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setBuiltInZoomControls(true);s.setDisplayZoomControls(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebViewClient(new WebViewClient(){
            public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                return v!=web||offline||lab!=null||granted||WebPolicy.origin(req.getUrl().toString()).isEmpty();
            }
            public void onPageStarted(WebView v,String url,Bitmap icon){
                if(v!=web||offline)return;
                deny();
                if(granted||WebPolicy.origin(url).isEmpty()||(lab!=null&&!lab.url.equals(url))){
                    v.stopLoading();v.post(()->{if(web==v)home();});return;
                }
                address.setText(lab==null?url:lab.origin);
                label.setText(cameraOnly?"×　相机 · 仅本机预览":lab==null?WebPolicy.origin(url):"相机实验室 · 仅本机访问");
            }
            public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError err){
                if(v==web&&req.isForMainFrame())label.setText("页面未加载，请检查服务、地址或系统 WebView");
            }
            public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){
                if(v==web){home();label.setText("页面已停止，可重新打开");}return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            public void onPermissionRequest(PermissionRequest req){
                if(!eligible(req)||pending!=null||systemPrompt){req.deny();return;}
                pending=req;
                prompt=new AlertDialog.Builder(Browser.this).setTitle("允许本页使用相机？")
                    .setMessage((cameraOnly?"随行相机":WebPolicy.origin(web.getUrl()))+(lab==null?"\n网站可能把画面发给服务器，请只允许可信项目。":"\n仅在手机本机预览。")+"\n离开页面后关闭镜头。")
                    .setNegativeButton("拒绝",(d,i)->deny()).setOnCancelListener(d->deny())
                    .setPositiveButton("本次允许",(d,i)->{
                        if(checkSelfPermission("android.permission.CAMERA")==PackageManager.PERMISSION_GRANTED)grant();
                        else{systemPrompt=true;requestPermissions(new String[]{"android.permission.CAMERA"},81);}
                    }).show();
                prompt.getButton(-1).setFilterTouchesWhenObscured(true);
            }
            public void onPermissionRequestCanceled(PermissionRequest r){
                if(pending==r){pending=null;if(prompt!=null)prompt.dismiss();}
            }
        });
        return true;
    }
    boolean eligible(PermissionRequest r){
        String[] res=r.getResources();
        return !offline&&visible&&web!=null&&res.length==1&&PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res[0])
            &&WebPolicy.same(web.getUrl(),r.getOrigin().toString());
    }
    void grant(){
        if(pending==null)return;
        if(!eligible(pending)){deny();return;}
        PermissionRequest r=pending;pending=null;granted=true;
        if(lab!=null)lab.enabled=true;
        r.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
        label.setText(cameraOnly?"×　相机 · 返回即关闭":"已允许本页使用相机 · 返回或切换应用即关闭");
    }
    public void onRequestPermissionsResult(int code,String[] names,int[] results){
        super.onRequestPermissionsResult(code,names,results);
        if(code==81){
            systemPrompt=false;
            if(results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED){if(visible)grant();else deferredGrant=true;}
            else deny();
        }
    }
}