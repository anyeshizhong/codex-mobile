package local.suixing.codex;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import java.nio.charset.StandardCharsets;

/** Exercise the actual Termux classes used in the APK without opening a shell. */
public class TerminalSmoke extends TerminalOutput {
    private final StringBuilder sent=new StringBuilder();
    public void write(byte[] bytes,int off,int len){
        sent.append(new String(bytes,off,len,StandardCharsets.UTF_8));
    }
    public void titleChanged(String previous,String next){}
    public void onCopyTextToClipboard(String text){throw new AssertionError("clipboard write");}
    public void onPasteTextFromClipboard(){throw new AssertionError("clipboard read");}
    public void onBell(){}
    public void onColorsChanged(){}

    static void expect(String expected,String actual){
        if(!expected.equals(actual))throw new AssertionError("Expected "+expected+" but got "+actual);
    }

    public static void main(String[] args){
        String full=new String(new char[2048]).replace('\0','a');
        if(!ShellLine.valid("echo 测试")||!ShellLine.valid(full)||ShellLine.valid(full+"a")
                ||ShellLine.valid(full.substring(2)+"汉")||ShellLine.valid("pwd\nid")
                ||ShellLine.valid("pwd\r")||ShellLine.valid("\003")||ShellLine.valid("   "))
            throw new AssertionError("single line input validation");
        TerminalSmoke output=new TerminalSmoke();
        TerminalEmulator emulator=new TerminalEmulator(output,48,8,8,16,2000,null);
        String input="sx $ echo 终端\r\n\033[32m终端\033[0m\r\n0%\r100%";
        for(byte b:input.getBytes(StandardCharsets.UTF_8)){
            emulator.append(new byte[]{b},1);
        }
        String rendered="sx $ echo 终端\n终端\n100%";
        expect(rendered,emulator.getScreen().getTranscriptText());
        emulator.resize(36,6,9,18);
        expect(rendered,emulator.getScreen().getTranscriptText());
        emulator.paste("echo 42");
        expect("echo 42",output.sent.toString());
        System.out.println("Terminal emulator: split UTF-8, ANSI, redraw, resize and paste OK");
    }
}
