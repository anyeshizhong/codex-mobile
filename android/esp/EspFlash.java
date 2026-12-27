package local.suixing.codex;

import java.io.*;
import java.nio.*;
import java.security.MessageDigest;
import java.util.Arrays;

/** Classic ESP32 ROM only. The wire format never accepts an address from the caller. */
final class EspFlash {
    static final int TABLE=0xc00, ADDRESS=0x10000, BLOCK=1024;
    interface Wire {
        void beforeErase()throws Exception;
        void send(byte[] packet)throws Exception;
        byte[] receive()throws Exception;
        void progress(int percent);
    }
    final Wire wire;
    final byte[] table,image;
    boolean partitionMatched,started,written,verified;
    Integer magic;
    String stage="identify";
    EspFlash(Wire wire,byte[] bundle)throws Exception{
        this.wire=wire;
        require(bundle.length>TABLE+64 && bundle.length<=1048576,"固件包长度错误");
        table=Arrays.copyOf(bundle,TABLE);
        image=Arrays.copyOfRange(bundle,TABLE,bundle.length);
        boolean found=false;
        int end=ADDRESS+((image.length+4095)&~4095);
        for(int i=0;i<TABLE;i+=32){
            int magic=u16(table,i);
            if(magic==0xffff||magic==0xebeb)break;
            require(magic==0x50aa,"分区表损坏");
            int addr=word(table,i+4),size=word(table,i+8);
            require(addr>=0x9000&&size>0&&addr<=0x1000000-size,"分区范围异常");
            if(addr==ADDRESS){
                require(!found&&table[i+2]==0&&(table[i+3]==0||table[i+3]==16)
                    &&word(table,i+28)==0&&size>=end-ADDRESS,"需要足够大的未加密 factory 或 ota_0 分区");
                found=true;
            }else require(addr+size<=ADDRESS||addr>=end,"分区重叠");
        }
        require(found,"0x10000 没有可用应用分区");
        require((image[0]&255)==0xe9&&u16(image,12)==0&&word(image,32)==0xabcd5432
                &&image[23]==1,"需要经典 ESP32 带 SHA-256 的应用镜像");
        int count=image[1]&255,at=24,sum=0xef;
        require(count>0&&count<=16,"镜像段数异常");
        for(int i=0;i<count;i++){
            require(at<=image.length-8,"镜像段头截断");
            int len=word(image,at+4);at+=8;
            require(len>=0&&len<=image.length-at,"镜像段长度异常");
            for(int j=0;j<len;j++)sum^=image[at++]&255;
        }
        int n=(at|15)+1;
        require(n+32==image.length&&(image[n-1]&255)==sum&&Arrays.equals(
            MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(image,n)),
            Arrays.copyOfRange(image,n,n+32)),"应用镜像校验失败");
    }
    static void require(boolean ok,String error)throws IOException{if(!ok)throw new IOException(error);}
    static int u16(byte[] b,int p){return (b[p]&255)|((b[p+1]&255)<<8);}
    static int word(byte[] b,int p){return u16(b,p)|(u16(b,p+2)<<16);}
    static byte[] words(int... values){
        ByteBuffer buf=ByteBuffer.allocate(4*values.length).order(ByteOrder.LITTLE_ENDIAN);
        for(int v:values)buf.putInt(v);
        return buf.array();
    }
    static byte[] slip(byte[] data){
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        out.write(192);
        for(byte b:data){
            if((b&255)==192){out.write(219);out.write(220);}
            else if((b&255)==219){out.write(219);out.write(221);}
            else out.write(b);
        }
        out.write(192);return out.toByteArray();
    }
    static byte[] command(Wire wire,int op,byte[] data,int checksum,int timeout)throws Exception{
        byte[] req=Arrays.copyOf(words((op<<8)|(data.length<<16),checksum),8+data.length);
        System.arraycopy(data,0,req,8,data.length);
        wire.send(slip(req));
        long until=System.nanoTime()+timeout*1000000L;
        byte[] frame=new byte[64];int n=-1;boolean esc=false;
        while(System.nanoTime()<until){
            for(byte v:wire.receive()){
                int b=v&255;
                if(b==192){
                    if(n>=8&&!esc&&frame[0]==1&&(frame[1]&255)==op){
                        require(n==(op==19?44:12)&&u16(frame,2)==n-8,"ROM 响应长度错误");
                        require(u16(frame,n-4)==0,"ROM 拒绝命令 "+op+" 错误 "+(frame[n-3]&255));
                        return Arrays.copyOf(frame,n);
                    }
                    n=0;esc=false;
                }else if(n>=0){
                    if(esc){
                        if(b!=220&&b!=221){n=-1;continue;}
                        b=b==220?192:219;esc=false;
                    }else if(b==219){esc=true;continue;}
                    if(n>=frame.length)n=-1;else frame[n++]=(byte)b;
                }
            }
        }
        throw new IOException("ROM 响应超时，命令 "+op);
    }
    byte[] command(int op,byte[] data,int checksum,int timeout)throws Exception{
        return command(wire,op,data,checksum,timeout);
    }
    static int read(Wire wire,int reg)throws Exception{return word(command(wire,10,words(reg),0,2000),4);}
    static int identify(Wire wire)throws Exception{return read(wire,0x40001000);}
    boolean matches(int addr,byte[] data)throws Exception{
        byte[] result=command(19,words(addr,data.length,0,0),0,12000);
        // The ROM returns the flash checksum as 32 ASCII hex digits.
        byte[] digest=MessageDigest.getInstance("MD5").digest(data);
        for(int i=0;i<16;i++){
            int hi=Character.digit(result[8+2*i],16),lo=Character.digit(result[9+2*i],16);
            if(hi<0||lo<0||hi*16+lo!=(digest[i]&255))return false;
        }
        return true;
    }
    void run(boolean dry)throws Exception{
        magic=identify(wire);
        require(magic==0xf01d83,"仅支持经典 ESP32");
        stage="security";
        require((read(wire,0x3ff5a000)&0x07f00000)==0&&(read(wire,0x3ff5a018)&0x30)==0,
            "检测到加密或安全启动设置，停止");
        stage="spiAttach";
        command(13,words(0,0),0,2000);
        stage="partitionMD5";
        require(matches(0x8000,table),"板上分区表与构建产物不符");
        partitionMatched=true;
        if(dry)return;
        int blocks=(image.length+BLOCK-1)/BLOCK;
        stage="beforeErase";
        wire.beforeErase();
        wire.progress(0);
        stage="erase";
        started=true;
        command(2,words(image.length,blocks,BLOCK,ADDRESS),0,20000);
        stage="write";
        for(int i=0;i<blocks;i++){
            byte[] data=Arrays.copyOf(words(BLOCK,i,0,0),16+BLOCK);
            Arrays.fill(data,16,data.length,(byte)255);
            System.arraycopy(image,i*BLOCK,data,16,Math.min(BLOCK,image.length-i*BLOCK));
            int sum=0xef;
            for(int j=16;j<data.length;j++)sum^=data[j]&255;
            command(3,data,sum,3500);
            if((i+1)*4/blocks!=i*4/blocks)wire.progress((i+1)*100/blocks);
        }
        written=true;
        stage="verify";
        require(matches(ADDRESS,image),"写入后的 Flash 校验失败");
        verified=true;
        stage="end";
        command(4,words(1),0,3000);
    }
}
