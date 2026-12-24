package cn.procsl.ping.boot.ai.channel;

import cn.procsl.ping.boot.ai.core.ServiceException;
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
            if (bean == this) {
                continue;
            }
            Class<?> targetClass = AopUtils.getTargetClass(bean);
            for (Method method : ReflectionUtils.getAllDeclaredMethods(targetClass)) {
                Mapping mapping = method.getAnnotation(Mapping.class);
                if (mapping == null) {
                    continue;
                }
                String httpMethod = mapping.method().toUpperCase(Locale.ROOT);
                PathPattern pattern = PathPattern.parse(mapping.value());
                boolean duplicate = handlers.stream().anyMatch(handler ->
                    handler.httpMethod().equals(httpMethod)
                        && handler.pattern().pattern().equals(pattern.pattern()));
                if (duplicate) {
                    throw new IllegalStateException(
                        "重复的通道映射: " + httpMethod + " " + pattern.pattern());
                }
                handlers.add(new HandlerMethod(bean, httpMethod, method, pattern));
            }
        }
        log.info("[CHANNEL] registered {} handler(s)", handlers.size());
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
            if (requestId == null || requestId.isBlank()) {
                throw new IllegalArgumentException("request_id 不能为空");
            }
            if (path == null || !path.startsWith("/")) {
                throw new IllegalArgumentException("path 必须以 / 开头");
            }

            String method = parameters.method();
            if (method == null || method.isBlank()) {
                method = "GET";
            }
            method = method.toUpperCase(Locale.ROOT);

            Match match = match(method, path);
            if (match == null) {
                exchange.writer().write(error(requestId, path, 404, "NOT_FOUND",
                    "没有匹配的通道: " + method + " " + path));
                return;
            }

            Exchange resolved = new Exchange(
                new Exchange.Parameters(
                    parameters.sessionId(), requestId, method, path,
                    parameters.headers(), parameters.body(), match.variables()),
                exchange.writer(), exchange.requester());

            Object result = invoke(match.handler(), resolved);
            if (result instanceof Flux<?> flux) {
                Flux<?> stream = flux;
                if (exchange.requester() != null) {
                    stream = flux.contextWrite(context ->
                        context.put(RequesterProxy.CONTEXT_KEY, exchange.requester()));
                }
                sendStream(exchange.writer(), requestId, path, stream);
            } else {
                exchange.writer().write(frame(requestId, path, 200, null, true, result));
            }
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getTargetException();
            if (cause instanceof ServiceException serviceError) {
                log.debug("[CHANNEL] service rejected: {}", serviceError.getMessage());
                exchange.writer().write(error(requestId, "", serviceError.getStatusCode(),
                    serviceError.getCode(), message(cause)));
                return;
            }
            if (cause instanceof IllegalArgumentException) {
                log.debug("[CHANNEL] invalid argument: {}", cause.getMessage());
                exchange.writer().write(error(requestId, "", 400,
                    "INVALID_ARGUMENT", message(cause)));
                return;
            }
            int statusCode = cause instanceof Requester.RequestException requestError
                ? requestError.statusCode() : 500;
            log.warn("[CHANNEL] handler failed: {}", cause.getMessage(), cause);
            exchange.writer().write(error(requestId, "", statusCode,
                statusCode == 404 ? "NOT_FOUND" : "CHANNEL_ERROR", message(cause)));
        } catch (Exception ex) {
            log.debug("[CHANNEL] request rejected: {}", ex.getMessage());
            exchange.writer().write(error(requestId, "", 400,
                "INVALID_ARGUMENT", message(ex)));
        }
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

    private Object invoke(HandlerMethod handler, Exchange exchange)
        throws IllegalAccessException, InvocationTargetException {
        Method method = handler.method();
        Parameter[] declared = method.getParameters();
        Object[] args = new Object[declared.length];
        for (int index = 0; index < declared.length; index++) {
            args[index] = resolve(declared[index], exchange);
        }
        method.setAccessible(true);
        return method.invoke(handler.bean(), args);
    }

    private Object resolve(Parameter parameter, Exchange exchange) {
        PathVariable pathVariable = parameter.getAnnotation(PathVariable.class);
        if (pathVariable != null) {
            String value = exchange.parameters().pathVariables().get(pathVariable.value());
            if (value == null) {
                throw new IllegalArgumentException("缺少路径参数: " + pathVariable.value());
            }
            if (parameter.getType() == String.class) {
                return value;
            }
            return json.convertValue(value, parameter.getType());
        }

        Class<?> type = parameter.getType();
        if (type == Exchange.Parameters.class) {
            return exchange.parameters();
        }
        if (type == Requester.class) {
            return exchange.requester();
        }
        if (type == JsonNode.class) {
            return exchange.parameters().body();
        }
        if (exchange.parameters().body() == null || exchange.parameters().body().isNull()) {
            return null;
        }
        return json.convertValue(exchange.parameters().body(), type);
    }

    private void sendStream(Exchange.Writer writer, String requestId,
                            String path, Flux<?> flux) {
        try {
            for (Object item : flux.toIterable()) {
                String eventType = "message";
                Object body = item;
                if (item instanceof ServerSentEvent<?> sse) {
                    String event = sse.event();
                    eventType = event == null || event.isBlank()
                        ? "message" : event;
                    body = sse.data();
                }
                writer.write(frame(requestId, path, 206, eventType, false, body));
            }
            writer.write(frame(requestId, path, 200, "complete", true, null));
        } catch (RuntimeException ex) {
            int statusCode = ex instanceof ServiceException serviceError
                ? serviceError.getStatusCode() : 500;
            String code = ex instanceof ServiceException serviceError
                ? serviceError.getCode() : "CHANNEL_STREAM_ERROR";
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error_code", code);
            body.put("error_message", message(ex));
            writer.write(frame(requestId, path, statusCode, "error", true, body));
        }
    }

    private Map<String, Object> error(String requestId, String path,
                                      int statusCode, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", code);
        body.put("error_message", message == null ? "unknown" : message);
        return frame(requestId == null ? "unknown" : requestId,
            path == null ? "" : path, statusCode, null, true, body);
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
            String trimmed = path.startsWith("/") ? path.substring(1) : path;
            String[] parts = trimmed.isEmpty() ? new String[0] : trimmed.split("/", -1);
            if (parts.length != segments.size()) {
                return null;
            }

            Map<String, String> variables = new LinkedHashMap<>();
            for (int index = 0; index < parts.length; index++) {
                String expected = segments.get(index);
                if (expected.startsWith("{") && expected.endsWith("}")) {
                    String name = expected.substring(1, expected.length() - 1);
                    if (name.isBlank()) {
                        return null;
                    }
                    variables.put(name,
                        URLDecoder.decode(parts[index], StandardCharsets.UTF_8));
                } else if (!expected.equals(parts[index])) {
                    return null;
                }
            }
            return variables;
        }
    }
}
