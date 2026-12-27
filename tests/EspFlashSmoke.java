package local.suixing.codex;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.security.MessageDigest;
import static local.suixing.codex.EspFlash.*;

public class EspFlashSmoke implements EspFlash.Wire {
    byte[] bundle=new byte[TABLE+2128], flash=new byte[3072];
    byte[] boardTable;
    Queue<Byte> replies=new ArrayDeque<>();
    int fault,blocks;
    boolean erased,ended;
    static void expect(boolean ok){if(!ok)throw new AssertionError();}
    static void put(byte[] b,int pos,int val){System.arraycopy(words(val),0,b,pos,4);}
    EspFlashSmoke()throws Exception{
        Arrays.fill(bundle,0,TABLE,(byte)255);
        put(bundle,0,0x50aa);put(bundle,4,ADDRESS);put(bundle,8,0x100000);put(bundle,28,0);
        bundle[TABLE]=(byte)233;bundle[TABLE+1]=1;bundle[TABLE+23]=1;
        put(bundle,TABLE+28,2048);put(bundle,TABLE+32,0xabcd5432);
        int sum=239;
        for(int i=32;i<2080;i++){
            if(i>=36)bundle[TABLE+i]=(byte)i;
            sum^=bundle[TABLE+i]&255;
        }
        bundle[TABLE+2095]=(byte)sum;
        System.arraycopy(MessageDigest.getInstance("SHA-256").digest(Arrays.copyOfRange(bundle,TABLE,TABLE+2096)),
            0,bundle,TABLE+2096,32);
    }
    public void beforeErase()throws IOException{if(fault==11)throw new IOException("cancel");}
    public void progress(int pct){}
    public byte[] receive(){return new byte[]{replies.remove()};}
    public void send(byte[] packet)throws Exception{
        expect(replies.isEmpty()&&packet[0]==-64&&packet[packet.length-1]==-64);
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        for(int i=1;i<packet.length-1;i++){
            int v=packet[i]&255;
            if(v==219){int e=packet[++i]&255;expect(e==220||e==221);v=e==220?192:219;}
            else expect(v!=192);
            buf.write(v);
        }
        byte[] b=buf.toByteArray();
        expect(b[0]==0&&u16(b,2)==b.length-8);
        int op=b[1]&255;
        byte[] r=new byte[op==19?44:12];
        r[0]=1;r[1]=(byte)op;r[2]=(byte)(r.length-8);
        switch(op){
            case 10:
                int reg=word(b,8);
                if(reg==0x40001000)put(r,4,fault==1?0:0xf01d83);
                if(reg==0x3ff5a000&&fault==2)put(r,4,1<<20);
                if(reg==0x3ff5a018&&fault==3)put(r,4,16);
                break;
            case 13:expect(b.length==16);break;
            case 19:
                boolean table=word(b,8)==0x8000;
                expect(table?word(b,12)==TABLE:word(b,8)==ADDRESS&&word(b,12)==2128);
                byte[] input=Arrays.copyOf(table?(boardTable==null?bundle:boardTable):flash,word(b,12));
                if(fault==(table?4:5))input[0]++;
                byte[] md=MessageDigest.getInstance("MD5").digest(input);
                for(int i=0;i<16;i++)System.arraycopy(String.format("%02x",md[i]&255).getBytes("US-ASCII"),0,r,8+i*2,2);
                break;
            case 2:
                expect(b.length==24&&word(b,8)==2128&&word(b,12)==3&&word(b,16)==1024&&word(b,20)==ADDRESS);
                erased=true;break;
            case 3:
                expect(erased&&word(b,8)==1024&&word(b,12)==blocks&&b.length==1048);
                int xor=239;
                for(int i=24;i<b.length;i++)xor^=b[i]&255;
                expect(word(b,4)==xor);
                System.arraycopy(b,24,flash,1024*blocks++,1024);
                if(fault==6)r[8]=1;
                break;
            case 4:expect(blocks==3&&word(b,8)==1);ended=true;break;
            default:throw new AssertionError();
        }
        for(byte v:slip(r))replies.add(v);
    }
    public static void main(String[] args)throws Exception{
        for(int f=0;f<=11;f++){
            EspFlashSmoke m=new EspFlashSmoke();m.fault=f;
            if(f==7)m.bundle[TABLE+42]++;
            if(f==8)put(m.bundle,8,1024);
            if(f==9)put(m.bundle,4,0x20000);
            EspFlash task=null;
            try{
                task=new EspFlash(m,m.bundle);
                task.run(f==10);
                expect(f==0||f==10);
                expect(task.partitionMatched&&task.magic==0xf01d83);
                expect(f==10?!task.started&&!task.written:task.written&&task.verified&&m.ended&&m.flash[2128]==-1);
            }catch(IOException e){expect(f>0&&f!=10);}
            expect(m.erased==(f==0||f==5||f==6));
            if(f==5)expect(task.written&&!task.verified&&m.blocks==3);
            if(f==6)expect(m.blocks==1&&!task.written&&!task.verified);
        }
        System.out.println("ESP32 ROM simulation: 12 scenarios passed");
        // Optional offline replay of a mismatched package and a table read from a board.
        if(args.length==2){
            EspFlashSmoke m=new EspFlashSmoke();
            m.bundle=Files.readAllBytes(Paths.get(args[0]));
            m.boardTable=Files.readAllBytes(Paths.get(args[1]));
            expect(m.boardTable.length==TABLE);
            EspFlash task=new EspFlash(m,m.bundle);
            try{task.run(true);throw new AssertionError("table mismatch not detected");}
            catch(IOException e){
                expect(e.getMessage().contains("分区表")&&task.stage.equals("partitionMD5"));
                expect(!task.partitionMatched&&!task.started&&!m.erased&&m.blocks==0);
            }
            System.out.println("Offline table mismatch: stopped at partitionMD5, no erase or writes");
        }
    }
}
