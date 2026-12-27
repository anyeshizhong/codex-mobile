package local.suixing.codex;

import android.content.Context;
import android.os.Environment;
import android.system.Os;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

/** The PTY and non-interactive jobs share the exact same interpreter and project folder. */
final class PhoneRuntime {
    private static final String VERSION="cpython-31411-1";
    private static final int LIMIT=16384;
    static File lib(Context c,String name){return new File(c.getApplicationInfo().nativeLibraryDir,"libsx"+name+".so");}
    static File home(Context c){return new File(c.getFilesDir(),"shell");}
    static boolean full(Context c){return lib(c,"guard").isFile()&&lib(c,"python").isFile();}
    static boolean scoped(){return android.os.Build.VERSION.SDK_INT>=29;}
    static File project(Context c){
        if(!scoped())return new File(Environment.getExternalStorageDirectory(),"CodexWork");
        return new File(c.getFilesDir(),"CodexWork");
    }
    static File prefix(Context c){return new File(c.getFilesDir(),VERSION);}
    static void mkdir(File f)throws IOException{
        if(!f.isDirectory()&&!f.mkdirs()&&!f.isDirectory())throw new IOException("无法创建本机运行目录");
    }
    static synchronized void prepare(Context c)throws Exception{
        if(!full(c))throw new IOException("兼容版不含 Python 和终端，请在 ARM64 手机上安装完整版");
        File root=prefix(c),bin=new File(root,"bin");
        mkdir(home(c));
        if(!root.isDirectory()){
            File temp=Files.createTempDirectory(c.getFilesDir().toPath(),"install-").toFile();
            try(ZipInputStream in=new ZipInputStream(new BufferedInputStream(c.getAssets().open("runtime.zip")))){
                byte[] data=new byte[32768];ZipEntry e;
                while((e=in.getNextEntry())!=null){
                    File f=new File(temp,e.getName());
                    if(!f.getCanonicalPath().startsWith(temp.getCanonicalPath()+"/lib/"))throw new IOException();
                    mkdir(f.getParentFile());
                    try(OutputStream out=new BufferedOutputStream(new FileOutputStream(f))){
                        int n;
                        while((n=in.read(data))!=-1)out.write(data,0,n);
                    }
                }
            }
            if(!new File(temp,"lib/python3.14/encodings/__init__.py").isFile()||!temp.renameTo(root))
                throw new IOException("Python 安装未完成");
        }
        mkdir(bin);
        for(String name:new String[]{"python","python3","python3.14"}){
            File f=new File(bin,name);
            String target=lib(c,"python").getAbsolutePath();
            if(Files.isSymbolicLink(f.toPath())){
                if(target.equals(Os.readlink(f.getPath())))continue;
                Files.delete(f.toPath());
            }
            Os.symlink(target,f.getPath());
        }
    }
    static Map<String,String> env(Context c,File cwd){
        Map<String,String> e=new LinkedHashMap<>();
        e.put("HOME",home(c).getPath());e.put("PWD",cwd.getPath());e.put("TMPDIR",c.getCacheDir().getPath());
        e.put("PATH",prefix(c)+"/bin:/system/bin:/system/xbin");
        e.put("SX_LINUX",LinuxKit.root(c).getPath());
        e.put("SHELL","/system/bin/sh");e.put("TERM","xterm-256color");
        e.put("ANDROID_ROOT","/system");e.put("ANDROID_DATA","/data");e.put("LANG","en_US.UTF-8");
        e.put("PS1","sx $ ");e.put("PYTHONHOME",prefix(c).getPath());e.put("PYTHONDONTWRITEBYTECODE","1");
        e.put("PYTHONUTF8","1");e.put("LD_LIBRARY_PATH",c.getApplicationInfo().nativeLibraryDir);
        return e;
    }
    static String[] terminalEnv(Context c,File cwd){
        ArrayList<String> result=new ArrayList<>();
        for(Map.Entry<String,String> v:env(c,cwd).entrySet())result.add(v.getKey()+"="+v.getValue());
        return result.toArray(new String[0]);
    }
    interface Active {boolean check();}
    static final class Output {
        final int status;final String text;
        Output(int status,String text){this.status=status;this.text=text;}
    }
    static Output run(Context c,String language,String code,Active active)throws Exception{
        return run(c,language,code,active,false);
    }
    // Web calculations need neither a shared working directory nor storage permission.
    static Output run(Context c,String language,String code,Active active,boolean preview)throws Exception{
        if(!active.check())throw new IOException("已取消运行");
        boolean version="version".equals(language);
        if(!version&&!"python".equals(language)&&!"sh".equals(language))throw new IOException("不支持的环境");
        prepare(c);
        if("sh".equals(language)&&LinuxKit.available(c))LinuxKit.prepare(c);
        File cwd=version?prefix(c):preview?home(c):project(c);
        if(!version&&!preview){
            if(!DeviceActions.storage(c))throw new IOException("请先打开工作区允许存储访问");
            mkdir(cwd);
            if(Files.isSymbolicLink(cwd.toPath()))throw new IOException("项目目录不能是链接");
        }
        List<String> argv=new ArrayList<>();argv.add(lib(c,"guard").getPath());
        if("sh".equals(language))Collections.addAll(argv,"/system/bin/sh","-c",code);
        else{
            argv.add(lib(c,"python").getPath());
            if(version)Collections.addAll(argv,"-P","-s","-S","--version");
            else if(preview)Collections.addAll(argv,"-P","-s","-S","-u","-c",code);
            else Collections.addAll(argv,"-u","-c",code);
        }
        ProcessBuilder b=new ProcessBuilder(argv).directory(cwd).redirectErrorStream(true);
        b.environment().clear();b.environment().putAll(env(c,cwd));
        if(!active.check())throw new IOException("已取消运行");
        Process p=b.start();
        FutureTask<String> read=new FutureTask<>(()->{
            try(InputStream in=p.getInputStream();ByteArrayOutputStream data=new ByteArrayOutputStream()){
                byte[] buf=new byte[4096];int n;boolean cut=false;
                while((n=in.read(buf))!=-1){
                    int part=Math.min(n,LIMIT-data.size());data.write(buf,0,part);
                    if(part<n)cut=true;
                }
                return data.toString("UTF-8").trim()+(cut?"\n[仅显示前 16 KiB]":"");
            }
        });
        new Thread(read,"sx-output").start();
        long end=android.os.SystemClock.elapsedRealtime()+22000;
        try{
            while(!p.waitFor(200,TimeUnit.MILLISECONDS)){
                if(!active.check()||android.os.SystemClock.elapsedRealtime()>end)throw new IOException("运行已取消或超时");
            }
            String text=read.get(2,TimeUnit.SECONDS);
            if(version&&(p.exitValue()!=0||!text.matches("Python 3\\.\\d+\\.\\d+")))
                throw new IOException("内置 Python 启动失败");
            return new Output(p.exitValue(),text);
        }finally{
            try{p.getOutputStream().close();}catch(Exception ignored){}
            if(p.isAlive()&&!p.waitFor(700,TimeUnit.MILLISECONDS))p.destroyForcibly();
            try{p.getInputStream().close();}catch(Exception ignored){}
        }
    }
}
