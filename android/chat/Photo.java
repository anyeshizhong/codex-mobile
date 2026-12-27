package local.suixing.codex;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import java.io.*;

public class Photo extends ContentProvider {
    static final Uri URI=Uri.parse("content://local.suixing.codex.capture/photo.jpg");
    static File file(Context c){return new File(c.getCacheDir(),"photo.jpg");}
    public boolean onCreate(){return true;}
    public String getType(Uri uri){return "image/jpeg";}
    public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!URI.equals(uri))throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(getContext()),ParcelFileDescriptor.parseMode(mode));
    }
    public Cursor query(Uri u,String[] p,String s,String[] a,String o){
        MatrixCursor c=new MatrixCursor(new String[]{"_display_name","_size"});
        c.addRow(new Object[]{"photo.jpg",file(getContext()).length()});return c;
    }
    public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
    public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}
