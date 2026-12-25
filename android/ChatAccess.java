package local.suixing.codex;

import android.app.AlertDialog;
import android.widget.*;
import java.util.*;

/** Grants are local to a conversation and the current app process, never synced from history. */
final class ChatAccess {
    private static final Map<String,Integer> grants=new HashMap<>();
    static synchronized boolean phone(String tid){return (grants.getOrDefault(tid,0)&1)!=0;}
    static synchronized boolean pc(String tid){return (grants.getOrDefault(tid,0)&2)!=0;}
    static synchronized void set(String tid,int flags){
        if(flags==0)grants.remove(tid);else grants.put(tid,flags);
    }
    static synchronized void migrate(String tid,String canonical){
        Integer flags=grants.remove(tid);
        if(flags!=null)grants.put(canonical,flags);
    }
    static void render(Main a,String tid){
        boolean mobile=phone(tid),desktop=pc(tid);
        a.access.setText(mobile?(desktop?"双端全权":"手机全权"):(desktop?"电脑全权":"权限"));
        a.access.setTextColor(mobile||desktop?0xff934200:Main.green);
        a.access.setBackground(a.pill(mobile||desktop?0xffffebd2:Main.mint,12));
    }
    static void options(Main a,String tid){
        LinearLayout box=a.box(false);a.pad(box,20,10);
        CheckBox mobile=new CheckBox(a),desktop=new CheckBox(a);
        mobile.setText("手机完全访问");desktop.setText("电脑完全访问");
        mobile.setChecked(phone(tid));desktop.setChecked(pc(tid));
        box.addView(mobile);
        box.addView(a.text("允许读写随行可访问的文件，运行内置 Python 和 Shell。代码能访问应用私有数据和网络。拍照和录音 仍单独确认。",14,Main.sub,false));
        a.gap(box,12);box.addView(desktop);
        box.addView(a.text("从下一条消息起，允许电脑以当前账户权限执行命令、联网和修改文件。已由电脑接管的对话沿用桌面设置。",14,Main.sub,false));
        a.gap(box,12);
        box.addView(a.text("仅此对话，进程结束后失效。开启后不再逐次确认，可能删除文件或泄露数据。取消勾选并保存可关闭，已开始的任务请点停止。",13,0xff9b4217,false));
        ScrollView scroll=new ScrollView(a);scroll.addView(box);
        AlertDialog d=new AlertDialog.Builder(a).setTitle("本对话的权限").setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton("保存",(dlg,i)->{
                if(!a.composer.here()||!tid.equals(a.opened)){a.toast("对话已切换，请重新设置");return;}
                set(tid,(mobile.isChecked()?1:0)|(desktop.isChecked()?2:0));
                render(a,tid);
            }).show();
        d.getButton(-1).setFilterTouchesWhenObscured(true);
    }
}
