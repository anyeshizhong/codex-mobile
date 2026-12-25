package local.suixing.codex;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Resolve display names one level at a time, never accept a document URI from a page. */
final class ExternalFiles {
    static final String KEY="external.tree.v1";
    static final int PICK=711, READ=Intent.FLAG_GRANT_READ_URI_PERMISSION;
    static final String[] COL={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE};
    static Intent picker(){
        return new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(READ|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
    }
    static String tree(Context c){return Pair.prefs(c).getString(KEY,"");}
    static void remember(Context c,Intent data)throws Exception{
        Uri uri=data==null?null:data.getData();
        if(uri==null||!DocumentsContract.isTreeUri(uri)||(data.getFlags()&READ)==0)
            throw new IOException("DENIED · 未授权目录");
        String old=tree(c);
        c.getContentResolver().takePersistableUriPermission(uri,READ);
        if(!Pair.prefs(c).edit().putString(KEY,uri.toString()).commit())
            throw new IOException("无法保存授权");
        if(!old.equals(uri.toString()))release(c,old);
    }
    static void release(Context c,String old){
        if(!old.isEmpty())try{c.getContentResolver().releasePersistableUriPermission(Uri.parse(old),READ);}
        catch(SecurityException ignored){}
    }
    static void forget(Context c){
        String old=tree(c);Pair.prefs(c).edit().remove(KEY).apply();release(c,old);
    }
    static String[] parts(String path)throws IOException{
        if(path.isEmpty())return new String[0];
        String[] names=path.split("/",-1);
        if(path.length()>512||names.length>16||path.indexOf('\\')>=0||path.matches("(?s).*\\p{Cntrl}.*"))
            throw new IOException("PATH · 目录层级过深或名称无效");
        for(String name:names)if(name.isEmpty()||name.equals(".")||name.equals(".."))
            throw new IOException("PATH · 只允许所选目录下的相对路径");
        return names;
    }
    static String volume(Context c,Uri uri){
        if(!"com.android.externalstorage.documents".equals(uri.getAuthority()))return "";
        String id=DocumentsContract.getTreeDocumentId(uri).split(":",2)[0];
        if(id.equalsIgnoreCase("primary")||id.equalsIgnoreCase("home"))return "";
        for(StorageVolume v:c.getSystemService(StorageManager.class).getStorageVolumes())
            if(id.equalsIgnoreCase(v.getUuid()))return v.getState();
        return Environment.MEDIA_REMOVED;
    }
    static void mounted(Context c,Uri uri)throws IOException{
        String state=volume(c,uri);
        if(state.equals(Environment.MEDIA_UNMOUNTABLE)||state.equals(Environment.MEDIA_NOFS))
            throw new IOException("UNSUPPORTED · 系统无法挂载此文件系统");
        if(!state.isEmpty()&&!state.equals(Environment.MEDIA_MOUNTED)&&!state.equals(Environment.MEDIA_MOUNTED_READ_ONLY))
            throw new IOException("DETACHED · 设备已拔出或尚未挂载");
    }
    static JSONObject query(Context c,String grant,String op,String path)throws Exception{
        if(grant.isEmpty()||!grant.equals(tree(c)))throw new IOException("DENIED · 请在外接文件中选择目录");
        Uri uri=Uri.parse(grant);
        ContentResolver resolver=c.getContentResolver();
        mounted(c,uri);
        boolean allowed=false;
        for(UriPermission p:resolver.getPersistedUriPermissions())if(p.getUri().equals(uri)&&p.isReadPermission())allowed=true;
        if(!allowed)throw new IOException("DENIED · 授权已失效，请重新选择目录");
        try{
            String id=DocumentsContract.getTreeDocumentId(uri);
            String[] names=parts(path);
            boolean read="read".equals(op);
            if(!read&&!"list".equals(op))throw new IOException("READ_ONLY · 仅允许列目录和读取");
            if(read&&names.length==0)throw new IOException("PATH · 请选择文件");
            for(int level=0;level<=names.length;level++){
                if(!grant.equals(tree(c)))throw new IOException("DENIED · 授权已更换");
                if(level==names.length&&read){
                    Uri doc=DocumentsContract.buildDocumentUriUsingTree(uri,id);
                    try(InputStream in=resolver.openInputStream(doc)){
                        if(in==null)throw new FileNotFoundException();
                        byte[] buf=new byte[8193];int n=0,k;
                        while(n<buf.length&&(k=in.read(buf,n,buf.length-n))>0)n+=k;
                        String text=new String(buf,0,Math.min(n,8192),StandardCharsets.UTF_8);
                        if(text.indexOf(0)>=0)throw new IOException("BINARY · 仅预览 UTF-8 文本");
                        return new JSONObject().put("text",text).put("truncated",n>8192);
                    }
                }
                JSONArray rows=new JSONArray();int length=0;String next=null;boolean more=false;
                Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(uri,id);
                try(Cursor cursor=resolver.query(children,COL,null,null,null)){
                    if(cursor==null)throw new FileNotFoundException();
                    while(cursor.moveToNext()){
                        String name=cursor.getString(1);
                        if(name==null)continue;
                        boolean dir=Document.MIME_TYPE_DIR.equals(cursor.getString(2));
                        if(level<names.length){
                            if(!name.equals(names[level]))continue;
                            if(next!=null)throw new IOException("AMBIGUOUS · 目录含重名项目");
                            if(dir==(read&&level==names.length-1))throw new IOException("PATH · 文件类型不符");
                            next=cursor.getString(0);
                        }else{
                            if(rows.length()>=100||(length+=JSONObject.quote(name).length())>18000){more=true;break;}
                            rows.put(new JSONObject().put("name",name).put("dir",dir)
                                .put("size",cursor.isNull(3)?-1:cursor.getLong(3)));
                        }
                    }
                }
                if(level==names.length)return new JSONObject().put("items",rows).put("truncated",more)
                    .put("readOnly",true).put("volumeReadOnly",Environment.MEDIA_MOUNTED_READ_ONLY.equals(volume(c,uri)));
                if(next==null)throw new IOException("NOT_FOUND · 没有此文件或目录");
                id=next;
            }
            throw new FileNotFoundException();
        }catch(SecurityException e){throw new IOException("DENIED · 目录授权不可用，请重新选择");}
        catch(FileNotFoundException|IllegalArgumentException e){
            mounted(c,uri);throw new IOException("UNAVAILABLE · 文件已移除或系统不支持此目录");
        }catch(IOException e){mounted(c,uri);throw e;}
    }
}
