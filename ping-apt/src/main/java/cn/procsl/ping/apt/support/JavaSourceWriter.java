package cn.procsl.ping.apt.support;

import com.squareup.javapoet.JavaFile;
import com.squareup.javapoet.TypeSpec;

import javax.annotation.processing.Filer;
import javax.annotation.processing.Messager;
import java.io.IOException;

import static javax.tools.Diagnostic.Kind.ERROR;
import static javax.tools.Diagnostic.Kind.NOTE;

/**
 * 生成的 Java 源码写出器(无状态)。
 * <p>
 * 写入失败(重复生成、IO 错误等)时输出 **ERROR** 级诊断, 不再静默吞掉,
 * 避免生成失败被误认为“构建成功”。
 */
public final class JavaSourceWriter {

    private JavaSourceWriter() {
    }

    /** 把生成的类型写入 {@link Filer}。 */
    public static void write(Messager messager, Filer filer, String packageName, TypeSpec typeSpec) {
        JavaFile file = JavaFile.builder(packageName, typeSpec).build();
        String qualifiedName = packageName.isEmpty() ? typeSpec.name : packageName + "." + typeSpec.name;
        messager.printMessage(NOTE, "Write java file to: " + qualifiedName);
        try {
            file.writeTo(filer);
        } catch (IOException | RuntimeException e) {
            messager.printMessage(ERROR,
                "Write java file error: [" + qualifiedName + "] " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

}
