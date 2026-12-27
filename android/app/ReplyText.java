package local.suixing.codex;

import java.util.*;
import java.util.regex.*;

/** Presentation only. Never change the stored reply or the original copy action. */
final class ReplyText {
    static final class Range {
        final int start,end;
        final boolean code;
        Range(int start,int end,boolean code){this.start=start;this.end=end;this.code=code;}
    }
    final StringBuilder text=new StringBuilder();
    final List<Range> ranges=new ArrayList<>();
    private static final Pattern INLINE=Pattern.compile("`([^`]+)`|\\*\\*([^*]+)\\*\\*");
    private static final Pattern FENCE=Pattern.compile("```[\\w+.#-]* *");
    private static final Pattern HEADING=Pattern.compile("^#{1,6} +");

    ReplyText(String raw){
        boolean code=false,first=true;
        for(String line:raw.split("\n",-1)){
            if(code?line.trim().equals("```"):FENCE.matcher(line).matches()){
                code=!code;
                continue;
            }
            if(!first)text.append('\n');
            first=false;
            if(code){span(line,true);continue;}
            Matcher heading=HEADING.matcher(line);
            boolean title=heading.find();
            if(title)line=line.substring(heading.end());
            if(line.startsWith("- ")||line.startsWith("* "))line="• "+line.substring(2);
            int start=text.length(),last=0;
            Matcher m=INLINE.matcher(line);
            while(m.find()){
                text.append(line,last,m.start());
                boolean mono=m.group(1)!=null;
                span(m.group(mono?1:2),mono);
                last=m.end();
            }
            text.append(line,last,line.length());
            if(title&&text.length()>start)ranges.add(new Range(start,text.length(),false));
        }
    }
    private void span(String s,boolean code){
        int start=text.length();
        text.append(s);
        if(!s.isEmpty())ranges.add(new Range(start,text.length(),code));
    }
}
