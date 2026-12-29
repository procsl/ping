package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class WorkspacePaths {

    private final Path localRoot;
    private final Path localRealRoot;
    private final String posixRoot;

    private WorkspacePaths(Path localRoot, Path localRealRoot, String posixRoot) {
        this.localRoot = localRoot;
        this.localRealRoot = localRealRoot;
        this.posixRoot = posixRoot;
    }

    static WorkspacePaths local(Path root) {
        Path absolute = root.toAbsolutePath().normalize();
        Path real = absolute;
        try {
            if (Files.exists(absolute)) {
                real = absolute.toRealPath();
            }
        } catch (IOException ignored) {
        }
        return new WorkspacePaths(absolute, real, null);
    }

    static WorkspacePaths posix(String root) {
        String cleaned = cleanPosix(root);
        if (cleaned.isEmpty() || ".".equals(cleaned)) {
            cleaned = ".";
        }
        return new WorkspacePaths(null, null, cleaned);
    }

    boolean isLocal() {
        return localRoot != null;
    }

    Path rootPath() {
        return localRoot;
    }

    String relative(String rawPath) {
        if (localRoot != null) {
            return localRelative(rawPath);
        }
        return posixRelative(rawPath);
    }

    String full(String relativePath) {
        String rel = relativePath == null ? "" : relativePath.replace('\\', '/');
        if (localRoot != null) {
            return rel.isEmpty() ? localRoot.toString() : localRoot.resolve(rel).normalize().toString();
        }
        if (posixRoot.startsWith("/")) {
            String base = posixRoot.equals("/") ? "" : posixRoot;
            return rel.isEmpty() ? posixRoot : base + "/" + rel;
        }
        return rel.isEmpty() ? posixRoot : posixRoot + "/" + rel;
    }

    String displayRoot() {
        return localRoot != null ? localRoot.toString() : posixRoot;
    }

    private String localRelative(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        Path input;
        try {
            input = Path.of(rawPath.trim());
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("非法路径: " + rawPath);
        }
        Path candidate = input.isAbsolute() ? input.normalize() : localRoot.resolve(input).normalize();
        if (!candidate.startsWith(localRoot)) {
            throw outside(rawPath);
        }
        Path probe = candidate;
        while (probe != null && !Files.exists(probe)) {
            probe = probe.getParent();
        }
        if (probe != null) {
            try {
                Path real = probe.toRealPath();
                if (!real.startsWith(localRealRoot)) {
                    throw outside(rawPath);
                }
            } catch (IOException error) {
                throw new IllegalArgumentException("无法解析路径: " + rawPath);
            }
        }
        return toUnix(localRoot.relativize(candidate).toString());
    }

    private String posixRelative(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String input = rawPath.trim().replace('\\', '/');
        String candidate = cleanPosix(input.startsWith("/") ? input : posixRoot + "/" + input);
        boolean rootAbs = posixRoot.startsWith("/");
        if (rootAbs) {
            if (!posixRoot.equals("/") && !candidate.equals(posixRoot) && !candidate.startsWith(posixRoot + "/")) {
                throw outside(rawPath);
            }
            String rel = posixRoot.equals("/") ? candidate.substring(1) : candidate.substring(posixRoot.length()).replaceFirst("^/", "");
            return rel.equals("..") || rel.startsWith("../") ? outsideRel(rawPath) : rel;
        }
        if (!candidate.startsWith(posixRoot + "/") && !candidate.equals(posixRoot)) {
            throw outside(rawPath);
        }
        String rel = candidate.equals(posixRoot) ? "" : candidate.substring(posixRoot.length() + 1);
        return rel.equals("..") || rel.startsWith("../") ? outsideRel(rawPath) : rel;
    }

    private static String cleanPosix(String value) {
        String text = value == null ? "" : value.trim();
        boolean absolute = text.startsWith("/");
        List<String> parts = new ArrayList<>();
        for (String part : text.split("/")) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (!parts.isEmpty() && !"..".equals(parts.get(parts.size() - 1))) {
                    parts.remove(parts.size() - 1);
                } else if (!absolute) {
                    parts.add("..");
                }
            } else {
                parts.add(part);
            }
        }
        String joined = String.join("/", parts);
        return absolute ? "/" + joined : joined;
    }

    private static String toUnix(String value) {
        return value.replace('\\', '/');
    }

    private static ServiceException outside(String raw) {
        return new ServiceException(403, "WORKSPACE_PATH_OUTSIDE", "路径超出工作区根目录: " + raw);
    }

    private static String outsideRel(String raw) {
        throw outside(raw);
    }
}
