package local.suixing.codex;

import android.content.*;
import android.hardware.usb.*;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.util.*;
import org.json.*;

/** Discovery never opens USB endpoints or reads files. Only the system picker grants access. */
final class Drives {
    static final String PROVIDER="com.android.externalstorage.documents";
    final List<StorageVolume> mounted=new ArrayList<>();
    boolean reader,unsupported;
    int serial;
    Drives(Context c){
        StorageManager storage=c.getSystemService(StorageManager.class);
        if(storage!=null)for(StorageVolume v:storage.getStorageVolumes()){
            if(v.isPrimary()||!v.isRemovable())continue;
            String state=v.getState();
            if(Environment.MEDIA_MOUNTED.equals(state)||Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))mounted.add(v);
            if(Environment.MEDIA_UNMOUNTABLE.equals(state)||Environment.MEDIA_NOFS.equals(state))unsupported=true;
        }
        try{
            UsbManager usb=c.getSystemService(UsbManager.class);
            if(usb!=null)for(UsbDevice d:usb.getDeviceList().values()){
                int vid=d.getVendorId(),pid=d.getProductId();
                if(vid==0x1a86&&pid==0x7523)serial++;
                if((vid==0x14cd&&pid==0x1212)||d.getDeviceClass()==UsbConstants.USB_CLASS_MASS_STORAGE)reader=true;
                for(int i=0;i<d.getInterfaceCount();i++)
                    if(d.getInterface(i).getInterfaceClass()==UsbConstants.USB_CLASS_MASS_STORAGE)reader=true;
            }
        }catch(RuntimeException ignored){}
    }
    static String key(StorageVolume v){return v.getUuid()==null?"":v.getUuid();}
    static String label(Context c,StorageVolume v){
        String name=v.getDescription(c);
        return (name==null?"外接存储":name)+(key(v).isEmpty()?"":" · "+key(v));
    }
    static String location(String tree){
        if(tree.isEmpty())return "";
        Uri uri=Uri.parse(tree);
        if(!PROVIDER.equals(uri.getAuthority()))return "系统文件提供程序中的所选目录";
        String[] id=DocumentsContract.getTreeDocumentId(uri).split(":",2);
        String name=id[0].equalsIgnoreCase("primary")?"手机内部存储":id[0];
        return name+" / "+(id.length>1?id[1]:"");
    }
    static boolean persisted(Context c,String tree){
        if(tree.isEmpty())return false;
        for(UriPermission p:c.getContentResolver().getPersistedUriPermissions())
            if(p.isReadPermission()&&tree.equals(p.getUri().toString()))return true;
        return false;
    }
    static String state(boolean mounted,boolean unsupported,boolean reader,boolean saved,boolean granted,boolean detached){
        if(saved&&granted&&!detached)return "ready";
        if(mounted)return "select";
        if(unsupported)return "unsupported";
        if(reader)return "reader";
        if(detached)return "detached";
        return saved?"expired":"empty";
    }
    JSONObject status(Context c,boolean port)throws Exception{
        if(port)return new JSONObject().put("count",serial);
        JSONArray volumes=new JSONArray();
        for(StorageVolume v:mounted)volumes.put(new JSONObject().put("key",key(v)).put("label",label(c,v))
            .put("readOnly",Environment.MEDIA_MOUNTED_READ_ONLY.equals(v.getState())));
        String tree=ExternalFiles.tree(c);
        boolean detached=false;
        if(!tree.isEmpty())try{ExternalFiles.mounted(c,Uri.parse(tree));}catch(IOException e){detached=true;}
        return new JSONObject().put("saved",ExternalFiles.bookmarks(c).size()).put("volumes",volumes).put("folder",location(tree))
            .put("state",state(!mounted.isEmpty(),unsupported,reader,!tree.isEmpty(),persisted(c,tree),detached));
    }
    Intent picker(String key)throws IOException{
        StorageVolume target=null;
        if(!key.isEmpty()){
            for(StorageVolume v:mounted)if(key.equals(key(v)))target=v;
            if(target==null)throw new IOException("DETACHED · 设备已更换，请刷新");
        }else if(mounted.size()==1)target=mounted.get(0);
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        if(target!=null){
            if(Build.VERSION.SDK_INT>=29)i=target.createOpenDocumentTreeIntent();
            else if(!key(target).isEmpty())i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildRootUri(PROVIDER,key(target)));
        }
        return i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            |Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
    }
}
