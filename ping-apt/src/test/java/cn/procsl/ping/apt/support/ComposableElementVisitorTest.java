package cn.procsl.ping.apt.support;

import org.junit.jupiter.api.Test;

import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.Name;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link ComposableElementVisitor} 单元测试。
 */
class ComposableElementVisitorTest {

    @Test
    void 未设置回调返回null() {
        var v = new ComposableElementVisitor<Object, Object>();
        assertNull(v.visitPackage(null, null));
        assertNull(v.visitType(null, null));
        assertNull(v.visitVariable(null, null));
        assertNull(v.visitExecutable(null, null));
        assertNull(v.visitTypeParameter(null, null));
        assertNull(v.visitModule(null, null));
        assertNull(v.visitRecordComponent(null, null));
        assertNull(v.visitUnknown(null, null));
        assertNull(v.visit(null, null));
    }

    @Test
    void ofVisitType分派TypeElement() {
        var visitor = ComposableElementVisitor.<String, Object>ofVisitType((e, p) -> "T");
        // 直接调用 visitType
        assertEquals("T", visitor.visitType(null, null));
        // 其它 kind 不触发
        assertNull(visitor.visitVariable(null, null));
        assertNull(visitor.visitPackage(null, null));
    }

    @Test
    void ofVisitUnknown兜底() {
        var visitor = ComposableElementVisitor.<String, Object>ofVisitUnknown((e, p) -> "U");
        assertEquals("U", visitor.visitUnknown(null, null));
    }

    @Test
    void ofVisitModule与RecordComponent() {
        assertEquals("M", ComposableElementVisitor.<String, Object>ofVisitModule((e, p) -> "M").visitModule(null, null));
        assertEquals("R", ComposableElementVisitor.<String, Object>ofVisitRecordComponent((e, p) -> "R").visitRecordComponent(null, null));
    }

    @Test
    void ofVisit通用回调() {
        assertEquals("X", ComposableElementVisitor.<String, Object>ofVisit((e, p) -> "X").visit(null, null));
    }

    // 构造最小 TypeElement stub 验证 visitType 透传(无需真实编译环境)
    @Test
    void 透传元素实例() {
        TypeElement fake = new MinimalTypeElement("com.example.Foo");
        var visitor = ComposableElementVisitor.<String, Object>ofVisitType((e, p) -> e.getQualifiedName().toString());
        assertEquals("com.example.Foo", visitor.visitType(fake, null));
    }

    static final class MinimalTypeElement implements TypeElement {
        private final String qn;
        MinimalTypeElement(String qn) { this.qn = qn; }
        @Override public Name getQualifiedName() { return new SimpleName(qn); }
        @Override public Name getSimpleName() { return new SimpleName(qn.substring(qn.lastIndexOf('.') + 1)); }
        @Override public ElementKind getKind() { return ElementKind.CLASS; }
        @Override public Set<Modifier> getModifiers() { return Set.of(); }
        @Override public List<? extends Element> getEnclosedElements() { return List.of(); }
        @Override public javax.lang.model.type.TypeMirror asType() { throw new UnsupportedOperationException(); }
        @Override public Element getEnclosingElement() { return null; }
        @Override public javax.lang.model.type.TypeMirror getSuperclass() { throw new UnsupportedOperationException(); }
        @Override public List<? extends javax.lang.model.type.TypeMirror> getInterfaces() { return List.of(); }
        @Override public List<? extends TypeParameterElement> getTypeParameters() { return List.of(); }
        @Override public List<? extends javax.lang.model.element.AnnotationMirror> getAnnotationMirrors() { return List.of(); }
        @Override public <A extends Annotation> A getAnnotation(Class<A> annotationType) { return null; }
        @Override public <A extends Annotation> A[] getAnnotationsByType(Class<A> annotationType) { return null; }
        @Override public <R, P> R accept(javax.lang.model.element.ElementVisitor<R, P> v, P p) { return v.visitType(this, p); }
        @Override public javax.lang.model.element.NestingKind getNestingKind() { return javax.lang.model.element.NestingKind.TOP_LEVEL; }
    }

    static final class SimpleName implements Name {
        private final String value;
        SimpleName(String value) { this.value = value; }
        @Override public boolean contentEquals(CharSequence cs) { return value.contentEquals(cs); }
        @Override public int length() { return value.length(); }
        @Override public char charAt(int index) { return value.charAt(index); }
        @Override public CharSequence subSequence(int start, int end) { return value.subSequence(start, end); }
        @Override public String toString() { return value; }
    }
}
