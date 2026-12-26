package local.suixing.codex;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import java.io.File;

/** One phone-owned PTY. The transport, intents and model have no command entry point. */
final class LocalTerminal implements TerminalViewClient, TerminalSessionClient {
    private final Main a;
    private Dialog panel;
    private TerminalView screen;
    private TextView state, end;
    private EditText command;
    private LinearLayout editor, keys;
    private TextView modeButton;
    private boolean direct;
    private String draft="";
    private int fontSize=13;
    TerminalSession session;

    final boolean linux;
    LocalTerminal(Main owner,Object retained,boolean linux){
        this.linux=linux;
        a=owner;
        if(retained instanceof TerminalSession){
            session=(TerminalSession)retained;
            session.updateTerminalSessionClient(this);
        }
    }

    boolean visible(){return panel!=null&&panel.isShowing();}
    boolean hasSession(){return session!=null;}
    boolean running(){return session!=null&&session.getPid()>0;}

    private TerminalSession createSession(){
        File home=new File(a.getFilesDir(),"shell");
        if(!home.isDirectory()&&!home.mkdirs())throw new IllegalStateException();
        File work=PhoneRuntime.project(a);
        boolean useWork=a.devices.hasStorage()&&(work.isDirectory()||work.mkdirs())&&work.canWrite();
        String cwd=(useWork?work:home).getAbsolutePath();
        String[] env=PhoneRuntime.terminalEnv(a,new File(cwd));
        if(linux)return new TerminalSession(LinuxKit.launcher(a).getPath(),cwd,new String[]{"bash","--noprofile","--norc","-i"},env,2000,this);
        return new TerminalSession("/system/bin/sh",cwd,new String[]{"sh","-i"},env,2000,this);
    }

    private TextView button(String label,View.OnClickListener click){
        TextView b=a.button(label,click);
        b.setTextSize(13);a.pad(b,10,10);
        return b;
    }

    void open(){
        if(!PhoneRuntime.full(a)){a.toast("兼容版不含本机终端");return;}
        if(visible()||a.isFinishing()||a.isDestroyed())return;
        Dialog d=new Dialog(a,android.R.style.Theme_Material_Light_NoActionBar);
        panel=d;
        Window w=d.getWindow();
        w.setStatusBarColor(Main.bg);w.setNavigationBarColor(Main.bg);
        w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        LinearLayout root=a.box(false);root.setBackgroundColor(Main.bg);
        LinearLayout bar=a.box(true);a.pad(bar,10,9);
        bar.addView(button("‹ 收起",v->d.dismiss()));a.gap(bar,10);
        LinearLayout titles=a.box(false);
        titles.addView(a.text(linux?"Linux 终端":"本机终端",17,Main.ink,true));
        state=a.text("",11,Main.sub,false);state.setSingleLine(true);
        titles.addView(state);a.flex(bar,titles);
        end=button("结束",v->{
            if(!running()){connect();return;}
            TerminalSession target=session;
            new AlertDialog.Builder(a).setTitle("结束本机终端？")
                .setMessage("将关闭当前 Shell，未保存的进度可能丢失。点「收起」可以保留会话。")
                .setNegativeButton("取消",null).setPositiveButton("结束",(dlg,i)->{
                    if(target==session)terminate();
                }).show();
        });
        bar.addView(end);root.addView(bar);
        LinearLayout frame=a.box(false);frame.setBackgroundColor(0xff000000);a.pad(frame,8,6);
        TerminalView view=new TerminalView(a,null);
        screen=view;
        view.setTerminalViewClient(this);
        view.setFocusable(true);view.setFocusableInTouchMode(true);
        view.setTextSize(a.dp(fontSize));
        view.setOnCreateContextMenuListener((menu,v,info)->{
            String text=view.getStoredSelectedText();
            if(text!=null&&!text.isEmpty()){
                menu.add("复制选区").setOnMenuItemClickListener(item->{copy(text);return true;});
                if(a.composer.here())menu.add("选区放入草稿").setOnMenuItemClickListener(item->{preview(text);return true;});
            }
            view.unsetStoredSelectedText();
        });
        a.flex(frame,view);a.flex(root,frame);
        editor=a.box(true);a.pad(editor,8,4);
        command=new EditText(a);
        command.setSingleLine(true);
        command.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        command.setImeOptions(EditorInfo.IME_ACTION_GO|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        command.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        command.setHint(linux?"试试 bash --version 或 make -v":"试试 python -V");command.setTextSize(14);
        command.setTextColor(Main.ink);command.setHintTextColor(Main.sub);
        command.setTypeface(Typeface.MONOSPACE);
        command.setBackground(a.pill(Main.white,10));a.pad(command,9,10);
        command.setText(draft);command.setSelection(command.length());
        command.setOnEditorActionListener((v,action,event)->{
            if(event!=null&&event.getKeyCode()!=KeyEvent.KEYCODE_ENTER&&event.getKeyCode()!=KeyEvent.KEYCODE_NUMPAD_ENTER)return false;
            if(event==null&&action!=EditorInfo.IME_ACTION_GO&&action!=EditorInfo.IME_NULL)return false;
            if(event==null||(event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0))runLine();
            return true;
        });
        a.flex(editor,command);a.gap(editor,5);
        TextView run=button("运行",v->runLine());
        run.setBackground(a.pill(Main.green,12));run.setTextColor(Main.white);
        editor.addView(run);a.gap(editor,5);
        TextView cancel=button("Ctrl+C",v->{if(running())session.write("\003");});
        cancel.setTextColor(0xffa13d23);cancel.setBackground(a.pill(0xffffebe3,12));
        editor.addView(cancel);root.addView(editor);
        keys=a.box(true);a.pad(keys,6,3);
        String[] labels={"Esc","Tab","←","↑","↓","→","Ctrl+C"};
        String[] codes={"\033","\t","\033[D","\033[A","\033[B","\033[C","\003"};
        for(int i=0;i<labels.length;i++){
            String code=codes[i];
            TextView k=a.text(labels[i],13,i==6?0xffa13d23:Main.ink,true);
            k.setGravity(Gravity.CENTER);a.pad(k,0,13);
            k.setOnClickListener(v->{if(running())session.write(code);});
            a.flex(keys,k);
        }
        root.addView(keys);
        LinearLayout actions=a.box(true);a.pad(actions,8,6);
        actions.addView(button("粘贴",v->paste()));
        a.gap(actions,5);
        modeButton=button("",v->{direct=!direct;updateInput();keyboard();});
        actions.addView(modeButton);
        a.gap(actions,5);
        actions.addView(button("工作区",v->{
            d.dismiss();
            a.devices.openFileBrowser(PhoneRuntime.project(a).getAbsolutePath());
        }));
        a.gap(actions,5);
        TextView share=button(a.composer.here()?"放入草稿":"查看输出",v->{
            if(screen==null||screen.mEmulator==null)return;
            String selected=screen.isSelectingText()?screen.getSelectedText():null;
            preview(selected!=null&&!selected.isEmpty()?selected:screen.mEmulator.getScreen().getTranscriptText());
        });
        a.flex(actions,share);
        root.addView(actions);
        d.setContentView(root);
        d.setOnDismissListener(dialog->{
            if(panel!=d)return;
            view.stopTextSelectionMode();
            draft=running()?command.getText().toString():"";
            command=null;keys=null;editor=null;modeButton=null;
            panel=null;screen=null;state=null;end=null;renderState();
        });
        updateInput();
        d.show();
        input().requestFocus();
        // Attach only after layout so a PTY startup error can be handled here.
        state.setText(linux?"正在准备 Debian…":"正在准备 Python…");
        new Thread(()->{
            try{
                PhoneRuntime.prepare(a);
                if(LinuxKit.available(a))LinuxKit.prepare(a);
            }catch(Exception e){
                if(linux){a.runOnUiThread(()->{if(panel==d){d.dismiss();a.toast("Linux 准备失败");}});return;}
                a.runOnUiThread(()->a.toast("扩展环境准备失败，仍可使用 Android Shell"));
            }
            a.runOnUiThread(()->{
                if(panel!=d||screen!=view)return;
                connect();
                if(running())keyboard();
            });
        }).start();
    }

    private void connect(){
        if(screen==null)return;
        try{
            if(!running())session=createSession();
            screen.attachSession(session);
            input().requestFocus();renderState();
        }catch(RuntimeException|LinkageError err){
            terminate();session=null;
            panel.dismiss();
            a.toast("终端启动失败，请检查系统 Shell 和 ARM64 支持");
        }
    }

    void renderState(){
        if(a.terminalButton!=null)a.terminalButton.setText((a.terminal.running()||a.linux.running())?"更多 · 运行中":"更多");
        if(state==null)return;
        state.setText(running()?(linux?"Debian 12 Bash":"Android sh")+(direct?" · 逐键输入":" · 整行输入"):"会话已结束");
        end.setText(running()?"结束":"重开");
        end.setTextColor(running()?0xffa13d23:Main.green);
    }

    private void updateInput(){
        editor.setVisibility(direct?View.GONE:View.VISIBLE);
        keys.setVisibility(direct?View.VISIBLE:View.GONE);
        modeButton.setText(direct?"整行输入":"逐键输入");
        renderState();
    }

    private View input(){return direct?screen:command;}

    private void runLine(){
        if(direct||command==null)return;
        if(!running()){a.toast("请先重开终端");return;}
        String line=command.getText().toString();
        if(line.trim().isEmpty())return;
        if(!ShellLine.valid(line)){
            a.toast("仅支持单行命令，最多 2048 字节，不含控制字符");return;
        }
        command.setText("");draft="";
        ((InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).restartInput(command);
        session.write(line+"\r");
    }

    private void keyboard(){
        if(!running()||screen==null)return;
        View target=input();
        target.requestFocus();
        ((InputMethodManager)a.getSystemService(Context.INPUT_METHOD_SERVICE)).showSoftInput(target,InputMethodManager.SHOW_IMPLICIT);
    }

    private void terminate(){
        // PID 0 means the view was never laid out. Never signal a process group.
        if(running()){
            session.write("\003");
            session.finishIfRunning();
        }
    }

    void destroy(boolean rotating){
        if(panel!=null)panel.dismiss();
        if(!rotating)terminate();
        session=null;
    }

    private void copy(String value){
        ClipboardManager cb=(ClipboardManager)a.getSystemService(Context.CLIPBOARD_SERVICE);
        cb.setPrimaryClip(ClipData.newPlainText("终端选区",value));
        a.toast("已复制");
    }

    private void paste(){
        if(!running())return;
        ClipboardManager cb=(ClipboardManager)a.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip=cb.getPrimaryClip();
        CharSequence text=clip==null||clip.getItemCount()==0?null:clip.getItemAt(0).getText();
        if(text==null||text.length()==0){a.toast("剪贴板没有文字");return;}
        // No embedded Return or control sequences, even if the clipboard came from a chat.
        String line=text.toString().replaceAll("[\\p{Cntrl}\\u0080-\\u009f]+"," ").trim();
        if(line.isEmpty()||line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>2048){
            a.toast("请粘贴一条不超过 2048 字节的命令");return;
        }
        TerminalSession target=session;
        new AlertDialog.Builder(a).setTitle("粘贴到命令行？").setMessage(line)
            .setNegativeButton("取消",null).setPositiveButton("仅粘贴",(d,i)->{
                if(!running()||target!=session||command==null)return;
                if(direct)target.getEmulator().paste(line);
                else{
                    int start=command.getSelectionStart(),stop=command.getSelectionEnd();
                    command.getText().replace(Math.min(start,stop),Math.max(start,stop),line);
                    keyboard();
                }
            }).show();
    }

    private void preview(String text){
        if(text==null||text.trim().isEmpty()){a.toast("暂无输出");return;}
        boolean limited=text.length()>3000;
        int start=Math.max(0,text.length()-3000);
        if(Character.isLowSurrogate(text.charAt(start)))start++;
        EditText field=new EditText(a);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setTypeface(Typeface.MONOSPACE);field.setTextSize(13);field.setMaxLines(12);a.pad(field,18,8);
        field.setText(text.substring(start));
        AlertDialog.Builder b=new AlertDialog.Builder(a).setTitle(limited?"最近 3000 字":"终端输出")
            .setMessage("可编辑并移除敏感信息。内容不会自动发送。").setView(field).setNegativeButton("取消",null)
            .setNeutralButton("复制", (d,i)->copy(field.getText().toString()));
        if(a.composer.here()){
            String thread=a.opened;
            b.setPositiveButton("放入草稿",(d,i)->{
                String output=field.getText().toString().trim();
                if(output.isEmpty())return;
                Composer c=a.composer;
                String body="[手机本机终端]\n"+output;
                if(!c.here()||!thread.equals(a.opened)||!c.edit.isEnabled()||c.edit.length()+body.length()+1>8000){
                    a.toast("原对话不可输入或内容过长，请先复制");return;
                }
                c.appendText(body);c.save();
                if(panel!=null)panel.dismiss();
            });
        }
        b.show();
    }

    public void onTextChanged(TerminalSession s){
        if(s==session&&screen!=null&&screen.mTermSession==s)screen.onScreenUpdated();
    }
    public void onSessionFinished(TerminalSession s){
        if(s!=session)return;
        draft="";
        if(command!=null)command.setText("");
        renderState();
    }
    public void onCopyTextToClipboard(TerminalSession s,String text){
        if(s==session&&screen!=null&&screen.isSelectingText()&&text.equals(screen.getSelectedText()))copy(text);
    }
    public void onPasteTextFromClipboard(TerminalSession s){if(s==session&&visible())paste();}
    public void onColorsChanged(TerminalSession s){if(s==session&&screen!=null)screen.invalidate();}
    public void onSingleTapUp(MotionEvent e){keyboard();}
    public float onScale(float scale){
        if(screen!=null&&(scale>1.12f||scale<0.89f)){
            fontSize=Math.max(9,Math.min(22,fontSize+(scale>1?1:-1)));
            screen.setTextSize(a.dp(fontSize));return 1;
        }
        return scale;
    }
    public boolean onKeyDown(int code,KeyEvent event,TerminalSession s){
        if(code==KeyEvent.KEYCODE_ENTER&&!running()){connect();return true;}
        return false;
    }
    public boolean isTerminalViewSelected(){return direct;}
    public boolean shouldBackButtonBeMappedToEscape(){return false;}
    public boolean shouldEnforceCharBasedInput(){return true;}
    public boolean shouldUseCtrlSpaceWorkaround(){return false;}
    public boolean onKeyUp(int code,KeyEvent event){return false;}
    public boolean onLongPress(MotionEvent event){return false;}
    public boolean readControlKey(){return false;}
    public boolean readAltKey(){return false;}
    public boolean readShiftKey(){return false;}
    public boolean readFnKey(){return false;}
    public boolean onCodePoint(int cp,boolean ctrl,TerminalSession s){return false;}
    public Integer getTerminalCursorStyle(){return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;}
    public void onEmulatorSet(){}
    public void copyModeChanged(boolean copying){}
    public void onBell(TerminalSession s){}
    public void onTitleChanged(TerminalSession s){}
    public void onTerminalCursorStateChange(boolean state){}
    public void setTerminalShellPid(TerminalSession s,int pid){}
    // Avoid logging input or terminal output.
    public void logError(String tag,String message){}
    public void logWarn(String tag,String message){}
    public void logInfo(String tag,String message){}
    public void logDebug(String tag,String message){}
    public void logVerbose(String tag,String message){}
    public void logStackTraceWithMessage(String tag,String message,Exception e){}
    public void logStackTrace(String tag,Exception e){}
}
