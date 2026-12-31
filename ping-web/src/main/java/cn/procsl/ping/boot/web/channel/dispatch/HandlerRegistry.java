package cn.procsl.ping.boot.web.channel.dispatch;

import cn.procsl.ping.boot.web.channel.annotation.Mapping;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.http.server.PathContainer;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Slf4j
final class HandlerRegistry {

    private static final PathPatternParser PATH_PARSER = new PathPatternParser();

    private volatile Map<String, List<HandlerMethod>> handlers = Map.of();

    void scan(ApplicationContext applicationContext) {
        Map<String, List<HandlerMethod>> discovered = new HashMap<>();
        for (Object bean : applicationContext.getBeansOfType(Object.class).values()) {
            scanBean(discovered, bean);
        }
        discovered.replaceAll((method, methods) -> List.copyOf(methods));
        this.handlers = Map.copyOf(discovered);
        int total = this.handlers.values().stream().mapToInt(List::size).sum();
        log.info("[CHANNEL] registered {} handler(s)", total);
    }

    private void scanBean(Map<String, List<HandlerMethod>> discovered, Object bean) {
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        for (Method method : ReflectionUtils.getAllDeclaredMethods(targetClass)) {
            Mapping mapping = method.getAnnotation(Mapping.class);
            if (mapping != null) {
                register(discovered, bean, method, mapping);
            }
        }
    }

    private void register(Map<String, List<HandlerMethod>> discovered,
                          Object bean, Method method, Mapping mapping) {
        if (!Modifier.isPublic(method.getModifiers())
            || !Modifier.isPublic(method.getDeclaringClass().getModifiers())) {
            throw new IllegalStateException("通道 handler 类与方法必须为 public: "
                + method.getDeclaringClass().getName() + "#" + method.getName());
        }
        String httpMethod = mapping.method().toUpperCase(Locale.ROOT);
        String value = mapping.value();
        if (value == null || !value.startsWith("/")) {
            throw new IllegalArgumentException("通道 path 必须以 / 开头: " + value);
        }
        PathPattern pattern = PATH_PARSER.parse(value);
        List<HandlerMethod> methods = discovered.computeIfAbsent(httpMethod, key -> new ArrayList<>());
        if (exists(methods, pattern)) {
            throw new IllegalStateException(
                "重复的通道映射: " + httpMethod + " " + pattern.getPatternString());
        }
        methods.add(new HandlerMethod(bean, httpMethod, method, pattern));
    }

    private boolean exists(List<HandlerMethod> methods, PathPattern pattern) {
        return methods.stream().anyMatch(handler ->
            handler.pattern().getPatternString().equals(pattern.getPatternString()));
    }

    Match match(String method, String path) {
        List<HandlerMethod> candidates = handlers.get(method);
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        PathContainer container = PathContainer.parsePath(path);
        for (HandlerMethod handler : candidates) {
            PathPattern.PathMatchInfo info = handler.pattern().matchAndExtract(container);
            if (info != null) {
                Map<String, String> variables = info.getUriVariables();
                return new Match(handler.bean(), handler.method(), variables);
            }
        }
        return null;
    }

    record Match(Object bean, Method method, Map<String, String> pathVariables) {
    }

    private record HandlerMethod(
        Object bean,
        String httpMethod,
        Method method,
        PathPattern pattern
    ) {
    }
}
