package cn.procsl.ping.apt.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link AnnotationProcessingUtils} 单元测试。 */
class AnnotationProcessingUtilsTest {

    @Test
    void canonicalName_美元符转点_嵌套类型() {
        assertEquals("a.b.C.D", AnnotationProcessingUtils.canonicalName("a.b.C$D"));
        assertEquals("a.b.C.D", AnnotationProcessingUtils.canonicalName("a.b.C.D"));
        assertEquals("A", AnnotationProcessingUtils.canonicalName("A"));
    }

}
