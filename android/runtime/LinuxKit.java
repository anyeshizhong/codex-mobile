package local.suixing.codex;

import android.content.Context;
import android.system.Os;
import android.util.Log;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

/** Minimal Debian userspace. All executable code comes from PackageManager's native library directory. */
final class LinuxKit {
    static final String VERSION="debian12-1";
    static final String COMMANDS="bash sh make busybox ar arch awk base64 basename bc bunzip2 bzcat bzip2 cat chmod clear cmp cp cpio crc32 cut date dd df diff dirname dos2unix du echo env expand expr false find fold free grep gunzip gzip head hexdump id less ln ls md5sum mkdir mktemp more mv nl nproc od paste patch printf pwd readlink realpath rm rmdir sed seq sha1sum sha256sum sha512sum sleep sort stat strings tail tar tee test touch tr true uname uniq unzip wc which whoami xargs xz xzcat yes";
    static final String[] LIBS={"libc.so.6:c","libdl.so.2:dl","libm.so.6:m","libpthread.so.0:pthread",
        "libresolv.so.2:resolv","libtinfo.so.6:tinfo"};
    static File root(Context c){return new File(c.getFilesDir(),VERSION);}
    static File launcher(Context c){return PhoneRuntime.lib(c,"linux");}
    static boolean available(Context c){return launcher(c).isFile()&&PhoneRuntime.lib(c,"d_bash").isFile();}
    static void link(File f,File target)throws Exception{
        if(!target.isFile())throw new IOException("缺少 Linux 组件");
        if(Files.isSymbolicLink(f.toPath())){
            if(target.getAbsolutePath().equals(Os.readlink(f.getPath())))return;
            Files.delete(f.toPath());
        }
        Os.symlink(target.getAbsolutePath(),f.getPath());
    }
    private static boolean ready;
    static synchronized void prepare(Context c)throws Exception{
        if(ready)return;
        File dir=root(c),bin=new File(dir,"bin"),lib=new File(dir,"lib"),term=new File(dir,"share/terminfo/x");
        for(File f:new File[]{dir,bin,lib,new File(dir,"share"),new File(dir,"share/terminfo"),term,new File(dir,"home")}){
            if(Files.isSymbolicLink(f.toPath()))throw new IOException("Linux 目录不能是链接");
            PhoneRuntime.mkdir(f);
        }
        for(String entry:LIBS){
            String[] v=entry.split(":");
            link(new File(lib,v[0]),PhoneRuntime.lib(c,"d_"+v[1]));
        }
        for(String name:COMMANDS.split(" "))link(new File(bin,name),launcher(c));
        File info=new File(term,"xterm-256color");
        if(!info.isFile())try(InputStream in=c.getAssets().open("debian/xterm-256color")){
            Files.copy(in,info.toPath());
        }
        link(new File(PhoneRuntime.prefix(c),"bin/linux"),launcher(c));
        ready=true;
    }
    static volatile String status="尚未自检";
    private static boolean started;
    static synchronized void start(Context context){
        if(started||!available(context))return;
        started=true;
        Context c=context.getApplicationContext();
        status="正在自检";
        new Thread(()->{
            try{
                PhoneRuntime.prepare(c);
                prepare(c);
                test(c);
                status="Debian 12 · Bash、BusyBox、Make 自检通过";
            }catch(Exception e){status="Linux 自检失败 · "+e.getMessage();}
            Log.i("SuixingLinux",status);
        },"sx-linux-check").start();
    }
    static void test(Context c)throws Exception{
        File parent=PhoneRuntime.scoped()?PhoneRuntime.project(c):c.getCacheDir();
        if(Files.isSymbolicLink(parent.toPath()))throw new IOException("项目目录不能是链接");
        PhoneRuntime.mkdir(parent);
        Path work=Files.createTempDirectory(parent.toPath(),".sx-test-");
        try{
            String script="set -euo pipefail\n"+
                "test -n \"$BASH_VERSION\"\n"+
                "printf '1\\n2\\n3\\n' > numbers\n"+
                "test \"$(busybox cat numbers | awk '{s+=$1} END{print s}')\" = 6\n"+
                "printf 'all:\\n\\t@printf done > result\\n' | make -s -f -\n"+
                "test \"$(cat result)\" = done\n"+
                "test \"$(python -c 'print(6*7)')\" = 42\n"+
                "printf 'OK'";
            ProcessBuilder pb=new ProcessBuilder(launcher(c).getPath(),"--noprofile","--norc","-c",script)
                .directory(work.toFile()).redirectErrorStream(true);
            pb.environment().clear();pb.environment().putAll(PhoneRuntime.env(c,work.toFile()));
            Process p=pb.start();
            try{
                if(!p.waitFor(12,TimeUnit.SECONDS))throw new IOException("超时");
                byte[] b=new byte[512];int len=p.getInputStream().read(b);
                String out=len<0?"":new String(b,0,len,"UTF-8").trim();
                if(p.exitValue()!=0||!out.equals("OK"))throw new IOException("exit "+p.exitValue()+" "+out);
            }finally{if(p.isAlive())p.destroyForcibly();p.getInputStream().close();}
        }finally{
            Files.deleteIfExists(work.resolve("numbers"));Files.deleteIfExists(work.resolve("result"));
            Files.deleteIfExists(work);
        }
    }
}
