package cn.procsl.ping.boot.ai.channel;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.session.SessionRuntimeException;
import cn.procsl.ping.boot.setting.Settings;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.util.ReflectionUtils;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 入站分发核心：按 {@code method + path} 找到 {@link Mapping} 方法并反射调用。
 *
 * <p>path 支持 {@code {name}} 形式的路径参数，和 REST 路径保持一致。
 * 业务方法用 {@link PathVariable} 获取路径参数。输入是传输层解析好的
 * {@link Exchange}，输出统一通过 {@link Exchange#writer()} 写回。</p>
 */
@Slf4j
@Component
public class Dispatcher {

    private final ApplicationContext applicationContext;
    private final JsonMapper json;
    private final List<HandlerMethod> handlers = new CopyOnWriteArrayList<>();

    public Dispatcher(ApplicationContext applicationContext, JsonMapper json) {
        this.applicationContext = applicationContext;
        this.json = json;
    }

    @PostConstruct
    public void scanHandlers() {
        for (Object bean : applicationContext.getBeansOfType(Object.class).values()) {
            if (bean != this) {
                scanBean(bean);
            }
        }
        log.info("[CHANNEL] registered {} handler(s)", handlers.size());
    }

    private void scanBean(Object bean) {
        Class<?> targetClass = AopUtils.getTargetClass(bean);
        for (Method method : ReflectionUtils.getAllDeclaredMethods(targetClass)) {
            Mapping mapping = method.getAnnotation(Mapping.class);
            if (mapping != null) {
                register(bean, method, mapping);
            }
        }
    }

    private void register(Object bean, Method method, Mapping mapping) {
        if (!Modifier.isPublic(method.getModifiers())
            || !Modifier.isPublic(method.getDeclaringClass().getModifiers())) {
            throw new IllegalStateException("通道 handler 类与方法必须为 public: "
                + method.getDeclaringClass().getName() + "#" + method.getName());
        }
        String httpMethod = mapping.method().toUpperCase(Locale.ROOT);
        PathPattern pattern = PathPattern.parse(mapping.value());
        if (exists(httpMethod, pattern)) {
            throw new IllegalStateException(
                "重复的通道映射: " + httpMethod + " " + pattern.pattern());
        }
        handlers.add(new HandlerMethod(bean, httpMethod, method, pattern));
    }

    private boolean exists(String httpMethod, PathPattern pattern) {
        return handlers.stream().anyMatch(handler ->
            handler.httpMethod().equals(httpMethod)
                && handler.pattern().pattern().equals(pattern.pattern()));
    }

    /** 处理一个入站请求；普通返回值写一帧，{@link Flux} 写多帧。 */
    public void handle(Exchange exchange) {
        Requester previous = RequesterProxy.bind(exchange.requester());
        try {
            doHandle(exchange);
        } finally {
            RequesterProxy.restore(previous);
        }
    }

    private void doHandle(Exchange exchange) {
        Exchange.Parameters parameters = exchange.parameters();
        String requestId = parameters.requestId();
        String path = parameters.path();
        try {
            validate(parameters);
            String method = normalizedMethod(parameters.method());
            String pathOnly = pathOnly(path);
            Map<String, String> queryParameters = parseQuery(path);
            Match match = match(method, pathOnly);
            if (match == null) {
                exchange.writer().write(error(requestId, path, 404, "NOT_FOUND",
                    "没有匹配的通道: " + method + " " + pathOnly));
                return;
            }

            Exchange resolved = resolveExchange(exchange, match, method, pathOnly);
            Object result = invoke(match.handler(), resolved, queryParameters);
            writeResult(exchange, requestId, path, result);
        } catch (InvocationTargetException ex) {
            handleInvocationFailure(exchange, requestId, path, ex.getTargetException());
        } catch (Exception ex) {
            log.debug("[CHANNEL] request rejected: {}", ex.getMessage());
            exchange.writer().write(error(requestId, path, 400,
                "INVALID_ARGUMENT", message(ex)));
        }
    }

    private static void validate(Exchange.Parameters parameters) {
        requireText(parameters.requestId(), "request_id 不能为空");
        requirePath(parameters.path());
    }

    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requirePath(String path) {
        if (path == null || !path.startsWith("/")) {
            throw new IllegalArgumentException("path 必须以 / 开头");
        }
    }

    private static String normalizedMethod(String method) {
        if (method == null || method.isBlank()) {
            return "GET";
        }
        return method.toUpperCase(Locale.ROOT);
    }

    private static Exchange resolveExchange(Exchange exchange, Match match, String method,
                                            String pathOnly) {
        Exchange.Parameters parameters = exchange.parameters();
        Exchange.Parameters resolved = new Exchange.Parameters(
            parameters.connectionId(), parameters.requestId(), method, pathOnly,
            parameters.headers(), parameters.body(), match.variables());
        return new Exchange(resolved, exchange.writer(), exchange.requester());
    }

    private static String pathOnly(String path) {
        int queryIndex = path.indexOf('?');
        return queryIndex >= 0 ? path.substring(0, queryIndex) : path;
    }

    private static Map<String, String> parseQuery(String path) {
        int queryIndex = path.indexOf('?');
        if (queryIndex < 0 || queryIndex == path.length() - 1) {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String pair : path.substring(queryIndex + 1).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            values.putIfAbsent(URLDecoder.decode(key, StandardCharsets.UTF_8),
                URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return values;
    }

    private void writeResult(Exchange exchange, String requestId, String path, Object result) {
        if (!(result instanceof Flux<?> flux)) {
            exchange.writer().write(frame(requestId, path, 200, null, true, result));
            return;
        }
        Flux<?> stream = flux;
        Requester requester = exchange.requester();
        if (requester != null) {
            stream = flux.contextWrite(context ->
                context.put(RequesterProxy.CONTEXT_KEY, requester));
        }
        sendStream(exchange.writer(), requestId, path, stream);
    }

    private void handleInvocationFailure(Exchange exchange, String requestId,
                                          String path, Throwable cause) {
        if (cause instanceof ServiceException serviceError) {
            log.debug("[CHANNEL] service rejected: {}", serviceError.getMessage());
            exchange.writer().write(error(requestId, path, serviceError.getStatusCode(),
                serviceError.getCode(), message(cause)));
            return;
        }
        if (cause instanceof SessionRuntimeException sessionError) {
            int status = "SESSION_NOT_FOUND".equals(sessionError.code()) ? 404 : 400;
            exchange.writer().write(error(requestId, path, status, sessionError.code(), message(cause)));
            return;
        }
        if (cause instanceof Settings.SettingException settingError) {
            exchange.writer().write(error(requestId, path, settingError.getStatusCode(),
                settingError.getCode(), message(cause)));
            return;
        }
        if (cause instanceof IllegalArgumentException) {
            log.debug("[CHANNEL] invalid argument: {}", cause.getMessage());
            exchange.writer().write(error(requestId, path, 400,
                "INVALID_ARGUMENT", message(cause)));
            return;
        }
        int statusCode = cause instanceof Requester.RequestException requestError
            ? requestError.statusCode() : 500;
        log.warn("[CHANNEL] handler failed: {}", cause.getMessage(), cause);
        exchange.writer().write(error(requestId, path, statusCode,
            statusCode == 404 ? "NOT_FOUND" : "CHANNEL_ERROR", message(cause)));
    }

    private Match match(String method, String path) {
        for (HandlerMethod handler : handlers) {
            if (!handler.httpMethod().equals(method)) {
                continue;
            }
            Map<String, String> variables = handler.pattern().match(path);
            if (variables != null) {
                return new Match(handler, variables);
            }
        }
        return null;
    }

    private Object invoke(HandlerMethod handler, Exchange exchange,
                          Map<String, String> queryParameters)
        throws IllegalAccessException, InvocationTargetException {
        Method method = handler.method();
        Parameter[] declared = method.getParameters();
        Object[] args = new Object[declared.length];
        for (int index = 0; index < declared.length; index++) {
            args[index] = resolve(declared[index], exchange, queryParameters);
        }
        return method.invoke(handler.bean(), args);
    }

    private Object resolve(Parameter parameter, Exchange exchange,
                           Map<String, String> queryParameters) {
        QueryParam queryParam = parameter.getAnnotation(QueryParam.class);
        if (queryParam != null) {
            return resolveQuery(parameter, queryParam, queryParameters);
        }
        PathVariable pathVariable = parameter.getAnnotation(PathVariable.class);
        if (pathVariable != null) {
            return resolvePath(parameter, pathVariable, exchange);
        }
        return resolvePayload(parameter.getType(), exchange);
    }

    private Object resolveQuery(Parameter parameter, QueryParam queryParam,
                                Map<String, String> queryParameters) {
        String value = queryParameters.get(queryParam.value());
        if (value == null || value.isEmpty()) {
            value = queryParam.defaultValue();
        }
        if (value == null || value.isEmpty()) {
            Class<?> type = parameter.getType();
            if (type == int.class) return 0;
            if (type == long.class) return 0L;
            if (type == boolean.class) return false;
            return null;
        }
        if (parameter.getType() == String.class) {
            return value;
        }
        return json.convertValue(value, parameter.getType());
    }

    private Object resolvePath(Parameter parameter, PathVariable pathVariable,
                               Exchange exchange) {
        String value = exchange.parameters().pathVariables().get(pathVariable.value());
        if (value == null) {
            throw new IllegalArgumentException("缺少路径参数: " + pathVariable.value());
        }
        if (parameter.getType() == String.class) {
            return value;
        }
        return json.convertValue(value, parameter.getType());
    }

    private Object resolvePayload(Class<?> type, Exchange exchange) {
        if (type == Exchange.Parameters.class) {
            return exchange.parameters();
        }
        if (type == Requester.class) {
            return exchange.requester();
        }
        if (type == JsonNode.class) {
            return exchange.parameters().body();
        }
        return convertBody(type, exchange);
    }

    private Object convertBody(Class<?> type, Exchange exchange) {
        JsonNode body = exchange.parameters().body();
        if (body == null || body.isNull()) {
            return null;
        }
        return json.convertValue(body, type);
    }

    private void sendStream(Exchange.Writer writer, String requestId,
                            String path, Flux<?> flux) {
        try {
            for (Object item : flux.toIterable()) {
                writer.write(streamFrame(requestId, path, item));
            }
            writer.write(frame(requestId, path, 200, "complete", true, null));
        } catch (RuntimeException ex) {
            writer.write(streamErrorFrame(requestId, path, ex));
        }
    }

    private Map<String, Object> streamFrame(String requestId, String path, Object item) {
        if (item instanceof ServerSentEvent<?> sse) {
            String event = sse.event();
            String eventType = event == null || event.isBlank() ? "message" : event;
            return frame(requestId, path, 206, eventType, false, sse.data());
        }
        return frame(requestId, path, 206, "message", false, item);
    }

    private Map<String, Object> streamErrorFrame(String requestId, String path,
                                                 RuntimeException error) {
        int statusCode = 500;
        String code = "CHANNEL_STREAM_ERROR";
        if (error instanceof ServiceException serviceError) {
            statusCode = serviceError.getStatusCode();
            code = serviceError.getCode();
        }
        return frame(requestId, path, statusCode, "error", true,
            errorBody(code, message(error)));
    }

    private Map<String, Object> error(String requestId, String path,
                                      int statusCode, String code, String message) {
        return frame(requestId == null ? "unknown" : requestId,
            path == null ? "" : path, statusCode, null, true,
            errorBody(code, message == null ? "unknown" : message));
    }

    private static Map<String, Object> errorBody(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", code);
        body.put("error_message", message == null ? "unknown" : message);
        return body;
    }

    private Map<String, Object> frame(String requestId, String path,
                                      int statusCode, String eventType,
                                      boolean finalFrame, Object body) {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("status_code", statusCode);
        headers.put("content_type", "application/json");
        if (eventType != null) {
            headers.put("event_type", eventType);
        }
        headers.put("is_final", finalFrame);

        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("frame_type", "response");
        frame.put("response_id", requestId);
        frame.put("path", path);
        frame.put("headers", headers);
        frame.put("body", body);
        return frame;
    }

    private static String message(Throwable error) {
        return error.getMessage() == null
            ? error.getClass().getSimpleName() : error.getMessage();
    }

    private record HandlerMethod(
        Object bean,
        String httpMethod,
        Method method,
        PathPattern pattern
    ) {
    }

    private record Match(HandlerMethod handler, Map<String, String> variables) {
    }

    /** 简单路径模板：/v1/ai/sessions/{session_id}/messages。 */
    private record PathPattern(String pattern, List<String> segments) {

        static PathPattern parse(String value) {
            if (value == null || !value.startsWith("/")) {
                throw new IllegalArgumentException("通道 path 必须以 / 开头: " + value);
            }
            String trimmed = value.substring(1);
            List<String> segments = trimmed.isEmpty()
                ? List.of() : List.of(trimmed.split("/", -1));
            return new PathPattern(value, segments);
        }

        Map<String, String> match(String path) {
            String[] parts = parts(path);
            if (parts.length != segments.size()) {
                return null;
            }

            Map<String, String> variables = new LinkedHashMap<>();
            for (int index = 0; index < parts.length; index++) {
                if (!matchSegment(index, parts[index], variables)) {
                    return null;
                }
            }
            return variables;
        }

        private static String[] parts(String path) {
            String trimmed = path.startsWith("/") ? path.substring(1) : path;
            return trimmed.isEmpty() ? new String[0] : trimmed.split("/", -1);
        }

        private boolean matchSegment(int index, String value,
                                     Map<String, String> variables) {
            String expected = segments.get(index);
            if (!expected.startsWith("{") || !expected.endsWith("}")) {
                return expected.equals(value);
            }
            String name = expected.substring(1, expected.length() - 1);
            if (name.isBlank()) {
                return false;
            }
            variables.put(name, URLDecoder.decode(value, StandardCharsets.UTF_8));
            return true;
        }
    }
}
