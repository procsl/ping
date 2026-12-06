package cn.procsl.ping.apt.config;

import javax.annotation.processing.Filer;
import javax.annotation.processing.ProcessingEnvironment;
import javax.tools.Diagnostic;
import javax.tools.JavaFileManager;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 把生成的配置文件写出。
 * <p>
 * 主输出 `StandardLocation.SOURCE_OUTPUT`(默认 `target/generated-sources/annotations`);
 * **同时镜像到 `StandardLocation.CLASS_OUTPUT`(target/classes)** 以保证**编译后进入 jar 包**
 * (`-AmirrorClassOutput=false` 可关闭)。`-AoutputLocation=CLASS_OUTPUT` 可切主输出位置。
 */
public final class OutputWriter {

    private OutputWriter() {
    }

    public static void write(ProcessingEnvironment env, String name, String content, boolean mirrorClassOutput) {
        String safeName = sanitizeName(name);
        StandardLocation location = outputLocation(env);

        // 1. 主输出: Filer
        try {
            var fileObject = env.getFiler().createResource(location, "", safeName);
            try (Writer w = fileObject.openWriter()) {
                w.write(content);
            }
        } catch (IOException | RuntimeException e) {
            env.getMessager().printMessage(Diagnostic.Kind.WARNING,
                "ping-apt 写入 " + safeName + " 失败: " + e.getMessage());
        }

        // 2. 镜像到 CLASS_OUTPUT(target/classes), 保证进 jar; 直接文件系统写, 绕过 Filer 重复限制
        if (mirrorClassOutput) {
            resolveLocationDir(env.getFiler(), StandardLocation.CLASS_OUTPUT).ifPresent(out -> {
                try {
                    Files.createDirectories(out);
                    Files.writeString(out.resolve(safeName), content, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    env.getMessager().printMessage(Diagnostic.Kind.WARNING,
                        "ping-apt 镜像 " + safeName + " 到 classes 失败: " + e.getMessage());
                }
            });
        }
    }

    private static StandardLocation outputLocation(ProcessingEnvironment env) {
        String opt = env.getOptions().get("outputLocation");
        if (opt == null) opt = env.getOptions().get("ping.outputLocation");
        if ("CLASS_OUTPUT".equalsIgnoreCase(opt)) return StandardLocation.CLASS_OUTPUT;
        return StandardLocation.SOURCE_OUTPUT;
    }

    /** 解析某 StandardLocation 的输出目录(用 Filer 探针 + URI)。 */
    public static Optional<Path> resolveLocationDir(Filer filer, StandardLocation location) {
        try {
            JavaFileManager.Location loc = location;
            URI uri = filer.getResource(loc, "", "__apt_probe__").toUri();
            Path p = Path.of(uri);
            Path parent = p.getParent();
            return Optional.ofNullable(parent == null ? p : parent);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static String sanitizeName(String name) {
        // 不允许路径穿越; 模板名一般就是文件名
        String n = name.strip().replace('\\', '/');
        int slash = n.lastIndexOf('/');
        return slash >= 0 ? n.substring(slash + 1) : n;
    }

}
