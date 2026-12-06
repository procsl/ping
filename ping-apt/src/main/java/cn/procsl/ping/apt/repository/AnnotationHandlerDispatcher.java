package cn.procsl.ping.apt.repository;

import cn.procsl.ping.apt.support.AnnotationProcessingUtils;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import java.util.*;

/**
 * 处理器分发器: 按注解规范名把 {@link AnnotatedElementHandler} 分发给注册的处理器。
 * <p>
 * 同一个注解可注册多个处理器(全部执行); 找不到匹配的处理器时输出 WARNING。
 */
public final class AnnotationHandlerDispatcher implements AnnotatedElementHandler {

    private final HashMap<String, List<AnnotatedElementHandler>> handlers = new HashMap<>();

    private final List<AnnotatedElementHandler> fallback = Collections.singletonList(new UnhandledAnnotationHandler());

    @Override
    public void handle(ProcessingEnvironment processingEnv, RoundEnvironment roundEnv,
                      TypeElement annotation, Element target) {

        // annotation 为 null 时不 NPE, 走兜底处理器
        String key = (annotation != null) ? AnnotationProcessingUtils.canonicalName(annotation.getQualifiedName().toString()) : "";
        var handler = handlers.getOrDefault(key, fallback);

        for (var handlerImpl : handler) {
            handlerImpl.handle(processingEnv, roundEnv, annotation, target);
        }
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        HashSet<String> set = new HashSet<>();
        this.handlers.forEach((k, v) -> {
            for (var handlerImpl : v) {
                Set<String> types = handlerImpl.getSupportedAnnotationTypes();
                if (types != null) {
                    for (String type : types) {
                        if (type != null && !type.isEmpty()) {
                            set.add(AnnotationProcessingUtils.canonicalName(type));
                        }
                    }
                }
            }
        });
        return Collections.unmodifiableSet(set);
    }

    public void register(AnnotatedElementHandler handler) {
        if (handler == null) {
            return;
        }
        Set<String> types = handler.getSupportedAnnotationTypes();
        if (types == null || types.isEmpty()) {
            return;
        }
        for (String type : types) {
            // 跳过非法条目, 不能因为单个空 key 就放弃后续注册(修复原 `return` 中断循环的 bug)
            if (type == null || type.isEmpty()) {
                continue;
            }
            this.handlers.computeIfAbsent(AnnotationProcessingUtils.canonicalName(type), k -> new ArrayList<>()).add(handler);
        }
    }

    static class UnhandledAnnotationHandler implements AnnotatedElementHandler {

        @Override
        public void handle(ProcessingEnvironment processingEnv, RoundEnvironment roundEnv,
                          TypeElement annotation, Element target) {
            if (processingEnv != null) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "找不到处理器", annotation);
            }
        }

    }

}
