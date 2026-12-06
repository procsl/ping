package cn.procsl.ping.apt.config;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link TemplateRenderer} 单元测试。 */
class TemplateRendererTest {

    @Test
    void 支持美元大括号与At两种占位符() {
        Map<String, String> ctx = Map.of("project.name", "Ping", "module.name", "ping-jpa", "project.version", "1.0.2");
        String out = TemplateRenderer.render(
            "name=${project.name};module=@module.name@;ver=${project.version};again=@project.name@", ctx::get);
        assertEquals("name=Ping;module=ping-jpa;ver=1.0.2;again=Ping", out);
    }

    @Test
    void 未知key原样保留() {
        assertEquals("a=${unknown};b=@nope@;c=${module.name}",
            TemplateRenderer.render("a=${unknown};b=@nope@;c=${module.name}", k -> null));
    }

    @Test
    void 空key与空串不动() {
        assertEquals("${} @ @x", TemplateRenderer.render("${} @ @x", k -> "X"));
    }

    @Test
    void 美元转义() {
        assertEquals("${project.name}", TemplateRenderer.render("$${project.name}", k -> "Ping"));
    }

    @Test
    void 文件名占位符() {
        assertEquals("application-ping-jpa.properties",
            TemplateRenderer.render("application-${module.name}.properties", k -> "module.name".equals(k) ? "ping-jpa" : null));
    }

    @Test
    void logback运行期占位符保留() {
        // logback 自己的 ${...} 运行期属性, 我们不认识 -> 原样保留
        String in = "<root level=\"${LOG_LEVEL}\"><property name=\"X\" value=\"1\"/></root>";
        assertEquals(in, TemplateRenderer.render(in, k -> null));
    }

    @Test
    void 空输入() {
        assertEquals("", TemplateRenderer.render("", k -> "x"));
        assertEquals(null, TemplateRenderer.render(null, k -> "x"));
    }

}
