package local.suixing.codex;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Locale;

final class ProjectCheck {
    static final int LIMIT=32*1024*1024;
    static boolean validName(String name){
        if(name.isEmpty()||name.startsWith(".")||!name.equals(name.trim())||name.length()>160)return false;
        for(int i=0;i<name.length();i++){
            char c=name.charAt(i);
            if(Character.isISOControl(c)||"/\\:".indexOf(c)>=0||(c>=0x202a&&c<=0x202e)||(c>=0x2066&&c<=0x2069))return false;
        }
        return true;
    }

    final long length;
    final String hex;
    private ProjectCheck(long length,String hex){this.length=length;this.hex=hex;}
    static ProjectCheck digest(File root,String name)throws Exception{
        if(!validName(name)||Files.isSymbolicLink(root.toPath()))throw new IOException("仅能检查项目目录下的普通文件");
        File file=new File(root,name);
        Path path=file.toPath();
        if(!file.getCanonicalFile().getParentFile().equals(root.getCanonicalFile())
                ||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new IOException("项目中没有这个普通文件");
        BasicFileAttributes before=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(before.size()>LIMIT)throw new IOException("文件超过 32 MiB，未校验");
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        long count=0;
        try(InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){
            byte[] buffer=new byte[32768];int n;
            while((n=in.read(buffer))!=-1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                count+=n;
                if(count>LIMIT)throw new IOException("文件超过 32 MiB，未校验");
                md.update(buffer,0,n);
            }
        }
        BasicFileAttributes after=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(before.size()!=count||after.size()!=count||!before.lastModifiedTime().equals(after.lastModifiedTime())
                ||!java.util.Objects.equals(before.fileKey(),after.fileKey()))throw new IOException("文件正在变化，请稍后重新校验");
        StringBuilder hex=new StringBuilder();
        for(byte b:md.digest())hex.append(String.format(Locale.US,"%02x",b&255));
        return new ProjectCheck(count,hex.toString());
    }
}
