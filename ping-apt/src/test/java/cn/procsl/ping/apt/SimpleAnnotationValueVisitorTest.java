package cn.procsl.ping.apt;

import org.junit.jupiter.api.Test;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link SimpleAnnotationValueVisitor} 单元测试。
 */
class SimpleAnnotationValueVisitorTest {

    @Test
    void 未设置回调返回null() {
        var v = new SimpleAnnotationValueVisitor<Object, Object>();
        assertNull(v.visitBoolean(true, null));
        assertNull(v.visitString("x", null));
        assertNull(v.visitInt(1, null));
        assertNull(v.visitLong(1L, null));
        assertNull(v.visitDouble(1.0, null));
        assertNull(v.visitFloat(1f, null));
        assertNull(v.visitByte((byte) 1, null));
        assertNull(v.visitChar('c', null));
        assertNull(v.visitShort((short) 1, null));
        assertNull(v.visitArray(List.of(), null));
        assertNull(v.visit(null, null));
        assertNull(v.visitUnknown(null, null));
    }

    @Test
    void ofVisitXxx分派到对应回调() {
        assertEquals("s", SimpleAnnotationValueVisitor.ofVisitString((e, p) -> e).visitString("s", null));
        assertEquals(42, SimpleAnnotationValueVisitor.<Integer, Object>ofVisitInt((e, p) -> e).visitInt(42, null));
        assertEquals(42L, SimpleAnnotationValueVisitor.<Long, Object>ofVisitLong((e, p) -> e).visitLong(42L, null));
        assertEquals(true, SimpleAnnotationValueVisitor.<Boolean, Object>ofVisitBoolean((e, p) -> e).visitBoolean(true, null));
        assertEquals((byte) 3, SimpleAnnotationValueVisitor.<Byte, Object>ofVisitByte((e, p) -> e).visitByte((byte) 3, null));
        assertEquals((short) 3, SimpleAnnotationValueVisitor.<Short, Object>ofVisitShort((e, p) -> e).visitShort((short) 3, null));
        assertEquals('x', SimpleAnnotationValueVisitor.<Character, Object>ofVisitChar((e, p) -> e).visitChar('x', null));
        assertEquals(1.5, SimpleAnnotationValueVisitor.<Double, Object>ofVisitDouble((e, p) -> e).visitDouble(1.5, null));
        assertEquals(1.5f, SimpleAnnotationValueVisitor.<Float, Object>ofVisitFloat((e, p) -> e).visitFloat(1.5f, null));
    }

    @Test
    void ofVisitArray返回整个列表_显式空数组也保留() {
        var visitor = SimpleAnnotationValueVisitor.<List<? extends javax.lang.model.element.AnnotationValue>, Object>ofVisitArray((e, p) -> e);
        assertEquals(0, visitor.visitArray(List.of(), null).size());
    }

    @Test
    void IN参数透传() {
        var visitor = SimpleAnnotationValueVisitor.<String, String>ofVisitString((e, p) -> e + ":" + p);
        assertEquals("value:ctx", visitor.visitString("value", "ctx"));
    }

    @Test
    void 不同kind只触发对应回调() {
        var visitor = new SimpleAnnotationValueVisitor<String, Object>();
        // ofVisitString 只设置 visitString; 其它 kind 仍返回 null
        var stringOnly = SimpleAnnotationValueVisitor.<String, Object>ofVisitString((e, p) -> e);
        assertNull(stringOnly.visitInt(1, null));
        assertNull(stringOnly.visitType((TypeMirror) null, null));
        assertNull(stringOnly.visitEnumConstant((VariableElement) null, null));
        assertNull(stringOnly.visitAnnotation((AnnotationMirror) null, null));
    }

}
