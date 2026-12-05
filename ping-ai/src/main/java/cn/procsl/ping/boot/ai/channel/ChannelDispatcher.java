package cn.procsl.ping.boot.ai.channel;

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
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 入站分发核心：按 {@code method + path} 找到 {@link ChannelMapping} 方法并反射调用。
 *
 * <p>输入是传输层解析好的 {@link ChannelExchange}，输出统一通过
 * {@link ChannelExchange#writer()} 写回。它不依赖 WebSocket 等具体传输。</p>
 *
 * <p>方法参数按类型注入：{@link ChannelExchange.Parameters} 是只读请求信息，
 * {@link ChannelRequester} 是绑定当前会话的主动请求器，{@link JsonNode} 是 body，
 * 其他类型按 body 反序列化。业务方法拿不到 writer，响应帧只能由本类统一写回。</p>
 */
@Slf4j
@Component
public class ChannelDispatcher {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ApplicationContext applicationContext;
    private final Map<String, HandlerMethod> handlers = new ConcurrentHashMap<>();

    public ChannelDispatcher(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    @PostConstruct
    public void scanHandlers() {
        for (Object bean : applicationContext.getBeansOfType(Object.class).values()) {
            if (bean == this) {
                continue;
            }
            Class<?> targetClass = AopUtils.getTargetClass(bean);
            for (Method method : ReflectionUtils.getAllDeclaredMethods(targetClass)) {
                ChannelMapping mapping = method.getAnnotation(ChannelMapping.class);
                if (mapping == null) {
                    continue;
                }
                String key = key(mapping.method(), mapping.value());
                HandlerMethod previous = handlers.putIfAbsent(
                    key, new HandlerMethod(bean, method));
                if (previous != null) {
                    throw new IllegalStateException("重复的通道映射: " + key);
                }
            }
        }
        log.info("[CHANNEL] registered {} handler(s)", handlers.size());
    }

    /** 处理一个入站请求；普通返回值写一帧，{@link Flux} 写多帧。 */
    public void handle(ChannelExchange exchange) {
        ChannelRequester previous = ChannelRequesterProxy.bind(exchange.requester());
        try {
            doHandle(exchange);
        } finally {
            ChannelRequesterProxy.restore(previous);
        }
    }

    private void doHandle(ChannelExchange exchange) {
        ChannelExchange.Parameters parameters = exchange.parameters();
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

            HandlerMethod handler = handlers.get(key(method, path));
            if (handler == null) {
                exchange.writer().write(error(requestId, path, 404,
                    "没有匹配的通道: " + method + " " + path));
                return;
            }

            Object result = invoke(handler, exchange);
            if (result instanceof Flux<?> flux) {
                sendStream(exchange.writer(), requestId, path, flux);
            } else {
                exchange.writer().write(frame(requestId, path, 200, null, true, result));
            }
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getTargetException();
            int statusCode = cause instanceof ChannelRequester.ChannelRequestException requestError
                ? requestError.statusCode() : 500;
            log.warn("[CHANNEL] handler failed: {}", cause.getMessage(), cause);
            exchange.writer().write(error(requestId, "", statusCode, message(cause)));
        } catch (Exception ex) {
            // 可解析但参数不合法：属于对端请求错误，不打完整堆栈，避免日志风暴。
            log.debug("[CHANNEL] request rejected: {}", ex.getMessage());
            exchange.writer().write(error(requestId, "", 400, message(ex)));
        }
    }

    private Object invoke(HandlerMethod handler, ChannelExchange exchange)
        throws Exception {
        Method method = handler.method();
        Parameter[] declared = method.getParameters();
        Object[] args = new Object[declared.length];
        for (int index = 0; index < declared.length; index++) {
            args[index] = resolve(declared[index], exchange);
        }
        method.setAccessible(true);
        return method.invoke(handler.bean(), args);
    }

    private Object resolve(Parameter parameter, ChannelExchange exchange) {
        Class<?> type = parameter.getType();
        if (type == ChannelExchange.Parameters.class) {
            return exchange.parameters();
        }
        if (type == ChannelRequester.class) {
            return exchange.requester();
        }
        if (type == JsonNode.class) {
            return exchange.parameters().body();
        }
        if (exchange.parameters().body() == null || exchange.parameters().body().isNull()) {
            return null;
        }
        return JSON.convertValue(exchange.parameters().body(), type);
    }

    private void sendStream(ChannelExchange.Writer writer, String requestId,
                            String path, Flux<?> flux) {
        try {
            for (Object item : flux.toIterable()) {
                String eventType = "message";
                Object body = item;
                if (item instanceof ServerSentEvent<?> sse) {
                    eventType = sse.event() == null || sse.event().isBlank()
                        ? "message" : sse.event();
                    body = sse.data();
                }
                writer.write(frame(requestId, path, 206, eventType, false, body));
            }
            writer.write(frame(requestId, path, 200, "complete", true, null));
        } catch (RuntimeException ex) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error_code", "CHANNEL_STREAM_ERROR");
            body.put("error_message", message(ex));
            writer.write(frame(requestId, path, 500, "error", true, body));
        }
    }

    private Map<String, Object> error(String requestId, String path,
                                      int statusCode, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", statusCode == 404 ? "NOT_FOUND" : "CHANNEL_ERROR");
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

    private static String key(String method, String path) {
        return method.toUpperCase(Locale.ROOT) + " " + path;
    }

    private record HandlerMethod(Object bean, Method method) {
    }
}
