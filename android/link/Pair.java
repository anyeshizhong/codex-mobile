package local.suixing.codex;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.*;
import android.security.keystore.*;
import android.util.Base64;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.*;

public class Pair extends ContentProvider {
    static final String ALIAS="suixing.v1";
    static final SecureRandom random=new SecureRandom();
    static byte[] bytes(int n){byte[] b=new byte[n];random.nextBytes(b);return b;}
    static synchronized SecretKey storage() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(!ks.containsAlias(ALIAS)){
            KeyGenerator g=KeyGenerator.getInstance("AES","AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
              .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build());
            return g.generateKey();
        }
        return (SecretKey)ks.getKey(ALIAS,null);
    }
    static byte[] encrypt(SecretKey k,byte[] aad,byte[] plain)throws Exception{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,k);
        c.updateAAD(aad);byte[] b=c.doFinal(plain);byte[] out=Arrays.copyOf(c.getIV(),12+b.length);
        System.arraycopy(b,0,out,12,b.length);return out;
    }
    static byte[] decrypt(SecretKey k,byte[] aad,byte[] b)throws Exception{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,k,new GCMParameterSpec(128,b,0,12));c.updateAAD(aad);
        return c.doFinal(b,12,b.length-12);
    }
    // Keep large records out of legacy hardware keystore operations. Each record
    // has its own AES key, wrapped by AndroidKeyStore and bound to the file name.
    static final byte[] FORMAT={83,88,82,69,67,48,48,49};
    static byte[] seal(SecretKey root,byte[] aad,byte[] data)throws Exception{
        byte[] key=bytes(32);
        try{
            byte[] wrapped=encrypt(root,aad,key);
            byte[] payload=encrypt(new SecretKeySpec(key,"AES"),aad,data);
            return java.nio.ByteBuffer.allocate(8+wrapped.length+payload.length)
                .put(FORMAT).put(wrapped).put(payload).array();
        }finally{Arrays.fill(key,(byte)0);}
    }
    static byte[] open(SecretKey root,byte[] aad,byte[] data)throws Exception{
        if(!Arrays.equals(Arrays.copyOf(data,8),FORMAT))return decrypt(root,aad,data);
        if(data.length<96)throw new GeneralSecurityException("Incomplete record");
        byte[] key=decrypt(root,aad,Arrays.copyOfRange(data,8,68));
        try{return decrypt(new SecretKeySpec(key,"AES"),aad,Arrays.copyOfRange(data,68,data.length));}
        finally{Arrays.fill(key,(byte)0);}
    }
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("local",0);}
    static byte[] key(Context c)throws Exception{
        String s=prefs(c).getString("link",null);
        return s==null?null:decrypt(storage(),new byte[]{1},Base64.decode(s,2));
    }
    public synchronized Bundle call(String method,String arg,Bundle extra){
        if(Binder.getCallingUid()!=2000||!"pair".equals(method))throw new SecurityException();
        long id=Binder.clearCallingIdentity();
        try{
            SharedPreferences p=prefs(getContext());
            if(p.contains("link"))throw new SecurityException("Already paired");
            byte[] k=bytes(32);
            if(!p.edit().putString("link",Base64.encodeToString(encrypt(storage(),new byte[]{1},k),2)).commit())
                throw new IllegalStateException();
            Bundle b=new Bundle();b.putString("paired",Base64.encodeToString(k,2));return b;
        } catch(Exception e){throw new IllegalStateException(e);}
        finally{Binder.restoreCallingIdentity(id);}
    }
    public boolean onCreate(){return true;}
    public String getType(Uri u){return null;}
    public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
    public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
    public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}

class Store {
    final SQLiteDatabase db;
    final Context ctx;
    Store(Context c){
        ctx=c;db=c.openOrCreateDatabase("local.db",0,null);
        db.execSQL("CREATE TABLE IF NOT EXISTS chats(id TEXT PRIMARY KEY, rev TEXT, stamp INTEGER, header BLOB, body BLOB)");
        db.execSQL("CREATE TABLE IF NOT EXISTS pictures(chat TEXT,turn TEXT,ref TEXT,body BLOB,PRIMARY KEY(chat,turn,ref))");
        db.execSQL("CREATE TABLE IF NOT EXISTS checks(chat TEXT,turn TEXT,body BLOB,PRIMARY KEY(chat,turn))");
    }
    JSONObject versions()throws Exception{
        JSONObject o=new JSONObject();
        try(Cursor cur=db.rawQuery("SELECT id,rev FROM chats",null)){
            while(cur.moveToNext())o.put(cur.getString(0),cur.getString(1));
        }return o;
    }
    static byte[] aad(String id,int field)throws Exception{return (id+":"+field).getBytes("UTF-8");}
    List<JSONObject> headers()throws Exception{
        List<JSONObject> all=new ArrayList<>();SecretKey k=Pair.storage();
        try(Cursor cur=db.rawQuery("SELECT id,header FROM chats ORDER BY stamp DESC",null)){
            while(cur.moveToNext())all.add(new JSONObject(new String(Pair.decrypt(k,aad(cur.getString(0),0),cur.getBlob(1)),"UTF-8")));
        }return all;
    }
    void savePhotos(JSONObject q,String chat,String turn)throws Exception{
        if(chat.isEmpty()||turn.isEmpty())return;
        JSONObject captures=q.optJSONObject("captures");
        if(captures==null)captures=new JSONObject();
        if(!q.optString("image").isEmpty())captures.put(q.getString("id"),q.getString("image"));
        for(Iterator<String> it=captures.keys();it.hasNext();){
            String ref=it.next();
            byte[] jpg=Base64.decode(captures.getString(ref),Base64.NO_WRAP);
            if(jpg.length==0||jpg.length>1000000)continue;
            byte[] body=Pair.seal(Pair.storage(),aad(chat+":"+turn+":"+ref,3),jpg);
            db.execSQL("INSERT OR IGNORE INTO pictures VALUES(?,?,?,?)",new Object[]{chat,turn,ref,body});
        }
    }
    byte[] photo(String chat,String turn,String ref)throws Exception{
        try(Cursor cur=db.rawQuery("SELECT body FROM pictures WHERE chat=? AND turn=? AND ref=?",new String[]{chat,turn,ref})){
            if(!cur.moveToFirst())throw new java.io.FileNotFoundException();
            return Pair.open(Pair.storage(),aad(chat+":"+turn+":"+ref,3),cur.getBlob(0));
        }
    }
    void saveCheck(String id,String turn,String summary)throws Exception{
        if(id.isEmpty()||turn.isEmpty())return;
        byte[] body=Pair.seal(Pair.storage(),aad(id+":"+turn,2),summary.getBytes("UTF-8"));
        db.execSQL("INSERT OR REPLACE INTO checks VALUES(?,?,?)",new Object[]{id,turn,body});
    }
    JSONArray messages(String id)throws Exception{
        SecretKey key=Pair.storage();
        JSONArray messages;
        try(Cursor cur=db.rawQuery("SELECT body FROM chats WHERE id=?",new String[]{id})){
            if(!cur.moveToNext())return new JSONArray();
            messages=new JSONArray(new String(Pair.open(key,aad(id,1),cur.getBlob(0)),"UTF-8"));
        }
        Map<String,JSONArray> images=new HashMap<>();
        try(Cursor cur=db.rawQuery("SELECT turn,ref FROM pictures WHERE chat=? ORDER BY rowid",new String[]{id})){
            while(cur.moveToNext())images.computeIfAbsent(cur.getString(0),k->new JSONArray()).put(cur.getString(1));
        }
        Map<String,JSONObject> last=new HashMap<>();
        for(int i=0;i<messages.length();i++){
            JSONObject m=messages.getJSONObject(i);
            if("u".equals(m.optString("role"))&&m.has("turn")){
                JSONArray refs=images.remove(m.optString("turn"));
                if(refs!=null)m.put("refs",refs);
            }
            if(m.has("turn")&&"a".equals(m.optString("role")))last.put(m.getString("turn"),m);
        }
        if(!last.isEmpty())try(Cursor cur=db.rawQuery("SELECT turn,body FROM checks WHERE chat=?",new String[]{id})){
            while(cur.moveToNext()){
                String turn=cur.getString(0);
                if(last.containsKey(turn))try{
                    last.get(turn).put("checks",new String(Pair.open(key,aad(id+":"+turn,2),cur.getBlob(1)),"UTF-8"));
                }catch(Exception ignored){}
            }
        }
        return messages;
    }
    void apply(JSONObject delta)throws Exception{
        JSONArray changes=delta.getJSONArray("chats"),drop=delta.getJSONArray("drop");SecretKey k=Pair.storage();
        db.beginTransaction();
        try{
            for(int i=0;i<drop.length();i++){
                String[] args={drop.getString(i)};
                db.delete("chats","id=?",args);
                db.delete("checks","chat=?",args);
                db.delete("pictures","chat=?",args);
            }
            for(int i=0;i<changes.length();i++){
                JSONObject h=changes.getJSONObject(i);String id=h.getString("id");
                JSONArray msgs=h.getJSONArray("messages");h.remove("messages");
                byte[] body=Pair.seal(k,aad(id,1),msgs.toString().getBytes("UTF-8"));
                if(body.length>1750000)throw new Exception("会话过大");
                db.execSQL("INSERT OR REPLACE INTO chats VALUES(?,?,?,?,?)",new Object[]{
                    id,h.getString("rev"),h.getLong("time"),Pair.encrypt(k,aad(id,0),h.toString().getBytes("UTF-8")),body});
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        Pair.prefs(ctx).edit().putLong("last",System.currentTimeMillis()).apply();
    }
}
