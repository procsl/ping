package cn.procsl.ping.apt.boot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * 构建信息仓库(无状态, 可被任意注解处理器复用)。
 * <p>
 * Maven 在 {@code initialize} 阶段由 {@code build-profile-filter.groovy} 把项目属性、
 * 激活的 profile、合并后的 {@code pom <properties>}、系统属性({@code sys.} 前缀)、
 * 环境变量({@code env.} 前缀)等写入**各模块自己**的
 * {@code <build.directory>/ping/build-info.properties}。本类在编译期只读该固定路径。
 * <p>
 * 按模块分文件存放, 并行构建时不会像系统属性那样互相覆盖。文件不存在或读取失败返回空 Map。
 */
public final class BuildInfoRepository {

    /** 相对 {@code build.directory} 的固定路径。 */
    public static final String RELATIVE_PATH = "ping/build-info.properties";

    private BuildInfoRepository() {
    }

    /** 解析构建信息文件路径; buildDirectory 为 {@code null} 时返回 {@code null}。 */
    public static Path resolvePath(Path buildDirectory) {
        if (buildDirectory == null) {
            return null;
        }
        return buildDirectory.resolve(RELATIVE_PATH);
    }

    /** 读取构建信息; 文件不存在/读取失败返回不可变空 Map。 */
    public static Map<String, String> load(Path buildDirectory) {
        Path path = resolvePath(buildDirectory);
        if (path == null || !Files.isRegularFile(path)) {
            return Collections.emptyMap();
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            return Collections.emptyMap();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (String name : props.stringPropertyNames()) {
            result.put(name, props.getProperty(name));
        }
        return Collections.unmodifiableMap(result);
    }

}
