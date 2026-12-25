package local.suixing.codex;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

final class Workspace {
    static boolean validEntry(String name){
        String leaf=name.endsWith("/")?name.substring(0,name.length()-1):name;
        return !leaf.isEmpty()&&!leaf.contains("/")&&!leaf.equals(".")&&!leaf.equals("..");
    }

    // Older desktop clients send the shared-storage path even on scoped devices.
    static File resolve(File root,String path)throws IOException{
        if(Files.isSymbolicLink(root.toPath()))throw new IOException("工作区不能是链接");
        for(String base:new String[]{"/sdcard/CodexWork","/storage/emulated/0/CodexWork",root.getAbsolutePath().replace(File.separatorChar,'/')}){
            if(path.equals(base))return root;
            if(path.startsWith(base+"/")){path=path.substring(base.length()+1);break;}
        }
        File result=root;
        if(path.isEmpty())return root;
        String[] parts=path.split("/");
        if(parts.length==0)throw new IOException("无效路径");
        for(String leaf:parts){
            if(!validEntry(leaf))throw new IOException("请使用工作区内的路径");
            result=new File(result,leaf);
            if(Files.isSymbolicLink(result.toPath()))throw new IOException("工作区路径不能包含链接");
        }
        return result;
    }
}
