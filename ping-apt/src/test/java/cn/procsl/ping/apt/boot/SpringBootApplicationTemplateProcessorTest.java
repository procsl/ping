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
    void 基于SpringBootApplication生成application_xxx与logback() {
        var result = AptTestCompiler.compile(
            Map.of("com.example.DemoApplication", APP),
            new SpringBootApplicationTemplateProcessor());

        assertTrue(result.success(), () -> "应编译成功: " + result.errors());

        // application-xxx.properties: xxx 字面保留
        var app = result.generatedSource("application-xxx.properties");
        assertTrue(app.isPresent(), () -> "应生成 application-xxx.properties, 实际: " + result.generatedSources().keySet());
        String appSrc = app.get();
        // Maven 项目属性被插入(项目名/模块名)
        assertTrue(appSrc.contains("spring.application.name="), appSrc);
        assertTrue(appSrc.contains("ping.module.name="), appSrc);
        // 模块名 = ping-apt(standalone basedir) 或未知时保留占位符; 至少 key 存在
        assertFalse(appSrc.contains("ping.module.name=\n"), appSrc);

        // logback.xml 模块支持
        var logback = result.generatedSource("logback.xml");
        assertTrue(logback.isPresent(), () -> "应生成 logback.xml, 实际: " + result.generatedSources().keySet());
        String logbackSrc = logback.get();
        assertTrue(logbackSrc.contains("<configuration"), logbackSrc);
        assertTrue(logbackSrc.contains("<contextName>"), logbackSrc);
        assertFalse(logbackSrc.contains("${module.name}"), "module.name 应被替换: " + logbackSrc);
    }

    @Test
    void 显式templateDir模板_插入项目名模块名(@TempDir Path tmp) throws IOException {
        Path templates = tmp.resolve("templates");
        Files.createDirectories(templates);
        Files.writeString(templates.resolve("application-xxx.properties"),
            "app=${project.name}\nmodule=${module.name}\nartifact=@project.artifactId@\nver=@project.version@\n");
        Files.writeString(templates.resolve("logback.xml"),
            "<configuration><contextName>${module.name}</contextName></configuration>");

        // 模块根 + pom
        Path module = tmp.resolve("mymod");
        Files.createDirectories(module);
        Files.writeString(module.resolve("pom.xml"),
            "<project><groupId>cn.x</groupId><artifactId>mymod</artifactId><version>3.2.1</version><name>My Module</name></project>");

        String oldBasedir = System.getProperty("basedir");
        try {
            System.setProperty("basedir", module.toString());
            // 用 -A 传 templateDir: 我们的 harness 不支持 -A, 改用模块资源目录覆盖
            Path modTemplates = module.resolve("src/main/resources/META-INF/ping/templates");
            Files.createDirectories(modTemplates);
            Files.writeString(modTemplates.resolve("application-xxx.properties"),
                "app=${project.name}\nmodule=${module.name}\nartifact=@project.artifactId@\nver=@project.version@\n");
            Files.writeString(modTemplates.resolve("logback.xml"),
                "<configuration><contextName>${module.name}</contextName></configuration>");

            var result = AptTestCompiler.compile(
                Map.of("com.example.DemoApplication", APP),
                new SpringBootApplicationTemplateProcessor());

            assertTrue(result.success(), () -> result.errors().toString());
            String appSrc = result.generatedSource("application-xxx.properties").orElseThrow();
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
        Files.writeString(resources.resolve("application-xxx.properties"),
            "# 我的项目配置\nspring.application.name=MyOwn\nserver.port=9999\n");

        String oldBasedir = System.getProperty("basedir");
        try {
            System.setProperty("basedir", module.toString());
            var result = AptTestCompiler.compile(
                Map.of("com.example.DemoApplication", APP),
                new SpringBootApplicationTemplateProcessor());
            assertTrue(result.success(), () -> result.errors().toString());

            String appSrc = result.generatedSource("application-xxx.properties").orElseThrow();
            // 项目已有值优先, 原样保留
            assertTrue(appSrc.contains("spring.application.name=MyOwn"), appSrc);
            assertFalse(appSrc.contains("spring.application.name=m\n"), appSrc);
            assertTrue(appSrc.contains("server.port=9999"), appSrc);
            assertTrue(appSrc.contains("# 我的项目配置"), appSrc);
            // 模板缺失键被补充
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
    void 非SpringBootApplication不触发() {
        var result = AptTestCompiler.compile(
            Map.of("com.example.Plain", "package com.example; public class Plain {}"),
            new SpringBootApplicationTemplateProcessor());
        assertTrue(result.success());
        assertTrue(result.generatedSources().isEmpty(), () -> result.generatedSources().keySet().toString());
    }

}
