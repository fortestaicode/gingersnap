package io.frankheat.gingersnap;

import java.net.*;
import java.nio.charset.*;
import java.util.regex.*;

final class DownloadNames {
    private static final Pattern EXTENDED =
            Pattern.compile("(?:^|;)\\s*filename\\*\\s*=\\s*([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIMPLE =
            Pattern.compile(
                    "(?:^|;)\\s*filename\\s*=\\s*(\"(?:[^\"\\\\]|\\\\.)*\"|[^;]*)",
                    Pattern.CASE_INSENSITIVE);

    static String guess(String url, String disposition) {
        String name = "";
        Matcher extended = EXTENDED.matcher(disposition == null ? "" : disposition);
        if (extended.find())
            try {
                String raw = extended.group(1).trim().replace("\"", "");
                int first = raw.indexOf('\''), second = raw.indexOf('\'', first + 1);
                if (first > 0 && second > first) {
                    Charset charset = Charset.forName(raw.substring(0, first));
                    name =
                            URLDecoder.decode(
                                    raw.substring(second + 1).replace("+", "%2B"), charset.name());
                }
            } catch (Exception ignored) {
            }
        if (name.isBlank()) {
            Matcher simple = SIMPLE.matcher(disposition == null ? "" : disposition);
            if (simple.find()) {
                name = simple.group(1).trim();
                if (name.startsWith("\"") && name.endsWith("\""))
                    name = name.substring(1, name.length() - 1).replaceAll("\\\\(.)", "$1");
            }
        }
        if (name.isBlank())
            try {
                String path = new URI(url).getPath();
                if (path != null) name = path.substring(path.lastIndexOf('/') + 1);
            } catch (Exception ignored) {
            }
        name = name.replaceAll("[\\p{Cntrl}/\\\\]", "_").trim().replaceAll("^\\.+", "");
        if (name.isBlank()) name = "download.bin";
        if (name.length() > 160) {
            int dot = name.lastIndexOf('.');
            String suffix = dot > 0 && name.length() - dot < 16 ? name.substring(dot) : "";
            name = name.substring(0, 160 - suffix.length()) + suffix;
        }
        return name;
    }
}
