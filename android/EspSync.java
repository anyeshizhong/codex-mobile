package local.suixing.codex;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** ESP32 ROM SYNC only. Never issues a flash command. */
final class EspSync {
    static byte[] request(){
        byte[] b=new byte[46];
        b[0]=b[45]=(byte)0xc0;
        b[2]=8;b[3]=36;
        b[9]=7;b[10]=7;b[11]=18;b[12]=32;
        Arrays.fill(b,13,45,(byte)0x55);
        return b;
    }
    private final ByteArrayOutputStream frame=new ByteArrayOutputStream();
    private boolean started,escaped;
    boolean accept(byte[] chunk){
        for(byte value:chunk){
            int n=value&255;
            if(n==192){
                byte[] b=frame.toByteArray();
                boolean valid=started&&!escaped&&b.length==12&&b[0]==1&&b[1]==8&&b[2]==4&&b[3]==0
                    &&b[8]==0&&b[9]==0&&b[10]==0&&b[11]==0;
                started=true;escaped=false;frame.reset();
                if(valid)return true;
            }else if(started){
                if(escaped){
                    escaped=false;
                    if(n!=220&&n!=221){started=false;continue;}
                    n=n==220?192:219;
                }else if(n==219){escaped=true;continue;}
                if(frame.size()>=12)started=false;
                else frame.write(n);
            }
        }
        return false;
    }
}
