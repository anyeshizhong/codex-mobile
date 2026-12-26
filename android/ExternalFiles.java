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
    static final String BOOKMARKS="external.volumes.v1";
    // The reader can stay the same when the card changes. Match only a storage volume ID.
    static String volumeId(String tree){
        if(tree.isEmpty())return "";
        Uri uri=Uri.parse(tree);
        if(!Drives.PROVIDER.equals(uri.getAuthority()))return "";
        String id=DocumentsContract.getTreeDocumentId(uri).split(":",2)[0];
        return id.equalsIgnoreCase("primary")||id.equalsIgnoreCase("home")?"":id.toUpperCase(Locale.ROOT);
    }
    static Map<String,String> bookmarks(Context c){
        SharedPreferences prefs=Pair.prefs(c);
        Map<String,String> saved=new TreeMap<>();
        for(String tree:prefs.getStringSet(BOOKMARKS,Collections.emptySet()))saved.put(volumeId(tree),tree);
        String latest=prefs.getString(KEY,"");
        if(!latest.isEmpty())saved.put(volumeId(latest),latest);
        return saved;
    }
    static String select(Map<String,String> saved,String latest,List<String> ids){
        if(ids.size()==1&&!ids.get(0).isEmpty()){
            String match=saved.get(ids.get(0).toUpperCase(Locale.ROOT));
            return match==null?"":match;
        }
        return latest;
    }
    static List<String> mountedIds(Context c){
        List<String> ids=new ArrayList<>();
        for(StorageVolume v:c.getSystemService(StorageManager.class).getStorageVolumes())
            if(!v.isPrimary()&&v.isRemovable()&&(Environment.MEDIA_MOUNTED.equals(v.getState())
                ||Environment.MEDIA_MOUNTED_READ_ONLY.equals(v.getState())))ids.add(Drives.key(v));
        return ids;
    }
    static String tree(Context c){
        Map<String,String> saved=bookmarks(c);
        String latest=Pair.prefs(c).getString(KEY,"");
        if(saved.isEmpty())return "";
        if(!latest.isEmpty()&&!Drives.PROVIDER.equals(Uri.parse(latest).getAuthority()))return latest;
        return select(saved,latest,mountedIds(c));
    }
    static boolean save(Context c,Map<String,String> saved,String latest){
        return Pair.prefs(c).edit().putString(KEY,latest)
            .putStringSet(BOOKMARKS,new HashSet<>(saved.values())).commit();
    }
    static void remember(Context c,Intent data)throws Exception{
        Uri uri=data==null?null:data.getData();
        if(uri==null||!DocumentsContract.isTreeUri(uri)||(data.getFlags()&READ)==0)
            throw new IOException("DENIED · 未授权目录");
        String tree=uri.toString(),id=volumeId(tree);
        List<String> ids=mountedIds(c);
        if(Drives.PROVIDER.equals(uri.getAuthority())&&ids.size()==1&&!ids.get(0).isEmpty()
            &&!ids.get(0).equalsIgnoreCase(id))
            throw new IOException("请选择外接存储里的文件夹，未更改原授权");
        Map<String,String> saved=bookmarks(c);
        String old=saved.put(id,tree);
        if(saved.size()>32)throw new IOException("请先清理不再使用的目录授权（最多 32 个）");
        c.getContentResolver().takePersistableUriPermission(uri,READ);
        if(!save(c,saved,tree)){
            if(!tree.equals(old))release(c,tree);
            throw new IOException("无法保存授权");
        }
        if(old!=null&&!tree.equals(old))release(c,old);
    }
    static void release(Context c,String old){
        if(!old.isEmpty())try{c.getContentResolver().releasePersistableUriPermission(Uri.parse(old),READ);}
        catch(SecurityException ignored){}
    }
    static void forget(Context c,String old)throws IOException{
        Map<String,String> saved=bookmarks(c);
        if(!saved.values().remove(old))throw new IOException("授权已变化，请刷新");
        String latest=Pair.prefs(c).getString(KEY,"");
        if(old.equals(latest))latest="";
        if(!save(c,saved,latest))throw new IOException("无法保存授权设置");
        release(c,old);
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
        if(!Drives.persisted(c,grant))throw new IOException("DENIED · 授权已失效，请重新选择目录");
        try{
            String id=DocumentsContract.getTreeDocumentId(uri);
            String[] names=parts(path);
            boolean read="read".equals(op);
            if(!read&&!"list".equals(op))throw new IOException("READ_ONLY · 仅允许列目录和读取");
            if(read&&names.length==0)throw new IOException("PATH · 请选择文件");
            for(int level=0;level<=names.length;level++){
                if(!bookmarks(c).containsValue(grant))throw new IOException("DENIED · 授权已更换");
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
