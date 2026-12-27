package local.suixing.codex;

import java.nio.charset.StandardCharsets;

final class ShellLine {
    static boolean valid(String line){
        if(line.trim().isEmpty()||line.getBytes(StandardCharsets.UTF_8).length>2048)return false;
        for(int i=0;i<line.length();i++){
            if(Character.isISOControl(line.charAt(i)))return false;
        }
        return true;
    }
}
