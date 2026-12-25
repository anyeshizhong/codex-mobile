package local.suixing.codex;

import java.net.URI;
import java.util.Locale;
import java.util.regex.*;

/** Only secure sites and explicit device loopback HTTP projects can be opened. */
final class WebPolicy {
    static String origin(String raw){
        try{
            if(raw==null||raw.length()>4096||raw.contains("\\"))return "";
            URI uri=new URI(raw);
            if(uri.getHost()==null||uri.getRawUserInfo()!=null||uri.getPort()>65535||uri.getPort()==0)return "";
            String host=uri.getHost().toLowerCase(Locale.ROOT);
            boolean tls="https".equalsIgnoreCase(uri.getScheme());
            if(!tls&&!("http".equalsIgnoreCase(uri.getScheme())&&("localhost".equals(host)||"127.0.0.1".equals(host))))return "";
            int port=uri.getPort();
            return (tls?"https://":"http://")+host+(port<0||port==(tls?443:80)?"":":"+port);
        }catch(Exception e){return "";}
    }
    static boolean same(String top,String request){
        String origin=origin(top);
        return !origin.isEmpty()&&origin.equals(origin(request));
    }
    static final Pattern FENCE=Pattern.compile("^```([^`\\r\\n]*)\\r?\\n(.*?)^```[ \\t]*\\r?$",Pattern.MULTILINE|Pattern.DOTALL);
    static final class Preview {
        String html="",python="";
        int page=-1,backend=-1;
        Preview(String text){
            if(text.length()>96000)return;
            Matcher block=FENCE.matcher(text);
            int i=0;
            while(block.find()){
                String name=block.group(1).trim().toLowerCase(Locale.ROOT);
                if(name.equals("html")&&page<0){
                    html=block.group(2).trim();page=i;
                }else if(name.equals("python backend")){
                    if(backend>=0||block.group(2).length()>8000||block.group(2).trim().isEmpty()){
                        html="";page=-1;return;
                    }
                    python=block.group(2);backend=i;
                }
                i++;
            }
        }
    }
    static String demo(String s){return new Preview(s).html;}
    static String calculation(String code,String json){
        String encoded=java.util.Base64.getEncoder().encodeToString(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return code+"\nimport base64,json\nprint(json.dumps(handle(json.loads(base64.b64decode('"+encoded+"'))),allow_nan=False))";
    }
}
