package local.suixing.codex;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Consumer;

/** A short-lived loopback project. Only the page we serve may submit one JPEG. */
final class CameraPage implements Closeable {
    private final ServerSocket server;
    final String origin,url,route;
    private final byte[] html;
    private final Consumer<byte[]> received;
    volatile boolean enabled;
    CameraPage(byte[] page,Consumer<byte[]> receive)throws IOException{
        html=page;received=receive;
        server=new ServerSocket(0,3,InetAddress.getByName("127.0.0.1"));
        origin="http://127.0.0.1:"+server.getLocalPort();
        route="/"+UUID.randomUUID()+"/";
        url=origin+route;
        new Thread(this::listen,"suixing-camera-page").start();
    }
    private void listen(){
        while(!server.isClosed()){
            try(Socket s=server.accept()){
                s.setSoTimeout(3000);
                serve(s);
            }catch(IOException ignored){}
        }
    }
    private static String line(InputStream in)throws IOException{
        StringBuilder l=new StringBuilder();
        while(l.length()<4096){
            int b=in.read();if(b<0)throw new EOFException();
            if(b=='\n')return l.toString();
            if(b!='\r')l.append((char)b);
        }
        throw new IOException();
    }
    private void serve(Socket socket)throws IOException{
        InputStream in=new BufferedInputStream(socket.getInputStream());
        String head=line(in),host="",from="",type="";
        int length=-1;
        for(int n=0;n<64;n++){
            String h=line(in);if(h.isEmpty())break;
            int colon=h.indexOf(':');if(colon<1||n==63)return;
            String key=h.substring(0,colon),val=h.substring(colon+1).trim();
            if(key.equalsIgnoreCase("Host"))host=val;
            if(key.equalsIgnoreCase("Origin"))from=val;
            if(key.equalsIgnoreCase("Content-Type"))type=val;
            if(key.equalsIgnoreCase("Transfer-Encoding"))return;
            if(key.equalsIgnoreCase("Content-Length")){
                try{length=Integer.parseInt(val);}catch(NumberFormatException e){return;}
            }
        }
        if(!origin.equals("http://"+host))return;
        boolean get=head.equals("GET "+route+" HTTP/1.1");
        boolean post=head.equals("POST "+route+"shot HTTP/1.1");
        byte[] frame=null;
        if(!get){
            if(!post||!enabled||!origin.equals(from)||!"image/jpeg".equals(type)||length<4||length>1000000)return;
            frame=new byte[length];new DataInputStream(in).readFully(frame);
            if(!enabled||(frame[0]&255)!=255||(frame[1]&255)!=216)return;
            enabled=false;
        }
        OutputStream out=socket.getOutputStream();
        String headers="HTTP/1.1 200 OK\r\nConnection: close\r\nCache-Control: no-store\r\n"+
            "Content-Type: text/html; charset=utf-8\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\n"+
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; media-src blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n"+
            "Content-Length: "+(get?html.length:0)+"\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));if(get)out.write(html);out.flush();
        if(frame!=null&&!server.isClosed())received.accept(frame);
    }
    public void close(){
        enabled=false;
        try{server.close();}catch(IOException ignored){}
    }
}