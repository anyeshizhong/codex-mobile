package local.suixing.codex;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class EspProbeSmoke implements EspProbe.Port {
    final TreeMap<Long,byte[]> pending=new TreeMap<>();
    final ArrayList<String> lines=new ArrayList<>();
    final EspProbe probe;
    long time;
    int tx;
    static final String SPI="rst:0x1 (POWERON_RESET),boot:0x13 (SPI_FAST_FLASH_BOOT)\r\n";
    static final String DL="rst:0x1 (POWERON_RESET),boot:0x3 (DOWNLOAD_BOOT(UART0/UART1/SDIO_REI_REO_V2))\r\nwaiting for download\r\n";
    static final byte[] OK=EspFlash.slip(new byte[]{1,8,4,0,7,7,18,32,0,0,0,0});
    EspProbeSmoke(String mode){probe=new EspProbe(mode);}
    public void check(){}
    public long now(){return time;}
    public void line(boolean dtr,boolean asserted){lines.add(time+(dtr?"D":"R")+(asserted?1:0));}
    public void sendSync(){tx++;}
    public byte[] receive(int ms)throws Exception{
        if(!pending.isEmpty()&&pending.firstKey()<=time+ms){
            time=pending.firstKey();
            byte[] b=pending.pollFirstEntry().getValue();
            if(b==null)throw new IOException("DETACHED");
            return b;
        }
        time+=ms;
        return new byte[0];
    }
    EspProbeSmoke at(long t,String s){pending.put(t,s.getBytes(StandardCharsets.US_ASCII));return this;}
    static void expect(boolean ok){if(!ok)throw new AssertionError();}
    static int scenarios;
    void run(String expected)throws Exception{
        try{probe.run(this);}
        catch(IOException e){probe.error=e.getMessage();}
        if(!probe.diagnosis().equals(expected))throw new AssertionError(expected+" got "+probe.diagnosis());
        if(!probe.mode.equals("auto"))expect(lines.isEmpty());
        if(probe.mode.equals("listen"))expect(tx==0);
        scenarios++;
    }
    public static void main(String[] args)throws Exception{
        byte[] req=EspSync.request();
        expect(Arrays.equals(req,EspFlash.slip(EspFlash.words(0x240800,0,0x20120707,
            0x55555555,0x55555555,0x55555555,0x55555555,0x55555555,0x55555555,0x55555555,0x55555555))));
        EspProbeSmoke empty=new EspProbeSmoke("auto");
        empty.run("NO_DATA");
        expect(empty.tx==6&&empty.time==2720&&empty.lines.equals(Arrays.asList("0D0","0R1","120D1","120R0","220D0","220R0")));
        EspProbeSmoke boot=new EspProbeSmoke("auto").at(5,DL).at(123,SPI);
        boot.run("SPI_FLASH_BOOT");
        expect(boot.probe.bootOffset==DL.length()&&boot.probe.syncOffset==DL.length()+SPI.length());
        expect(boot.probe.firstRxMs==5&&boot.probe.firstBootRxMs==123&&boot.probe.firstReplyMs==-1);
        expect(Arrays.equals(boot.probe.raw.toByteArray(),(DL+SPI).getBytes("US-ASCII")));
        new EspProbeSmoke("listen").at(3000,DL.substring(0,43)).at(3010,DL.substring(43)).run("DOWNLOAD_BOOT");
        new EspProbeSmoke("listen").at(3000,SPI).at(3500,SPI).run("REPEATED_RESET");
        new EspProbeSmoke("listen").at(1,"app ready").run("UNRECOGNIZED_TEXT");
        new EspProbeSmoke("listen").at(7,"waiting for download").run("DOWNLOAD_BOOT");
        EspProbeSmoke manual=new EspProbeSmoke("manual");
        for(int i=0;i<OK.length;i++)manual.pending.put((long)i+1,new byte[]{OK[i]});
        manual.run("ROM_SYNC");
        expect(manual.tx==1&&manual.probe.parser.replies==1);
        EspProbeSmoke auto=new EspProbeSmoke("auto").at(150,DL);
        ByteArrayOutputStream frames=new ByteArrayOutputStream();
        for(int i=0;i<8;i++)frames.write(OK);
        auto.pending.put(340L,frames.toByteArray());
        auto.run("ROM_SYNC");
        expect(auto.time==340&&auto.probe.parser.replies==8&&auto.probe.syncOffset==DL.length());
        expect(auto.probe.firstReplyMs==340);
        // K40 capture, 2026-12-26. Real ROM value bytes varied across sessions.
        EspProbeSmoke k40=new EspProbeSmoke("auto").at(140,"ets Jul 29 2019 12:21:46\r\n\r\n"+DL);
        byte[] reply={-64,1,8,4,0,7,32,85,85,0,0,0,0,-64};
        for(int i=0;i<8;i++)k40.pending.put(1950L+i,reply);
        k40.run("ROM_SYNC");
        expect(k40.tx==5&&k40.probe.parser.replies==8&&k40.probe.syncOffset==129
            &&k40.probe.received==241&&EspProbe.bootMode(k40.probe.bootText()).equals("DOWNLOAD_BOOT"));
        EspProbeSmoke bad=new EspProbeSmoke("manual");
        bad.pending.put(5L,new byte[]{-64,1,-37,0,-64});
        bad.run("INVALID_RESPONSE");
        EspProbeSmoke split=new EspProbeSmoke("manual");
        split.pending.put(5L,new byte[]{-64,1,8,4,0,-37});
        split.run("INVALID_RESPONSE");
        EspProbeSmoke error=new EspProbeSmoke("manual");
        error.pending.put(5L,EspFlash.slip(new byte[]{1,8,4,0,0,0,0,0,1,5,0,0}));
        error.run("INVALID_RESPONSE");
        expect(error.probe.parser.lastError==5);
        EspProbeSmoke stale=new EspProbeSmoke("auto");
        stale.pending.put(145L,OK);
        stale.run("INVALID_RESPONSE");
        expect(stale.probe.parser.replies==0);
        EspProbeSmoke detach=new EspProbeSmoke("auto").at(124,DL);
        detach.pending.put(173L,null);
        detach.run("SERIAL_ERROR");
        expect(detach.probe.received==DL.length()&&detach.tx==0&&detach.lines.contains("173R0"));
        EspProbeSmoke large=new EspProbeSmoke("listen");
        large.pending.put(1L,new byte[EspProbe.LIMIT+10]);
        large.run("INVALID_RESPONSE");
        expect(large.probe.raw.size()==EspProbe.LIMIT&&large.probe.received==EspProbe.LIMIT+10);
        System.out.println("ESP32 boot and SYNC simulation: "+scenarios+" scenarios passed");
    }
}
