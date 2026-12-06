package cn.procsl.ping.apt.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.lang.model.SourceVersion;

import javax.annotation.processing.ProcessingEnvironment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** {@link MavenProjectInfoResolver} 单元测试。 */
class MavenProjectInfoResolverTest {

    @Test
    void 从pom_xml解析项目与模块属性(@TempDir Path tmp) throws IOException {
        Files.writeString(tmp.resolve("pom.xml"), """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
                <modelVersion>4.0.0</modelVersion>
                <groupId>cn.procsl</groupId>
                <artifactId>ping-jpa</artifactId>
                <version>1.0.2-SNAPSHOT</version>
                <name>Ping JPA 模块</name>
                <packaging>jar</packaging>
                <properties>
                    <database.type>h2</database.type>
                    <ping.version>1.0.2-SNAPSHOT</ping.version>
                </properties>
            </project>
            """);

        MavenProjectInfo info = resolve(env(Map.of("project.basedir", tmp.toString())));

        assertEquals("ping-jpa", info.artifactId());
        assertEquals("ping-jpa", info.moduleName());
        assertEquals("Ping JPA 模块", info.projectName());
        assertEquals("cn.procsl", info.groupId());
        assertEquals("1.0.2-SNAPSHOT", info.version());
        assertEquals("jar", info.packaging());
        assertEquals(tmp.toAbsolutePath().normalize().toString(), info.basedir());
        assertTrue(info.buildDirectory().endsWith("target"), info.buildDirectory());
        assertTrue(info.outputDirectory().endsWith("classes"));
        assertEquals("ping-jpa-1.0.2-SNAPSHOT", info.finalName());
        // pom <properties>
        assertEquals("h2", info.resolve("database.type"));
        assertEquals("1.0.2-SNAPSHOT", info.resolve("ping.version"));
    }

    @Test
    void 项目名回退artifactId() throws IOException {
        Path tmp = Files.createTempDirectory("apt-mvn");
        Files.writeString(tmp.resolve("pom.xml"), """
            <project><artifactId>mod</artifactId><version>1</version></project>
            """);
        MavenProjectInfo info = resolve(env(Map.of("basedir", tmp.toString())));
        assertEquals("mod", info.projectName());
        assertEquals("mod", info.moduleName());
        assertEquals("mod", info.artifactId());
    }

    @Test
    void 父pom_groupId兜底(@TempDir Path tmp) throws IOException {
        Files.writeString(tmp.resolve("pom.xml"), """
            <project>
                <parent><groupId>cn.parent</groupId><artifactId>p</artifactId><version>1</version></parent>
                <artifactId>child</artifactId>
            </project>
            """);
        MavenProjectInfo info = resolve(env(Map.of("basedir", tmp.toString())));
        assertEquals("cn.parent", info.groupId());
        assertEquals("child", info.artifactId());
    }

    @Test
    void A选项优先级最高(@TempDir Path tmp) throws IOException {
        Files.writeString(tmp.resolve("pom.xml"),
            "<project><groupId>g</groupId><artifactId>a</artifactId><name>N</name><version>1</version></project>");
        MavenProjectInfo info = resolve(env(Map.of(
            "basedir", tmp.toString(),
            "project.name", "OverrideName",
            "module.name", "override-module",
            "project.version", "9.9")));
        assertEquals("OverrideName", info.projectName());
        assertEquals("override-module", info.moduleName());
        assertEquals("9.9", info.resolve("project.version"));
        // -A 选项也能解析任意 key
        assertEquals("9.9", info.resolve("version"));
    }

    @Test
    void resolve_别名映射() {
        MavenProjectInfo info = new MavenProjectInfo(
            "Proj", "mod", "art", "grp", "1.0", "/base", "jar", "/base/target", "/base/target/classes",
            "art-1.0", Map.of("custom", "C", "revision", "R"), Map.of("extra", "E"),
            Map.of("database.type", "h2"));
        assertEquals("Proj", info.resolve("project.name"));
        assertEquals("Proj", info.resolve("projectName"));
        assertEquals("Proj", info.resolve("name"));
        assertEquals("mod", info.resolve("module.name"));
        assertEquals("mod", info.resolve("moduleName"));
        assertEquals("art", info.resolve("project.artifactId"));
        assertEquals("art", info.resolve("artifactId"));
        assertEquals("grp", info.resolve("project.groupId"));
        assertEquals("1.0", info.resolve("project.version"));
        assertEquals("/base", info.resolve("project.basedir"));
        assertEquals("/base/target", info.resolve("project.build.directory"));
        assertEquals("/base/target/classes", info.resolve("project.build.outputDirectory"));
        assertEquals("art-1.0", info.resolve("project.build.finalName"));
        assertEquals("C", info.resolve("custom"));
        assertEquals("C", info.resolve("project.custom")); // 去前缀查 properties
        assertEquals("E", info.resolve("extra"));          // -A 选项
        assertEquals("h2", info.resolve("database.type"));  // 构建信息
        assertEquals("R", info.resolve("revision"));
        assertNull(info.resolve("不存在"));
    }

    @Test
    void 无pom与无basedir安全() {
        MavenProjectInfo info = resolve(env(Map.of()));
        assertNotNull(info);
    }

    // ---- helpers ----

    private MavenProjectInfo resolve(ProcessingEnvironment env) {
        return new MavenProjectInfoResolver().resolve(env, null);
    }

    private ProcessingEnvironment env(Map<String, String> options) {
        return new ProcessingEnvironment() {
            @Override public Map<String, String> getOptions() { return options; }
            @Override public javax.annotation.processing.Messager getMessager() { throw new UnsupportedOperationException(); }
            @Override public javax.annotation.processing.Filer getFiler() { throw new UnsupportedOperationException(); }
            @Override public javax.lang.model.util.Elements getElementUtils() { throw new UnsupportedOperationException(); }
            @Override public javax.lang.model.util.Types getTypeUtils() { throw new UnsupportedOperationException(); }
            @Override public SourceVersion getSourceVersion() { return SourceVersion.latestSupported(); }
            @Override public java.util.Locale getLocale() { return java.util.Locale.ROOT; }
        };
    }
}
