package cn.procsl.ping.apt.boot;

import cn.procsl.ping.apt.testing.AptTestCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link SpringBootApplicationTemplateProcessor} 端到端测试。
 */
class SpringBootApplicationTemplateProcessorTest {

    private static final String APP = """
        package com.example;
        import org.springframework.boot.autoconfigure.SpringBootApplication;
        @SpringBootApplication
        public class DemoApplication {
            public static void main(String[] args) {}
        }
        """;

    @Test
    void 基于SpringBootApplication生成application与logback() {
        var result = AptTestCompiler.compile(
            Map.of("com.example.DemoApplication", APP),
            new SpringBootApplicationTemplateProcessor());

        assertTrue(result.success(), () -> "应编译成功: " + result.errors());

        // 无激活 profile 时, 只生成无 profile 后缀的模板
        var app = result.generatedSource("application.properties");
        assertTrue(app.isPresent(), () -> "应生成 application.properties, 实际: " + result.generatedSources().keySet());
        String appSrc = app.get();
        assertTrue(appSrc.contains("spring.application.name="), appSrc);
        assertTrue(appSrc.contains("spring.application.name=ping-apt"), appSrc); // artifactId 已插入
        assertTrue(appSrc.contains("spring.config.import="), appSrc);

        var logback = result.generatedSource("logback.xml");
        assertTrue(logback.isPresent(), () -> "应生成 logback.xml, 实际: " + result.generatedSources().keySet());
        String logbackSrc = logback.get();
        assertTrue(logbackSrc.contains("<configuration"), logbackSrc);
        assertTrue(logbackSrc.contains("<contextName>"), logbackSrc);

        // profile 模板未被激活 -> 不生成
        assertTrue(result.generatedSource("application-h2.properties").isEmpty());
        assertTrue(result.generatedSource("application-mysql8.properties").isEmpty());
        assertTrue(result.generatedSource("application-postgresql.properties").isEmpty());
    }

    @Test
    void 模块模板覆盖内置模板_插入项目名模块名(@TempDir Path tmp) throws IOException {
        Path module = tmp.resolve("mymod");
        Files.createDirectories(module);
        Files.writeString(module.resolve("pom.xml"),
            "<project><groupId>cn.x</groupId><artifactId>mymod</artifactId><version>3.2.1</version><name>My Module</name></project>");
        Path templates = module.resolve("src/main/resources/META-INF/ping/templates");
        Files.createDirectories(templates);
        Files.writeString(templates.resolve("application.properties"),
            "app=${project.name}\nmodule=${module.name}\nartifact=@project.artifactId@\nver=@project.version@\n");
        Files.writeString(templates.resolve("logback.xml"),
            "<configuration><contextName>${module.name}</contextName></configuration>");

        String oldBasedir = System.getProperty("basedir");
        try {
            System.setProperty("basedir", module.toString());
            var result = AptTestCompiler.compile(
                Map.of("com.example.DemoApplication", APP),
                new SpringBootApplicationTemplateProcessor());

            assertTrue(result.success(), () -> result.errors().toString());
            String appSrc = result.generatedSource("application.properties").orElseThrow();
            assertTrue(appSrc.contains("app=My Module"), appSrc);       // 项目名称
            assertTrue(appSrc.contains("module=mymod"), appSrc);        // 模块名称
            assertTrue(appSrc.contains("artifact=mymod"), appSrc);
            assertTrue(appSrc.contains("ver=3.2.1"), appSrc);
            String logback = result.generatedSource("logback.xml").orElseThrow();
            assertTrue(logback.contains("<contextName>mymod</contextName>"), logback);
        } finally {
            if (oldBasedir == null) System.clearProperty("basedir"); else System.setProperty("basedir", oldBasedir);
        }
    }

    @Test
    void 已存在同名properties_键级合并_项目优先(@TempDir Path tmp) throws IOException {
        Path module = tmp.resolve("m");
        Path resources = module.resolve("src/main/resources");
        Files.createDirectories(resources);
        Files.writeString(module.resolve("pom.xml"), "<project><artifactId>m</artifactId></project>");
        // 项目已有同名文件
        Files.writeString(resources.resolve("application.properties"),
            "# 我的项目配置\nspring.application.name=MyOwn\nserver.port=9999\n");
        // 模块模板(同名覆盖内置)
        Path templates = resources.resolve("META-INF/ping/templates");
        Files.createDirectories(templates);
        Files.writeString(templates.resolve("application.properties"),
            "spring.application.name=ping\nspring.main.banner-mode=off\nping.module.name=${module.name}\n");

        String oldBasedir = System.getProperty("basedir");
        try {
            System.setProperty("basedir", module.toString());
            var result = AptTestCompiler.compile(
                Map.of("com.example.DemoApplication", APP),
                new SpringBootApplicationTemplateProcessor());
            assertTrue(result.success(), () -> result.errors().toString());

            String appSrc = result.generatedSource("application.properties").orElseThrow();
            // 项目已有值优先, 原样保留
            assertTrue(appSrc.contains("spring.application.name=MyOwn"), appSrc);
            assertFalse(appSrc.contains("spring.application.name=ping\n"), appSrc);
            assertTrue(appSrc.contains("server.port=9999"), appSrc);
            assertTrue(appSrc.contains("# 我的项目配置"), appSrc);
            // 模板缺失键被补充
            assertTrue(appSrc.contains("spring.main.banner-mode=off"), appSrc);
            assertTrue(appSrc.contains("ping.module.name="), appSrc);
        } finally {
            if (oldBasedir == null) System.clearProperty("basedir"); else System.setProperty("basedir", oldBasedir);
        }
    }

    @Test
    void 已存在logback_不覆盖(@TempDir Path tmp) throws IOException {
        Path module = tmp.resolve("m");
        Path resources = module.resolve("src/main/resources");
        Files.createDirectories(resources);
        Files.writeString(module.resolve("pom.xml"), "<project><artifactId>m</artifactId></project>");
        String myLogback = "<configuration><contextName>mine</contextName></configuration>";
        Files.writeString(resources.resolve("logback.xml"), myLogback);

        String oldBasedir = System.getProperty("basedir");
        try {
            System.setProperty("basedir", module.toString());
            var result = AptTestCompiler.compile(
                Map.of("com.example.DemoApplication", APP),
                new SpringBootApplicationTemplateProcessor());
            assertTrue(result.success(), () -> result.errors().toString());
            // 项目已有 logback.xml, 生成的不覆盖; generated 里不应有 logback.xml
            assertFalse(result.generatedSource("logback.xml").isPresent(),
                () -> "项目已有 logback.xml 不应被生成覆盖: " + result.generatedSources().keySet());
            // 项目自己的保持原样
            assertEquals(myLogback, Files.readString(resources.resolve("logback.xml")));
        } finally {
            if (oldBasedir == null) System.clearProperty("basedir"); else System.setProperty("basedir", oldBasedir);
        }
    }

    @Test
    void 内置模板_按profile生成(@TempDir Path tmp) throws IOException {
        Path module = tmp.resolve("m");
        Files.createDirectories(module);
        Files.writeString(module.resolve("pom.xml"), "<project><artifactId>m</artifactId></project>");
        Path buildInfo = module.resolve("target/ping/build-info.properties");
        Files.createDirectories(buildInfo.getParent());
        Files.writeString(buildInfo, "active.profiles=h2\n");
        // 模块自带 application.properties, 用于验证合并; 其余走内置模板
        Path resources = module.resolve("src/main/resources");
        Files.createDirectories(resources);
        Files.writeString(resources.resolve("application.properties"), "server.port=8080\n");

        String oldBasedir = System.getProperty("basedir");
        try {
            System.setProperty("basedir", module.toString());
            var result = AptTestCompiler.compile(
                Map.of("com.example.DemoApplication", APP),
                new SpringBootApplicationTemplateProcessor());
            assertTrue(result.success(), () -> result.errors().toString());

            assertTrue(result.generatedSource("application.properties").isPresent(), "内置基础模板");
            assertTrue(result.generatedSource("application-h2.properties").isPresent(), "h2 profile 命中");
            assertTrue(result.generatedSource("application-mysql8.properties").isEmpty(), "mysql8 未激活");
            assertTrue(result.generatedSource("logback.xml").isPresent(), "内置 logback");
        } finally {
            if (oldBasedir == null) System.clearProperty("basedir"); else System.setProperty("basedir", oldBasedir);
        }
    }

    @Test
    void profile匹配_只生成激活的模板(@TempDir Path tmp) throws IOException {
        Path module = tmp.resolve("m");
        Files.createDirectories(module);
        Files.writeString(module.resolve("pom.xml"), "<project><artifactId>m</artifactId></project>");
        // groovy 在 initialize 阶段写出的构建信息, 只激活 h2
        Path buildInfo = module.resolve("target/ping/build-info.properties");
        Files.createDirectories(buildInfo.getParent());
        Files.writeString(buildInfo, "active.profiles=h2\n");
        // 模板: 基础 + h2 + mysql8
        Path templates = module.resolve("src/main/resources/META-INF/ping/templates");
        Files.createDirectories(templates);
        Files.writeString(templates.resolve("application.properties"), "base=1\n");
        Files.writeString(templates.resolve("application-h2.properties"), "db=h2\n");
        Files.writeString(templates.resolve("application-mysql8.properties"), "db=mysql\n");

        String oldBasedir = System.getProperty("basedir");
        try {
            System.setProperty("basedir", module.toString());
            var result = AptTestCompiler.compile(
                Map.of("com.example.DemoApplication", APP),
                new SpringBootApplicationTemplateProcessor());
            assertTrue(result.success(), () -> result.errors().toString());

            assertTrue(result.generatedSource("application.properties").isPresent());
            assertTrue(result.generatedSource("application-h2.properties").isPresent(),
                () -> "h2 已激活, 应生成: " + result.generatedSources().keySet());
            assertTrue(result.generatedSource("application-mysql8.properties").isEmpty(),
                () -> "mysql8 未激活, 不应生成: " + result.generatedSources().keySet());
        } finally {
            if (oldBasedir == null) System.clearProperty("basedir"); else System.setProperty("basedir", oldBasedir);
        }
    }

    @Test
    void 非SpringBootApplication不触发() {
        var result = AptTestCompiler.compile(
            Map.of("com.example.Plain", "package com.example; public class Plain {}"),
            new SpringBootApplicationTemplateProcessor());
        assertTrue(result.success());
        assertTrue(result.generatedSources().isEmpty(), () -> result.generatedSources().keySet().toString());
    }

}
