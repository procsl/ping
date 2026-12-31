package cn.procsl.ping.boot.file.domain;


import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class FilePaths {

    public static final int MAX_PATH_BYTES = 512;
    private static final DateTimeFormatter DATE_PATH = DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.ROOT)
        .withZone(ZoneOffset.UTC);

    private FilePaths() {
    }

    public static String normalize(String raw) {
        if (raw == null || raw.isEmpty() || !raw.startsWith("/")) {
            throw invalid("文件空间路径必须以 / 开头");
        }
        if (raw.indexOf('\\') >= 0) {
            throw invalid("文件空间路径不能包含反斜杠");
        }
        for (int i = 0; i < raw.length(); i++) {
            if (Character.isISOControl(raw.charAt(i))) {
                throw invalid("文件空间路径不能包含控制字符");
            }
        }
        String value = raw.length() > 1 && raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
        if (value.length() > 1) {
            for (String segment : value.substring(1).split("/", -1)) {
                if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || segment.length() > 255) {
                    throw invalid("文件空间路径包含非法目录段");
                }
            }
        }
        if (utf8Length(value) > MAX_PATH_BYTES) {
            throw invalid("文件空间路径长度超过限制");
        }
        return value;
    }

    public static String normalizeDirectory(String raw) {
        return normalize(raw);
    }

    public static String parent(String path) {
        String value = normalize(path);
        int slash = value.lastIndexOf('/');
        return slash <= 0 ? "/" : value.substring(0, slash);
    }

    public static String fileName(String path) {
        String value = normalize(path);
        return value.substring(value.lastIndexOf('/') + 1);
    }

    public static boolean isWithin(String directory, String path) {
        String dir = normalizeDirectory(directory);
        String value = normalize(path);
        return "/".equals(dir) ? value.startsWith("/") : value.startsWith(dir + "/");
    }

    public static String sanitizeFileName(String raw) {
        String name = raw == null ? "file" : raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        StringBuilder cleaned = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!Character.isISOControl(c)) {
                cleaned.append(c);
            }
        }
        name = cleaned.toString().trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            name = "file";
        }
        return fitLeaf(name, 240);
    }

    public static String tempFilePath(String tempDir, String fileName, Instant now, String token) {
        String dir = normalizeDirectory(tempDir);
        String prefix = ("/".equals(dir) ? "" : dir) + "/" + DATE_PATH.format(now) + "/" + token;
        int budget = MAX_PATH_BYTES - utf8Length(prefix) - 1;
        if (budget < 32) {
            throw invalid("临时目录路径过长");
        }
        String leaf = fitLeaf(sanitizeFileName(fileName), budget);
        return normalize(prefix + "/" + leaf);
    }

    private static String fitLeaf(String name, int maxBytes) {
        if (utf8Length(name) <= maxBytes) {
            return name;
        }
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 && utf8Length(name.substring(dot)) <= 24 ? name.substring(dot) : "";
        int baseBudget = maxBytes - utf8Length(ext);
        String base = truncateUtf8(name.substring(0, dot > 0 && !ext.isEmpty() ? dot : name.length()), baseBudget);
        return base + ext;
    }

    private static String truncateUtf8(String value, int maxBytes) {
        if (maxBytes <= 0) {
            return "";
        }
        StringBuilder result = new StringBuilder();
        int bytes = 0;
        for (int offset = 0; offset < value.length(); ) {
            int codePoint = value.codePointAt(offset);
            String unit = new String(Character.toChars(codePoint));
            int size = utf8Length(unit);
            if (bytes + size > maxBytes) {
                break;
            }
            result.append(unit);
            bytes += size;
            offset += Character.charCount(codePoint);
        }
        return result.toString();
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static FileException invalid(String message) {
        return new FileException(400, "INVALID_PATH", message);
    }
}
