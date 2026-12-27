package local.suixing.codex;

import android.hardware.usb.UsbDeviceConnection;
import com.hoho.android.usbserial.driver.Ch34xSerialDriver;
import java.io.IOException;

/** Use the actual staged CH340 driver and replace only the USB connection. */
public final class ControlLinesSmoke {
    static final class Port extends Ch34xSerialDriver.Ch340SerialPort {
        Port(Ch34xSerialDriver driver,UsbDeviceConnection connection){
            driver.super(null,0);
            mConnection=connection;
        }
    }
    static void expect(Port port,UsbDeviceConnection usb,int calls,int value,int cached)throws Exception{
        if(usb.calls!=calls||usb.value!=value||port.getDTR()!=((cached&0x20)==0)
            ||port.getRTS()!=((cached&0x40)==0))throw new AssertionError("Request "+calls);
    }
    public static void main(String[] args)throws Exception{
        UsbDeviceConnection usb=new UsbDeviceConnection();
        Port port=new Port(new Ch34xSerialDriver(null),usb);
        int[] values={0xffff,0xffbf,0xffdf,0xff9f};
        for(int i=0;i<4;i++){
            SerialLink.setControlLines(port,(i&2)!=0,(i&1)!=0);
            expect(port,usb,i+1,values[i],values[i]);
        }
        port.setDTR(false);
        expect(port,usb,5,0xffbf,0xffbf);
        usb.fail=true;
        try{
            SerialLink.setControlLines(port,true,false);
            throw new AssertionError("USB failure ignored");
        }catch(IOException expected){}
        expect(port,usb,6,0xffdf,0xffbf);
        usb.fail=false;
        port.setRTS(false);
        expect(port,usb,7,0xffff,0xffff);
        SerialLink.setControlLines(port,true,false);
        port.setRTS(true);
        expect(port,usb,9,0xff9f,0xff9f);
        for(Object bad:new Object[]{null,1,"true"}){
            for(boolean first:new boolean[]{false,true}){
                try{
                    SerialLink.setControlLines(port,first?bad:Boolean.TRUE,first?Boolean.FALSE:bad);
                    throw new AssertionError("Invalid input accepted");
                }catch(IOException expected){}
            }
        }
        try{
            SerialLink.setControlLines(null,false,false);
            throw new AssertionError("Unsupported port accepted");
        }catch(IOException expected){
            if(!expected.getMessage().startsWith("UNSUPPORTED"))throw expected;
        }
        expect(port,usb,9,0xff9f,0xff9f);
        System.out.println("CH340: 4 pairs, single transfers, cached state, USB failure, invalid inputs OK");
    }
}
