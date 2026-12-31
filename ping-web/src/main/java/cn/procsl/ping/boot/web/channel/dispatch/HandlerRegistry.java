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
        discovered.replaceAll((method, methods) -> {
            methods.sort((left, right) -> left.pattern().compareTo(right.pattern()));
            return List.copyOf(methods);
        });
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
        String canonical = canonicalize(value);
        List<HandlerMethod> methods = discovered.computeIfAbsent(httpMethod, key -> new ArrayList<>());
        if (exists(methods, canonical)) {
            throw new IllegalStateException(
                "重复的通道映射: " + httpMethod + " " + pattern.getPatternString());
        }
        methods.add(new HandlerMethod(bean, httpMethod, method, pattern, canonical));
    }

    private boolean exists(List<HandlerMethod> methods, String canonical) {
        return methods.stream().anyMatch(handler -> handler.canonical().equals(canonical));
    }

    private static String canonicalize(String pattern) {
        StringBuilder canonical = new StringBuilder(pattern.length());
        int index = 0;
        while (index < pattern.length()) {
            char current = pattern.charAt(index);
            if (current != '{') {
                canonical.append(current);
                index++;
                continue;
            }
            int end = matchingBrace(pattern, index);
            if (end < 0) {
                canonical.append(pattern.substring(index));
                break;
            }
            String content = pattern.substring(index + 1, end);
            int colon = topLevelColon(content);
            canonical.append('{');
            if (colon >= 0) {
                canonical.append(':').append(content.substring(colon + 1));
            }
            canonical.append('}');
            index = end + 1;
        }
        return canonical.toString();
    }

    private static int matchingBrace(String pattern, int start) {
        int depth = 0;
        boolean escaped = false;
        for (int index = start; index < pattern.length(); index++) {
            char current = pattern.charAt(index);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (current == '\\') {
                escaped = true;
                continue;
            }
            if (current == '{') {
                depth++;
            } else if (current == '}') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return -1;
    }

    private static int topLevelColon(String content) {
        int depth = 0;
        boolean escaped = false;
        for (int index = 0; index < content.length(); index++) {
            char current = content.charAt(index);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (current == '\\') {
                escaped = true;
                continue;
            }
            if (current == '{') {
                depth++;
            } else if (current == '}') {
                depth--;
            } else if (current == ':' && depth == 0) {
                return index;
            }
        }
        return -1;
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
        PathPattern pattern,
        String canonical
    ) {
    }
}
