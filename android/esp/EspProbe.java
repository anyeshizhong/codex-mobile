package local.suixing.codex;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A bounded boot/SYNC trace. The only outbound data allowed here is SYNC. */
final class EspProbe {
    interface Port {
        long now();
        void check()throws Exception;
        void line(boolean dtr,boolean asserted)throws Exception;
        void sendSync()throws Exception;
        byte[] receive(int waitMs)throws Exception;
    }
    static final int LIMIT=128*1024;
    private static final Pattern RESET=Pattern.compile("(?i)\\brst:0x[0-9a-f]+");
    final String mode;
    final EspSync parser=new EspSync();
    final ByteArrayOutputStream raw=new ByteArrayOutputStream();
    final ArrayList<String> events=new ArrayList<>();
    int received,bootOffset,syncOffset=-1,attempts;
    long firstRxMs=-1,firstBootRxMs=-1,firstReplyMs=-1;
    long start;
    String stage="open",error="";
    EspProbe(String mode){this.mode=mode;}

    void mark(Port p,String event){
        events.add((p.now()-start)+"ms "+event+" rx="+received);
    }
    void record(byte[] chunk){
        if(chunk.length==0)return;
        raw.write(chunk,0,Math.min(chunk.length,LIMIT-raw.size()));
        received+=chunk.length;
        // A stale reply collected before the first request cannot satisfy SYNC.
        if(syncOffset>=0)parser.accept(chunk);
    }
    private void sample(Port p,int waitMs)throws Exception{
        byte[] b=p.receive(waitMs);
        if(b.length==0)return;
        long elapsed=p.now()-start;
        if(firstRxMs<0)firstRxMs=elapsed;
        if(firstBootRxMs<0)firstBootRxMs=elapsed;
        record(b);
        if(parser.replies>0&&firstReplyMs<0)firstReplyMs=elapsed;
    }
    void collect(Port p,int duration)throws Exception{
        long until=p.now()+duration;
        while(true){
            p.check();
            long remaining=until-p.now();
            if(remaining<=0)return;
            sample(p,(int)Math.min(50,remaining));
            if(parser.replies>=8)return;
        }
    }
    void line(Port p,boolean dtr,boolean value)throws Exception{
        stage=(dtr?"DTR=":"RTS=")+value;
        p.line(dtr,value);
        mark(p,stage);
    }
    void run(Port p)throws Exception{
        start=p.now();
        p.check();
        if(mode.equals("listen")){
            stage="listen";
            collect(p,8000);
        }else{
            if(mode.equals("auto")){
                try{
                    line(p,true,false);line(p,false,true);
                    collect(p,120);
                    bootOffset=received;
                    firstBootRxMs=-1;
                    line(p,true,true);line(p,false,false);
                    collect(p,100);
                }finally{
                    String previous=stage;
                    try{line(p,true,false);}finally{line(p,false,false);}
                    stage=previous;
                }
                stage="boot";
                collect(p,100);
            }
            sample(p,0);
            for(int i=1;i<=6&&parser.replies==0;i++){
                p.check();
                stage="syncTx";
                if(i==1)syncOffset=received;
                p.sendSync();
                attempts=i;
                mark(p,"SYNC "+i);
                stage="syncRx";
                collect(p,400);
            }
        }
        mark(p,"end");
        stage="done";
    }
    String bootText(){
        byte[] b=raw.toByteArray();
        int offset=Math.min(bootOffset,b.length);
        return new String(b,offset,b.length-offset,StandardCharsets.ISO_8859_1);
    }
    static int resets(String text){
        Matcher m=RESET.matcher(text);
        int n=0;
        while(m.find())n++;
        return n;
    }
    static String bootMode(String text){
        int spi=Math.max(text.lastIndexOf("SPI_FAST_FLASH_BOOT"),text.lastIndexOf("SPI_FLASH_BOOT"));
        int download=Math.max(text.lastIndexOf("DOWNLOAD_BOOT"),text.lastIndexOf("waiting for download"));
        if(download>spi)return "DOWNLOAD_BOOT";
        return spi>=0?"SPI_FLASH_BOOT":"UNKNOWN";
    }
    String diagnosis(){
        if(!error.isEmpty())return "SERIAL_ERROR";
        if(parser.replies>0)return "ROM_SYNC";
        if(received==bootOffset)return "NO_DATA";
        String text=bootText();
        if(resets(text)>=2)return "REPEATED_RESET";
        if(parser.invalid>0||parser.partial())return "INVALID_RESPONSE";
        String boot=bootMode(text);
        if(!boot.equals("UNKNOWN"))return boot;
        return text.matches("(?s).*[^\\x20-\\x7e\\r\\n\\t].*")?"INVALID_RESPONSE":"UNRECOGNIZED_TEXT";
    }
}
