package cn.procsl.ping.apt.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** {@link PropertiesMerger} 单元测试。 */
class PropertiesMergerTest {

    @Test
    void 项目无同名文件输出渲染模板() {
        String template = "a=1\nb=2\n";
        assertEquals(template, PropertiesMerger.merge(null, template));
        assertEquals(template, PropertiesMerger.merge("  ", template));
    }

    @Test
    void 键级合并_项目已有优先_原样保留加追加缺失键() {
        String project = "# 项目注释\nserver.port=9090\nspring.application.name=MyApp\n";
        String template = "server.port=8080\nspring.application.name=ping\nping.module.name=ping-x\nextra=42\n";
        String merged = PropertiesMerger.merge(project, template);

        // 项目原样保留(注释 + 顺序 + 已有值优先)
        assertTrue(merged.startsWith("# 项目注释\nserver.port=9090\nspring.application.name=MyApp"), merged);
        // 项目已有键不被模板覆盖
        assertTrue(merged.contains("server.port=9090"), merged);
        assertFalse(merged.contains("server.port=8080"), merged);
        assertTrue(merged.contains("spring.application.name=MyApp"), merged);
        assertFalse(merged.contains("spring.application.name=ping\n"), merged);
        // 模板缺失键追加
        assertTrue(merged.contains("ping.module.name=ping-x"), merged);
        assertTrue(merged.contains("extra=42"), merged);
        // 合并结果仍是合法 properties, 项目值取胜
        java.util.Properties p = new java.util.Properties();
        try {
            p.load(new java.io.StringReader(merged));
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
        assertEquals("9090", p.getProperty("server.port"));
        assertEquals("MyApp", p.getProperty("spring.application.name"));
        assertEquals("ping-x", p.getProperty("ping.module.name"));
        assertEquals("42", p.getProperty("extra"));
    }

    @Test
    void keys解析标准properties语法() {
        var keys = PropertiesMerger.keys("a=1\nb:2\nc 3\n#x=9\n!y=9\nspace\\ key=1\n");
        assertTrue(keys.contains("a"));
        assertTrue(keys.contains("b"));
        assertTrue(keys.contains("c"));
        assertTrue(keys.contains("space key"));
        assertFalse(keys.contains("x"));
        assertFalse(keys.contains("y"));
    }

    @Test
    void hasConflicts() {
        assertTrue(PropertiesMerger.hasConflicts("a=1\n", "a=2\n"));
        assertFalse(PropertiesMerger.hasConflicts("a=1\n", "b=2\n"));
        assertFalse(PropertiesMerger.hasConflicts(null, "a=1\n"));
    }

    @Test
    void 项目无尾换行时合并仍合法() {
        String merged = PropertiesMerger.merge("a=1", "a=1\nb=2\n");
        assertTrue(merged.contains("a=1"), merged);
        assertTrue(merged.contains("b=2"), merged);
    }

}
