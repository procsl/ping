package cn.procsl.ping.boot.web.channel.dispatch;

import cn.procsl.ping.boot.web.channel.annotation.Mapping;
import cn.procsl.ping.boot.web.channel.annotation.PathVariable;
import cn.procsl.ping.boot.web.channel.outbound.RequesterProxy;
import cn.procsl.ping.boot.web.channel.protocol.FrameWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationContext;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * 入站分发核心：按 {@code method + path} 找到 {@link Mapping} 方法并反射调用。
 *
 * <p>path 支持 {@code {name}} 形式的路径参数，和 REST 路径保持一致。
 * 业务方法用 {@link PathVariable} 获取路径参数。输入是传输层解析好的
 * {@link Exchange}，输出统一通过 {@link Exchange#writer()} 写回。</p>
 */
@Slf4j
public final class Dispatcher {

    private final ApplicationContext applicationContext;
    private final HandlerRegistry handlers;
    private final HandlerArgumentResolver arguments;
    private final ChannelResponseFactory responses;

    public Dispatcher(ApplicationContext applicationContext, JsonMapper json) {
        this.applicationContext = applicationContext;
        this.handlers = new HandlerRegistry();
        this.arguments = new HandlerArgumentResolver(json);
        this.responses = new ChannelResponseFactory(json);
    }

    public void scanHandlers() {
        handlers.scan(applicationContext);
    }

    /** 处理一个入站请求；普通返回值写一帧，{@link Flux} 写多帧。 */
    public void handle(Exchange exchange) {
        RequesterProxy.runInContext(exchange.requester(), () -> doHandle(exchange));
    }

    private void doHandle(Exchange exchange) {
        Exchange.Parameters parameters = exchange.parameters();
        String requestId = parameters.requestId();
        String path = parameters.path();
        try {
            validate(parameters);
            String method = normalizedMethod(parameters.method());
            String pathOnly = pathOnly(path);
            HandlerRegistry.Match match = handlers.match(method, pathOnly);
            if (match == null) {
                exchange.writer().write(responses.error(requestId, path, 404, "NOT_FOUND",
                    "没有匹配的通道: " + method + " " + pathOnly));
                return;
            }


            Exchange resolved = resolveExchange(exchange, match, method, pathOnly);
            Object result = invoke(match, resolved, path);
            writeResult(exchange, requestId, path, result);
        } catch (InvocationTargetException ex) {
            exchange.writer().write(responses.error(requestId, path, ex.getTargetException()));
        } catch (Exception ex) {
            log.debug("[CHANNEL] request rejected: {}", ex.getMessage());
            exchange.writer().write(responses.invalidRequest(requestId, path, ex));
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

    private static Exchange resolveExchange(Exchange exchange, HandlerRegistry.Match match,
                                            String method, String pathOnly) {
        Exchange.Parameters parameters = exchange.parameters();
        Exchange.Parameters resolved = new Exchange.Parameters(
            parameters.connectionId(), parameters.requestId(), method, pathOnly,
            parameters.headers(), parameters.body(), match.pathVariables());
        return new Exchange(resolved, exchange.writer(), exchange.requester());
    }

    private static String pathOnly(String path) {
        int queryIndex = path.indexOf('?');
        return queryIndex >= 0 ? path.substring(0, queryIndex) : path;
    }

    private Object invoke(HandlerRegistry.Match match, Exchange exchange, String path)
        throws IllegalAccessException, InvocationTargetException {
        Method method = match.method();
        Object[] args = arguments.resolve(method, exchange, path);
        return method.invoke(match.bean(), args);
    }

    private void writeResult(Exchange exchange, String requestId, String path, Object result) {
        if (!(result instanceof Flux<?> flux)) {
            exchange.writer().write(responses.success(requestId, path, result));
            return;
        }
        Flux<?> stream = RequesterProxy.withRequester(flux, exchange.requester());
        sendStream(exchange.writer(), requestId, path, stream);
    }

    private void sendStream(FrameWriter writer, String requestId,
                            String path, Flux<?> flux) {
        try {
            flux.doOnNext(item -> writer.write(responses.stream(requestId, path, item)))
                .doOnComplete(() -> writer.write(responses.streamComplete(requestId, path)))
                .blockLast();
        } catch (Throwable ex) {
            if (ex instanceof Error error) {
                throw error;
            }
            writer.write(responses.streamError(requestId, path, ex));
        }
    }
}
