package cn.procsl.ping.apt.repository;

import cn.procsl.ping.apt.AptUtils;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import java.util.*;

/**
 * 组合处理器: 按注解规范名把 {@link TargetElementProcessor} 分发给对应的构建器。
 * <p>
 * 同一个注解可注册多个构建器(全部执行); 找不到匹配的构建器时输出 WARNING。
 */
final class ComposeProcessor implements TargetElementProcessor {

    private final HashMap<String, List<TargetElementProcessor>> builders = new HashMap<>();

    private final List<TargetElementProcessor> processors = Collections.singletonList(new DefaultProcessor());

    @Override
    public void build(ProcessingEnvironment processingEnv, RoundEnvironment roundEnv,
                      TypeElement annotation, Element target) {

        // annotation 为 null 时不 NPE, 走 DefaultProcessor
        String key = (annotation != null) ? AptUtils.canonicalName(annotation.getQualifiedName().toString()) : "";
        var processor = builders.getOrDefault(key, processors);

        for (var builder : processor) {
            builder.build(processingEnv, roundEnv, annotation, target);
        }
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        HashSet<String> set = new HashSet<>();
        this.builders.forEach((k, v) -> {
            for (var builder : v) {
                Set<String> types = builder.getSupportedAnnotationTypes();
                if (types != null) {
                    for (String type : types) {
                        if (type != null && !type.isEmpty()) {
                            set.add(AptUtils.canonicalName(type));
                        }
                    }
                }
            }
        });
        return Collections.unmodifiableSet(set);
    }

    public void addBuilder(TargetElementProcessor builder) {
        if (builder == null) {
            return;
        }
        Set<String> types = builder.getSupportedAnnotationTypes();
        if (types == null || types.isEmpty()) {
            return;
        }
        for (String type : types) {
            // 跳过非法条目, 不能因为单个空 key 就放弃后续注册(修复原 `return` 中断循环的 bug)
            if (type == null || type.isEmpty()) {
                continue;
            }
            this.builders.computeIfAbsent(AptUtils.canonicalName(type), k -> new ArrayList<>()).add(builder);
        }
    }

    static class DefaultProcessor implements TargetElementProcessor {

        @Override
        public void build(ProcessingEnvironment processingEnv, RoundEnvironment roundEnv,
                          TypeElement annotation, Element target) {
            if (processingEnv != null) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "找不到处理器", annotation);
            }
        }

    }

}
