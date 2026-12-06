package cn.procsl.ping.apt.boot;

import java.util.Collections;
import java.util.Map;

/**
 * 解析出的 Maven 项目/模块信息(不可变)。
 * <p>
 * 值来源优先级见 {@link MavenProjectInfoProvider}; {@link #resolve(String)} 负责把多种占位符别名
 * 映射到同一取值, 支持 Maven 风格的 {@code project.*}/{@code module.*} 键名。
 */
public record MavenProjectInfo(
    /** 项目名称(pom {@code <name>}, 缺省回退 artifactId) */
    String projectName,
    /** 模块名称(当前模块 artifactId; 单模块即项目 artifactId) */
    String moduleName,
    /** 当前模块 artifactId */
    String artifactId,
    /** groupId */
    String groupId,
    /** version */
    String version,
    /** 模块根目录(含 pom.xml) */
    String basedir,
    /** packaging(jar/pom/...) */
    String packaging,
    /** target 目录(${project.build.directory}) */
    String buildDirectory,
    /** classes 输出目录(${project.build.outputDirectory}) */
    String outputDirectory,
    /** finalName */
    String finalName,
    /** pom {@code <properties>}(不含上面已提取的标准字段) */
    Map<String, String> properties,
    /** 注解处理器 {@code -A} 选项 */
    Map<String, String> options,
    /** 构建信息(groovy 写出的 build-info.properties, 含 profile 合并后的属性/系统属性/环境变量) */
    Map<String, String> buildInfo
) {

    public MavenProjectInfo {
        properties = properties == null ? Collections.emptyMap() : Map.copyOf(properties);
        options = options == null ? Collections.emptyMap() : Map.copyOf(options);
        buildInfo = buildInfo == null ? Collections.emptyMap() : Map.copyOf(buildInfo);
    }

    /** 空对象。 */
    public static MavenProjectInfo empty(Map<String, String> options) {
        return new MavenProjectInfo(null, null, null, null, null, null, null, null, null, null,
            Collections.emptyMap(), options, Collections.emptyMap());
    }

    /**
     * 解析占位符 key → 取值; 找不到返回 {@code null}。
     * <p>
     * 支持别名(大小写/分隔符不敏感地覆盖 Maven 常见名):
     * {@code project.name}/{@code name}/{@code projectName},
     * {@code module.name}/{@code moduleName}/{@code project.artifactId}/{@code artifactId}/{@code project.module},
     * {@code project.version}/{@code version}, {@code project.groupId}/{@code groupId},
     * {@code project.basedir}/{@code basedir}/{@code project.build.directory}, ...
     * <p>
     * 未命中标准字段时, 依次查构建信息文件(见 {@link BuildInfoRepository})、pom {@code <properties>}、
     * 环境变量(键 {@code key} 与 {@code project.key} 都试)。
     */
    public String resolve(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String k = key.strip();

        // 1. 显式 -A 覆盖(最高优先级; 完全相同键或去掉前缀)
        String opt = lookup(options, k);
        if (opt != null) {
            return opt;
        }

        // 2. 标准字段
        String std = standard(k);
        if (std != null) {
            return std;
        }

        // 2.5 构建信息(Maven initialize 阶段写出, 含 profile 合并后的属性)
        String buildValue = lookup(buildInfo, k);
        if (buildValue != null) {
            return buildValue;
        }

        // 3. pom <properties>
        String prop = lookup(properties, stripProjectPrefix(k));
        if (prop != null) {
            return prop;
        }
        prop = lookup(properties, k);
        if (prop != null) {
            return prop;
        }

        // 4. 环境变量
        String env = lookup(System.getenv(), k.replace('.', '_').toUpperCase(java.util.Locale.ROOT));
        if (env != null) {
            return env;
        }
        return null;
    }

    private String standard(String k) {
        String norm = k.replace('-', '.').toLowerCase(java.util.Locale.ROOT);
        String bare = stripProjectPrefix(norm);

        if (isOneOf(bare, "name", "projectname", "project.name", "project.title")) return firstNonBlank(projectName, artifactId);
        // module.* -> 模块名(artifactId)
        if (isOneOf(bare, "module", "modulename", "module.name", "project.module", "project.modulename",
            "module.artifactid")) return firstNonBlank(moduleName, artifactId);
        // artifactId -> artifactId
        if (isOneOf(bare, "artifactid", "project.artifactid")) return firstNonBlank(artifactId, moduleName);
        if (isOneOf(bare, "groupid", "project.groupid", "group")) return groupId;
        if (isOneOf(bare, "version", "project.version")) return firstNonBlank(version, lookup(properties, "revision"));
        // Maven CI-friendly <revision> 属性优先, 回退 version
        if (bare.equals("revision")) return firstNonBlank(lookup(properties, "revision"), version);
        if (isOneOf(bare, "basedir", "project.basedir", "basedir", "project.root", "maven.basedir")) return basedir;
        if (isOneOf(bare, "packaging", "project.packaging")) return packaging;
        if (isOneOf(bare, "project.build.directory", "build.directory", "target", "project.target")) return buildDirectory;
        if (isOneOf(bare, "project.build.outputdirectory", "build.outputdirectory", "output.directory", "classes"))
            return outputDirectory;
        if (isOneOf(bare, "finalname", "build.finalname", "project.build.finalname", "project.finalname")) return finalName;
        return null;
    }

    private static String stripProjectPrefix(String k) {
        String s = k;
        if (s.startsWith("project.")) s = s.substring("project.".length());
        return s;
    }

    private static boolean isOneOf(String v, String... names) {
        for (String n : names) {
            if (n.equals(v)) return true;
        }
        return false;
    }

    private static String lookup(Map<String, String> map, String key) {
        if (map == null || key == null) return null;
        String v = map.get(key);
        if (v != null) return v;
        // 大小写不敏感兜底
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b;
    }

}
