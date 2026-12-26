package com.example.screen;

import com.example.util.SafeUrlPolicy;
import java.util.regex.Pattern;

final class ConsoleInput {
    private static final Pattern SHARE = Pattern.compile("(?i)https?://[^\\s<>\\\"「」【】。，、]+");
    private boolean slash;

    static String unquote(String text) {
        String value = text.strip();
        if (value.length()>1 && value.startsWith("\"") && value.endsWith("\""))
            return value.substring(1,value.length()-1).strip();
        return value;
    }

    static String web(String input) {
        String value = unquote(input);
        var link = SHARE.matcher(value);
        if (link.find()) value = link.group().replaceFirst("[.,!;）]+$", "");
        else if (!value.contains("://")) value = "https://" + value;
        return SafeUrlPolicy.screen(value,4096,false);
    }

    void shortcut(boolean triggered) { slash=triggered; }
    boolean consume(int codePoint) {
        boolean swallow=slash && codePoint=='/';
        slash=false;
        return swallow;
    }
}
