package local.suixing.codex;

import java.io.*;
import java.nio.file.*;

public class ProjectCheckSmoke {
    static void rejects(File root,String name)throws Exception{
        try{ProjectCheck.digest(root,name);throw new AssertionError("accepted invalid file");}
        catch(IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        byte[] sync=EspSync.request();
        if(sync.length!=46||sync[2]!=8||sync[3]!=36||sync[44]!=85||sync[45]!=(byte)192)
            throw new AssertionError("ROM sync layout");
        EspSync parser=new EspSync();
        if(parser.accept(sync)||parser.accept(new byte[]{-64,1,8,4,0,0,0,0,0,1,0,0,0,-64})
            ||parser.accept(new byte[]{-64,1,8,4,0,-37})
            ||!parser.accept(new byte[]{-36,0,0,0,0,0,0,0,-64}))
            throw new AssertionError("ROM response direction, errors and split SLIP");
        java.util.Map<String,String> cards=new java.util.HashMap<>();
        cards.put("A001","logs");cards.put("B002","reports");
        if(!ExternalFiles.select(cards,"reports",java.util.Arrays.asList("a001")).equals("logs")
            ||!ExternalFiles.select(cards,"logs",java.util.Arrays.asList("B002")).equals("reports")
            ||!ExternalFiles.select(cards,"logs",java.util.Arrays.asList("A001","B002")).equals("logs")
            ||!ExternalFiles.select(cards,"logs",java.util.Arrays.asList("C003")).isEmpty())
            throw new AssertionError("remember folders by card, not by reader");
        if(!Drives.state(false,false,false,false,false,false).equals("empty")
            ||!Drives.state(false,false,true,false,false,false).equals("reader")
            ||!Drives.state(false,true,true,false,false,false).equals("unsupported")
            ||!Drives.state(true,false,true,false,false,false).equals("select")
            ||!Drives.state(false,false,false,true,true,true).equals("detached")
            ||!Drives.state(true,false,true,true,true,true).equals("select")
            ||!Drives.state(false,false,false,true,false,false).equals("expired")
            ||!Drives.state(true,false,true,true,true,false).equals("ready"))
            throw new AssertionError("external storage status");
        if(ExternalFiles.parts("").length!=0||ExternalFiles.parts("日志/boot.txt").length!=2)
            throw new AssertionError("SAF relative path");
        for(String path:new String[]{"/etc","..","a/../b","a/./b","a//b","a/","a\\b","a\nb","1/2/3/4/5/6/7/8/9/a/b/c/d/e/f/g/h"}){
            try{ExternalFiles.parts(path);throw new AssertionError("unsafe SAF path");}
            catch(IOException expected){}
        }
        ReplyText reply=new ReplyText("## 结果\n- **正常**\n`abc`\n```python\n# **示例**\n```");
        if(!reply.text.toString().equals("结果\n• 正常\nabc\n# **示例**")||reply.ranges.size()!=4)
            throw new AssertionError("chat formatting");
        if(!new ReplyText("**未完成").text.toString().equals("**未完成"))throw new AssertionError("incomplete stream");
        File root=Files.createTempDirectory("suixing-test").toFile();
        File file=new File(root,"示例.bin");
        try{
            for(String path:new String[]{"/sdcard/CodexWork/示例.bin","/storage/emulated/0/CodexWork/示例.bin",file.getAbsolutePath().replace(File.separatorChar,'/')})
                if(!Workspace.resolve(root,path).equals(file))throw new AssertionError("workspace mapping");
            for(String bad:new String[]{"/sdcard/CodexWork2/x","/sdcard/CodexWork/../x","../x","/data/data/a","a//b"}){
                try{Workspace.resolve(root,bad);throw new AssertionError(bad);}catch(IOException expected){}
            }
            Files.write(file.toPath(),new byte[]{97,98,99});
            ProjectCheck r=ProjectCheck.digest(root,file.getName());
            if(r.length!=3||!r.hex.equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
                throw new AssertionError("wrong digest or length");
            for(String name:new String[]{"","../a","..\\a","a:b",".hidden","a\nb"," a","a\u202eb","/a"}){
                if(ProjectCheck.validName(name))throw new AssertionError("name");
                rejects(root,name);
            }
            rejects(root,"missing");
            try(RandomAccessFile out=new RandomAccessFile(file,"rw")){out.setLength(ProjectCheck.LIMIT+1);}
            rejects(root,file.getName());
            System.out.println("Project checks: byte count, SHA-256, file boundaries and size cap OK");
        }finally{
            Files.deleteIfExists(file.toPath());
            Files.delete(root.toPath());
        }
    }
}
