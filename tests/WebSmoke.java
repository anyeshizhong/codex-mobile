package local.suixing.codex;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

public class WebSmoke {
    static void require(boolean ok){if(!ok)throw new AssertionError();}
    static String send(CameraPage page,String method,String path,String origin)throws Exception{
        URL url=new URL(page.url);
        try(Socket s=new Socket("127.0.0.1",url.getPort())){
            s.setSoTimeout(4000);
            OutputStream out=s.getOutputStream();
            out.write((method+" "+path+" HTTP/1.1\r\nHost: "+url.getAuthority()+"\r\nOrigin: "+origin+
                "\r\nContent-Type: image/jpeg\r\nContent-Length: 4\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            if("POST".equals(method))out.write(new byte[]{-1,-40,-1,-39});
            out.flush();ByteArrayOutputStream data=new ByteArrayOutputStream();
            try{for(int c;(c=s.getInputStream().read())!=-1;)data.write(c);}catch(SocketException closed){}
            return data.toString("UTF-8");
        }
    }
    public static void main(String[] args)throws Exception{
        require(WebPolicy.origin("https://example.org/test?q=hi").equals("https://example.org"));
        require(WebPolicy.same("http://127.0.0.1:8000/","http://127.0.0.1:8000/demo"));
        require(!WebPolicy.same("https://example.org/","https://example.org:8001/"));
        for(String bad:new String[]{"file:///sdcard","data:text/plain,hi","content://demo","javascript:alert(1)",
            "http://example.org","http://localhost.example.com","http://example.com@127.0.0.1","http://127.0.0.1:66666"}){
            require(WebPolicy.origin(bad).isEmpty());
        }
        require(WebPolicy.demo("test\n```html\n<h1>Hi</h1>\n```\n").equals("<h1>Hi</h1>"));
        require(WebPolicy.demo("```js\nalert(1)\n```").isEmpty());
        String backend="```python backend\ndef handle(d): return d\n```\n";
        String pageHtml="```html\n<h1>Hello</h1>\n```\n";
        WebPolicy.Preview pair=new WebPolicy.Preview(backend+pageHtml);
        require(pair.page==1&&pair.backend==0&&pair.python.contains("handle(d)"));
        require(new WebPolicy.Preview(pageHtml+backend+backend).html.isEmpty());
        require(WebPolicy.demo("```html\nunfinished").isEmpty());
        require(WebPolicy.demo("```shell\n```html\nnot a page\n```").isEmpty());
        require(!WebPolicy.calculation(pair.python,"quotes' and newline\n").contains("quotes"));
        AtomicInteger count=new AtomicInteger();
        try(CameraPage page=new CameraPage("camera".getBytes(StandardCharsets.UTF_8),b->count.incrementAndGet())){
            require(send(page,"GET",page.route,page.origin).endsWith("camera"));
            require(send(page,"POST",page.route+"shot",page.origin).isEmpty());
            page.enabled=true;
            require(send(page,"POST",page.route+"shot","https://example.org").isEmpty());
            require(count.get()==0);
            require(send(page,"POST",page.route+"shot",page.origin).startsWith("HTTP/1.1 200"));
            require(send(page,"POST",page.route+"shot",page.origin).isEmpty());
            require(count.get()==1);
        }
        System.out.println("Web previews, origin restrictions and one-shot camera loopback OK");
    }
}