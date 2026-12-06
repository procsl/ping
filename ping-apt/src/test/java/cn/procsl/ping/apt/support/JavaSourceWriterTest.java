package cn.procsl.ping.apt.support;

import com.squareup.javapoet.TypeSpec;
import org.junit.jupiter.api.Test;

import javax.annotation.processing.Filer;
import javax.annotation.processing.FilerException;
import javax.annotation.processing.Messager;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.tools.Diagnostic;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link JavaSourceWriter} 单元测试。 */
class JavaSourceWriterTest {

    @Test
    void writer_成功时NOTE_失败时ERROR不静默吞掉() {
        // 成功路径
        RecordingMessager messager = new RecordingMessager();
        JavaSourceWriter.write(messager, new Filer() {
            @Override
            public JavaFileObject createSourceFile(CharSequence name, Element... originatingElements) throws IOException {
                return new NullJavaFileObject(name.toString());
            }

            @Override
            public JavaFileObject createClassFile(CharSequence name, Element... originatingElements) {
                throw new UnsupportedOperationException();
            }

            @Override
            public javax.tools.FileObject createResource(JavaFileManager.Location location, CharSequence pkg, CharSequence relativeName, Element... originatingElements) {
                throw new UnsupportedOperationException();
            }

            @Override
            public javax.tools.FileObject getResource(JavaFileManager.Location location, CharSequence pkg, CharSequence relativeName) {
                throw new UnsupportedOperationException();
            }
        }, "com.example", TypeSpec.interfaceBuilder("Foo").build());

        assertTrue(messager.kinds.contains(Diagnostic.Kind.NOTE), () -> messager.kinds.toString());
        assertTrue(messager.messages.stream().anyMatch(m -> m.contains("com.example.Foo")), () -> messager.messages.toString());

        // 失败路径: Filer 抛异常 -> ERROR
        RecordingMessager failing = new RecordingMessager();
        JavaSourceWriter.write(failing, new Filer() {
            @Override
            public JavaFileObject createSourceFile(CharSequence name, Element... originatingElements) throws IOException {
                throw new FilerException("duplicate");
            }

            @Override
            public JavaFileObject createClassFile(CharSequence name, Element... originatingElements) {
                throw new UnsupportedOperationException();
            }

            @Override
            public javax.tools.FileObject createResource(JavaFileManager.Location location, CharSequence pkg, CharSequence relativeName, Element... originatingElements) {
                throw new UnsupportedOperationException();
            }

            @Override
            public javax.tools.FileObject getResource(JavaFileManager.Location location, CharSequence pkg, CharSequence relativeName) {
                throw new UnsupportedOperationException();
            }
        }, "com.example", TypeSpec.interfaceBuilder("Foo").build());

        assertTrue(failing.kinds.contains(Diagnostic.Kind.ERROR), () -> "写入失败应输出 ERROR: " + failing.kinds);
    }

    // ---- stubs ----

    static final class RecordingMessager implements Messager {
        final List<Diagnostic.Kind> kinds = new ArrayList<>();
        final List<String> messages = new ArrayList<>();

        @Override
        public void printMessage(Diagnostic.Kind kind, CharSequence msg) {
            kinds.add(kind);
            messages.add(String.valueOf(msg));
        }

        @Override
        public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e) {
            printMessage(kind, msg);
        }

        @Override
        public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e, AnnotationMirror a) {
            printMessage(kind, msg);
        }

        @Override
        public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e, AnnotationMirror a, AnnotationValue v) {
            printMessage(kind, msg);
        }
    }

    static final class NullJavaFileObject extends javax.tools.SimpleJavaFileObject {
        NullJavaFileObject(String name) {
            super(java.net.URI.create("mem:///" + name.replace('.', '/') + ".java"), Kind.SOURCE);
        }

        @Override
        public Writer openWriter() {
            return Writer.nullWriter();
        }
    }

}
