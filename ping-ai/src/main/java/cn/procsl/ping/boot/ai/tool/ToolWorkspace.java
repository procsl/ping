package cn.procsl.ping.boot.ai.tool;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.Objects;

/** 工具使用的工作区根目录与路径解析。 */
@Component
public class ToolWorkspace {

    private final Path root;

    @Autowired
    public ToolWorkspace(@Value("${ping.ai.workspace-root:${user.dir}}") String configured) {
        this(Path.of(Objects.requireNonNull(configured, "workspaceRoot 不能为空")));
    }

    public ToolWorkspace(Path root) {
        this.root = Objects.requireNonNull(root, "root 不能为空").toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    public Path resolve(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("path 不能为空");
        }
        Path path = Path.of(rawPath);
        Path resolved = path.isAbsolute() ? path : root.resolve(path);
        return resolved.normalize();
    }

    public String display(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        if (normalized.startsWith(root)) {
            Path relative = root.relativize(normalized);
            return relative.toString().isEmpty() ? "." : relative.toString();
        }
        return normalized.toString();
    }
}
