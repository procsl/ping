package cn.procsl.ping.apt.repository;

import org.junit.jupiter.api.Test;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.Name;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.type.TypeMirror;
import java.lang.annotation.Annotation;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AnnotationHandlerDispatcher} 单元测试。
 */
class AnnotationHandlerDispatcherTest {

    @Test
    void 同一注解注册多个构建器_全部执行() {
        AnnotationHandlerDispatcher dispatcher = new AnnotationHandlerDispatcher();
        Recording rec1 = new Recording(Set.of("a.B"));
        Recording rec2 = new Recording(Set.of("a.B"));
        dispatcher.register(rec1);
        dispatcher.register(rec2);

        dispatcher.handle(null, null, fakeAnnotation("a.B"), null);

        assertEquals(1, rec1.calls);
        assertEquals(1, rec2.calls);
    }

    @Test
    void 单个非法key不阻断其余注册_修复return中断循环() {
        AnnotationHandlerDispatcher dispatcher = new AnnotationHandlerDispatcher();
        Set<String> types = new LinkedHashSet<>();
        types.add("");       // 非法
        types.add(null);     // 非法
        types.add("a.Real"); // 合法
        Recording rec = new Recording(types);
        dispatcher.register(rec);

        assertTrue(dispatcher.getSupportedAnnotationTypes().contains("a.Real"),
            () -> "非法 key 不应阻断合法注册: " + dispatcher.getSupportedAnnotationTypes());

        // annotation=null -> key 空串 -> 走兜底处理器, 不 NPE, 不调用 rec
        dispatcher.handle(null, null, null, null);
        assertEquals(0, rec.calls, "以 null annotation 触发只会走 default, 不应调用 rec");
    }

    @Test
    void 空supported与null_builder安全() {
        AnnotationHandlerDispatcher dispatcher = new AnnotationHandlerDispatcher();
        dispatcher.register(null);
        dispatcher.register(new Recording(Set.of()));
        assertTrue(dispatcher.getSupportedAnnotationTypes().isEmpty());
        dispatcher.handle(null, null, null, null); // 不抛
    }

    @Test
    void getSupportedAnnotationTypes汇总所有构建器() {
        AnnotationHandlerDispatcher dispatcher = new AnnotationHandlerDispatcher();
        dispatcher.register(new Recording(Set.of("a.X")));
        dispatcher.register(new Recording(Set.of("a.Y", "a.Z")));
        assertEquals(Set.of("a.X", "a.Y", "a.Z"), dispatcher.getSupportedAnnotationTypes());
    }

    // ---- stubs ----

    static TypeElement fakeAnnotation(String qualifiedName) {
        return new FakeTypeElement(qualifiedName);
    }

    static final class Recording implements AnnotatedElementHandler {
        private final Set<String> types;
        int calls = 0;

        Recording(Set<String> types) {
            this.types = types;
        }

        @Override
        public void handle(ProcessingEnvironment processingEnv, RoundEnvironment roundEnv, TypeElement annotation, Element target) {
            calls++;
        }

        @Override
        public Set<String> getSupportedAnnotationTypes() {
            return types;
        }
    }

    static final class FakeTypeElement implements TypeElement {
        private final String qn;

        FakeTypeElement(String qn) {
            this.qn = qn;
        }

        @Override public Name getQualifiedName() { return name(qn); }
        @Override public Name getSimpleName() { return name(qn.substring(qn.lastIndexOf('.') + 1)); }
        @Override public ElementKind getKind() { return ElementKind.ANNOTATION_TYPE; }
        @Override public Set<Modifier> getModifiers() { return Set.of(); }
        @Override public List<? extends Element> getEnclosedElements() { return List.of(); }
        @Override public TypeMirror asType() { throw new UnsupportedOperationException(); }
        @Override public Element getEnclosingElement() { return null; }
        @Override public TypeMirror getSuperclass() { throw new UnsupportedOperationException(); }
        @Override public List<? extends TypeMirror> getInterfaces() { return List.of(); }
        @Override public List<? extends TypeParameterElement> getTypeParameters() { return List.of(); }
        @Override public List<? extends AnnotationMirror> getAnnotationMirrors() { return List.of(); }
        @Override public <A extends Annotation> A getAnnotation(Class<A> annotationType) { return null; }
        @Override public <A extends Annotation> A[] getAnnotationsByType(Class<A> annotationType) { return null; }
        @Override public <R, P> R accept(javax.lang.model.element.ElementVisitor<R, P> v, P p) { return v.visitType(this, p); }
        @Override public NestingKind getNestingKind() { return NestingKind.TOP_LEVEL; }

        private static Name name(String value) {
            return new Name() {
                @Override public boolean contentEquals(CharSequence cs) { return value.contentEquals(cs); }
                @Override public int length() { return value.length(); }
                @Override public char charAt(int index) { return value.charAt(index); }
                @Override public CharSequence subSequence(int start, int end) { return value.subSequence(start, end); }
                @Override public String toString() { return value; }
            };
        }
    }

    @SuppressWarnings("unused")
    private static final ExecutableElement UNUSED = null;
}
