"""Run the real registry against synthetic per-file storage and Android-compatible JSON."""
import hashlib
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(r"C:\Program Files (x86)\Android\openjdk\jdk-17.0.14\bin")
JSON = ROOT / "out/android-json.jar"
URL = ("https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/"
       "0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar")
DIGEST = "dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79"
HARNESS = r"""
package local.suixing.codex;
import java.util.*;
import android.content.Context;
import org.json.*;
class Composer {
    static int programs;
    static boolean failCommit;
    static JSONObject read(Context c,String file)throws Exception{
        if(file.startsWith("app-"))programs++;
        return new JSONObject(c.files.getOrDefault(file,"{}"));
    }
    static void write(Context c,String file,JSONObject data)throws Exception{
        if(file.equals(AppRegistry.BOOK)&&failCommit)throw new java.io.IOException();
        c.files.put(file,data.toString());
    }
}
class CanvasShelf {static boolean valid(JSONObject s){return s!=null;}}
public class TestRegistry {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        Context c=new Context();
        String key=UUID.randomUUID().toString();
        String src="```python backend\ndef handle(d): return d\n```\n```html\n<title>电机</title>\n```";
        JSONObject old=new JSONObject().put(key,new JSONObject().put("title","motor").put("text",src).put("python",true));
        Composer.write(c,AppRegistry.BOOK,old);
        AppRegistry.saveState(c,key,new JSONObject().put("rpm",700));
        Composer.failCommit=true;
        try{AppRegistry.list(c);throw new AssertionError();}catch(java.io.IOException expected){}
        check(Composer.read(c,AppRegistry.BOOK).has(key));
        Composer.failCommit=false;
        check(AppRegistry.list(c).length()==1);
        check(AppRegistry.get(c,key,1).getString("text").equals(src));
        check(AppRegistry.capabilities(c,true).getJSONObject(0).getString("actions").equals("open"));
        AppRegistry.describe(c,key,1,"Set rpm");
        check(AppRegistry.capabilities(c,true).getJSONObject(0).getString("actions").contains("call"));
        AppRegistry.organize(c,key,true);
        AppRegistry.organize(c,key,false);
        check(!AppRegistry.capabilities(c,true).toString().contains("recent"));
        check(AppRegistry.install(c,key,1,"motor","Set rpm",src,null).equals(key));
        check(AppRegistry.index(c).getJSONObject(key).getBoolean("pinned"));
        check(Composer.read(c,AppRegistry.SETTINGS).getJSONObject(key).getInt("rpm")==700);
        try{AppRegistry.get(c,key,1);throw new AssertionError();}catch(java.io.IOException stale){}
        check(!c.files.containsKey(AppRegistry.filename(key,1)));
        for(int i=1;i<100;i++)AppRegistry.install(c,"",0,"x"+i,"",src,null);
        Composer.programs=0;
        check(AppRegistry.list(c).length()==100);
        check(AppRegistry.capabilities(c,false).length()==3);
        check(AppRegistry.capabilities(c,false).toString().contains("serial"));
        String menu=AppRegistry.capabilities(c,true).toString();
        check(Composer.programs==0&&!menu.contains("handle(")&&!menu.contains("\"rpm\":700"));
        check(AppRegistry.get(c,key,2).getInt("version")==2&&Composer.programs==1);
        try{AppRegistry.install(c,"",0,"extra","",src,null);throw new AssertionError();}catch(java.io.IOException full){}
        AppRegistry.remove(c,key,2);
        check(!Composer.read(c,AppRegistry.SETTINGS).has(key)&&AppRegistry.list(c).length()==99);
        System.out.println("Migration/retry, stable IDs, version gate, settings, 100 lazy entries and removal OK");
    }
}
"""
CONTEXT = """package android.content;
public class Context {
    public java.util.HashMap<String,String> files=new java.util.HashMap<>();
    public boolean deleteFile(String f){return files.remove(f)!=null;}
}
"""

if __name__ == "__main__":
    if not JSON.exists():
        JSON.parent.mkdir(exist_ok=True)
        subprocess.run(["curl.exe","-fsSL",URL,"-o",JSON],check=True)
    if hashlib.sha256(JSON.read_bytes()).hexdigest()!=DIGEST:
        raise RuntimeError("test dependency checksum mismatch")
    with tempfile.TemporaryDirectory() as folder:
        src = Path(folder)/"TestRegistry.java"
        ctx = Path(folder)/"Context.java"
        src.write_text(HARNESS,"utf8")
        ctx.write_text(CONTEXT,"utf8")
        subprocess.run([JDK/"javac.exe","--release","8","-encoding","UTF-8","-cp",JSON,"-d",folder,
                        src,ctx,ROOT/"android/apps/AppRegistry.java",ROOT/"android/chat/WebPolicy.java"],check=True)
        subprocess.run([JDK/"java.exe","-cp",f"{folder};{JSON}","local.suixing.codex.TestRegistry"],check=True)
