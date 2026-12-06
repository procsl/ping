package cn.procsl.ping.apt.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 模板来源(无状态): 发现并加载内置模板、模块模板与显式指定的模板目录。
 * <p>
 * 模板目录默认 {@link #DEFAULT_TEMPLATE_DIR}(`META-INF/ping/templates`):
 * <ul>
 *   <li>**ping-apt 内置**默认模板(打包在处理器 jar 里);</li>
 *   <li>**模块覆盖**: 当前模块 `src/main/resources/META-INF/ping/templates/`, 或输出目录/classpath 同名文件; 同名覆盖内置;</li>
 *   <li>**显式 `-AtemplateDir=...`**(文件系统目录, `File.pathSeparator` 分隔多个); 优先级最高。</li>
 * </ul>
 * 模板 = `*.properties` 或 `*.xml`; `application-xxx.properties` 的 **xxx 字面保留**; `logback.xml` 等 `*.xml` 一并支持。
 */
public final class TemplateSource {

    /** 默认模板目录(classpath 资源 + 模块资源)。 */
    public static final String DEFAULT_TEMPLATE_DIR = "META-INF/ping/templates";

    /** ping-apt 内置的默认模板名(与 src/main/resources/META-INF/ping/templates 保持一致)。 */
    private static final List<String> BUILT_IN_TEMPLATES = List.of(
        "application.properties",
        "application-h2.properties",
        "application-mysql8.properties",
        "application-postgresql.properties",
        "application-ssl.properties",
        "application-openapi.properties",
        "application-monitor.properties",
        "logback.xml"
    );

    /** 一个模板。 */
    public record Template(String name, String content, Kind kind) {
        public enum Kind { PROPERTIES, XML }
    }

    /** 发现并加载模板, 按名去重(后者覆盖前者)。 */
    public List<Template> discover(String templateDirOption, Path moduleBasedir, List<Path> classOutputDirs) {
        // 保序 + 同名覆盖
        Map<String, Template> byName = new LinkedHashMap<>();

        // 1. ping-apt 内置
        for (String name : BUILT_IN_TEMPLATES) {
            readBuiltIn(name).ifPresent(t -> byName.put(t.name(), t));
        }

        // 2. 模块资源(classpath 输出 + src/main/resources)
        List<Path> moduleTemplateDirs = new ArrayList<>();
        if (moduleBasedir != null) {
            moduleTemplateDirs.add(moduleBasedir.resolve("src/main/resources").resolve(DEFAULT_TEMPLATE_DIR));
            moduleTemplateDirs.add(moduleBasedir.resolve(DEFAULT_TEMPLATE_DIR));
        }
        if (classOutputDirs != null) {
            for (Path out : classOutputDirs) {
                if (out != null) moduleTemplateDirs.add(out.resolve(DEFAULT_TEMPLATE_DIR));
            }
        }
        for (Path dir : moduleTemplateDirs) {
            scanDirectory(dir, byName);
        }

        // 3. 显式 -AtemplateDir(最高优先级)
        if (templateDirOption != null && !templateDirOption.isBlank()) {
            for (String part : templateDirOption.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
                String p = part.strip();
                // 也允许逗号分隔
                for (String sub : p.split(",")) {
                    String dir = sub.strip();
                    if (dir.isEmpty()) continue;
                    scanDirectory(Path.of(dir).toAbsolutePath().normalize(), byName);
                }
            }
        }

        return new ArrayList<>(byName.values());
    }

    private void scanDirectory(Path dir, Map<String, Template> byName) {
        if (dir == null || !Files.isDirectory(dir)) return;
        try (Stream<Path> stream = Files.walk(dir)) {
            for (Path path : (Iterable<Path>) stream::iterator) {
                if (!Files.isRegularFile(path)) continue;
                Template.Kind kind = kindOf(path.getFileName().toString());
                if (kind == null) continue;
                String name = path.getFileName().toString();
                try {
                    String content = Files.readString(path, StandardCharsets.UTF_8);
                    byName.put(name, new Template(name, content, kind));
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    private Optional<Template> readBuiltIn(String name) {
        // 内置模板从处理器自身 classpath 读
        try (InputStream in = TemplateSource.class.getClassLoader()
            .getResourceAsStream(DEFAULT_TEMPLATE_DIR + "/" + name)) {
            if (in == null) return Optional.empty();
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return Optional.of(new Template(name, content, kindOf(name)));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** 是否为模板文件; 返回 kind 或 {@code null}。 */
    private Template.Kind kindOf(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".properties")) return Template.Kind.PROPERTIES;
        if (lower.endsWith(".xml")) return Template.Kind.XML;
        return null;
    }

    /** 兼容 `URI` 形式(未使用, 预留)。 */
    @SuppressWarnings("unused")
    private static Path uriToPath(URI uri) {
        return Path.of(uri);
    }

}
