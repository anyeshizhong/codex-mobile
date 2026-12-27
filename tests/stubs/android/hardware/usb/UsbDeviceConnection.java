package android.hardware.usb;

/** JVM only. Shadows the SDK stub on this smoke test's classpath, never in the APK. */
public final class UsbDeviceConnection {
    public int calls, value;
    public boolean fail;
    public int controlTransfer(int type,int request,int value,int index,byte[] buf,int len,int timeout){
        if(type!=0x40||request!=0xa4||index!=0||buf!=null||len!=0||timeout<=0)
            throw new AssertionError("Unexpected USB transfer");
        calls++;
        this.value=value&0xffff;
        return fail?-1:0;
    }
}
