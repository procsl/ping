package cn.procsl.ping.apt;

import com.squareup.javapoet.JavaFile;
import com.squareup.javapoet.TypeSpec;

import javax.annotation.processing.Filer;
import javax.annotation.processing.Messager;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Name;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.util.Elements;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static javax.tools.Diagnostic.Kind.ERROR;
import static javax.tools.Diagnostic.Kind.NOTE;

/**
 * 注解处理工具集。
 * <p>
 * 约定: 这里的“类名”一律使用 javax.lang.model 的规范名(canonical name, 嵌套类型用 {@code .} 分隔),
 * 同时兼容传入二进制名({@code $} 分隔); 不再使用 {@link Class#forName(String)},
 * 类存在性检查走 {@link Elements#getTypeElement(CharSequence)}(即被编译代码的 classpath, 而非处理器自身的 classpath)。
 */
public final class AptUtils {

    private AptUtils() {
    }

    /**
     * 检查给定类是否存在于**被编译代码**的 classpath 上。
     * <p>
     * 替代 {@code Class.forName}: 注解处理器运行在独立的 processor classpath 上,
     * {@code Class.forName} 检查的是处理器自己的 classloader, 无法判断目标代码是否真的能看到该类。
     */
    public static boolean isAvailable(Elements elements, String clazz) {
        if (elements == null || clazz == null || clazz.isEmpty()) {
            return false;
        }
        return elements.getTypeElement(canonicalName(clazz)) != null;
    }

    /**
     * 规范化类名: 二进制名({@code $})转为规范名({@code .})。
     */
    public static String canonicalName(String name) {
        return name == null ? null : name.replace('$', '.');
    }

    /**
     * 在给定的注解镜像集合中查找指定类型的注解(仅匹配直接标注的注解, 不递归)。
     *
     * @return 匹配的第一个 {@link AnnotationMirror}; 找不到返回 {@code null}
     */
    public static AnnotationMirror findAnnotation(Elements utils, Collection<? extends AnnotationMirror> mirrors, String typeName) {
        if (mirrors == null || mirrors.isEmpty() || typeName == null || typeName.isEmpty()) {
            return null;
        }
        String canonical = canonicalName(typeName);
        for (AnnotationMirror mirror : mirrors) {
            if (mirror == null) {
                continue;
            }
            if (annotationTypeName(mirror).equals(canonical)) {
                return mirror;
            }
        }
        return null;
    }

    /**
     * 在给定的注解镜像集合中查找指定类型的**所有**注解(仅匹配直接标注的注解)。
     */
    public static List<AnnotationMirror> findAnnotations(Elements utils, Collection<? extends AnnotationMirror> mirrors, String typeName) {
        List<AnnotationMirror> result = new ArrayList<>();
        if (mirrors == null || mirrors.isEmpty() || typeName == null || typeName.isEmpty()) {
            return result;
        }
        String canonical = canonicalName(typeName);
        for (AnnotationMirror mirror : mirrors) {
            if (mirror == null) {
                continue;
            }
            if (annotationTypeName(mirror).equals(canonical)) {
                result.add(mirror);
            }
        }
        return result;
    }

    /**
     * 返回注解类型的规范名; 类型元素缺失时返回空串。
     */
    public static String annotationTypeName(AnnotationMirror mirror) {
        DeclaredType type = mirror.getAnnotationType();
        if (type == null) {
            return "";
        }
        Element element = type.asElement();
        if (element instanceof TypeElement typeElement) {
            return typeElement.getQualifiedName().toString();
        }
        // 类型解析失败(缺失依赖)时退化为原始字符串
        return canonicalName(type.toString());
    }

    /**
     * 获取注解的成员值; 显式设置的值优先, 未设置时返回注解声明的默认值。
     * <p>
     * 注意: 显式设置的空字符串/空数组**不会**回落到默认值
     * (修复原实现中 {@code repositories = {}} 被当成“未设置”而套用默认值的问题)。
     *
     * @param repo 注解镜像; 为 {@code null} 时返回 {@code null}
     */
    public static AnnotationValue findAnnotationValueOrDefaultValue(Elements utils, AnnotationMirror repo, String name) {
        if (repo == null || name == null || utils == null) {
            return null;
        }
        Name named = utils.getName(name);
        Map<? extends ExecutableElement, ? extends AnnotationValue> values;
        try {
            // JDK 规范: 返回显式值 + 注解声明的默认值
            values = utils.getElementValuesWithDefaults(repo);
        } catch (RuntimeException e) {
            values = repo.getElementValues();
        }
        for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry : values.entrySet()) {
            ExecutableElement key = entry.getKey();
            if (key == null || !key.getSimpleName().equals(named)) {
                continue;
            }
            return entry.getValue();
        }
        // 兜底: 部分实现可能不返回默认值, 从注解类型上读取
        Element annotationElement = repo.getAnnotationType().asElement();
        if (annotationElement instanceof TypeElement typeElement) {
            for (Element enclosed : typeElement.getEnclosedElements()) {
                if (enclosed instanceof ExecutableElement executable
                    && executable.getSimpleName().equals(named)) {
                    return executable.getDefaultValue();
                }
            }
        }
        return null;
    }

    /**
     * 把生成的接口写入 {@link Filer}。
     * <p>
     * 写入失败(重复生成、IO 错误等)时输出 **ERROR** 级诊断, 不再静默吞掉,
     * 避免生成失败被误认为“构建成功”。
     */
    public static void writer(Messager messager, Filer filer, String packageName, TypeSpec typeSpec) {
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
