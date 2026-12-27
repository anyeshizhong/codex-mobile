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
    int replies,invalid,lastError=-1;
    boolean partial(){return started&&(escaped||frame.size()>0);}
    boolean accept(byte[] chunk){
        int before=replies;
        for(byte value:chunk){
            int n=value&255;
            if(n==192){
                byte[] b=frame.toByteArray();
                if(partial()){
                    // Classic ESP32 has two status bytes and two reserved bytes.
                    boolean header=!escaped&&b.length==12&&b[0]==1&&b[1]==8&&b[2]==4&&b[3]==0;
                    if(header&&b[8]==0&&b[9]==0)replies++;
                    else{
                        invalid++;
                        if(header)lastError=b[9]&255;
                    }
                }
                started=true;escaped=false;frame.reset();
            }else if(started){
                if(escaped){
                    escaped=false;
                    if(n!=220&&n!=221){invalid++;started=false;continue;}
                    n=n==220?192:219;
                }else if(n==219){escaped=true;continue;}
                if(frame.size()>=12){invalid++;started=false;}
                else frame.write(n);
            }
        }
        return replies>before;
    }
}
