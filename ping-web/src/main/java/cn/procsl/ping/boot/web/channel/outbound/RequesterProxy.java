package cn.procsl.ping.boot.web.channel.outbound;

import cn.procsl.ping.boot.web.channel.dispatch.Dispatcher;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ThreadLocalAccessor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Hooks;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;

/**
 * 线程感知的 {@link Requester} 代理。
 *
 * <p>业务类可以把它作为字段注入；每次调用时，它从当前线程取出
 * {@link Dispatcher} 绑定好的会话 requester，再转发请求。</p>
 *
 * <p>它本身不持有任何连接或会话状态，因此可以安全地作为单例 bean 使用。
 * 不在通道请求线程中调用时会抛 {@link IllegalStateException}。</p>
 */
public final class RequesterProxy implements Requester {

    static final String CONTEXT_KEY = RequesterProxy.class.getName();

    private static final ThreadLocal<Requester> CURRENT = new ThreadLocal<>();

    static {
        ContextRegistry.getInstance().registerThreadLocalAccessor(
            new ThreadLocalAccessor<Requester>() {
                @Override
                public Object key() {
                    return CONTEXT_KEY;
                }

                @Override
                public Requester getValue() {
                    return CURRENT.get();
                }

                @Override
                public void setValue(Requester value) {
                    CURRENT.set(value);
                }

                @Override
                public void setValue() {
                    CURRENT.remove();
                }
            });
        Hooks.enableAutomaticContextPropagation();
    }

    /** 把当前会话 requester 写入响应式流上下文，支持跨线程调用。 */
    public static <T> Flux<T> withRequester(Flux<T> flux, Requester requester) {
        if (requester == null) {
            return flux;
        }
        return flux.contextWrite(context -> context.put(CONTEXT_KEY, requester));
    }

    /** 在指定 requester 上下文中执行通道逻辑，结束后恢复之前的绑定。 */
    public static void runInContext(Requester requester, Runnable action) {
        Requester previous = bind(requester);
        try {
            action.run();
        } finally {
            restore(previous);
        }
    }

    /** 绑定当前线程的会话 requester，返回之前的绑定以支持嵌套调用。 */
    private static Requester bind(Requester requester) {
        Requester previous = CURRENT.get();
        CURRENT.set(requester);
        return previous;
    }

    /** 恢复之前的绑定；没有则清理。 */
    private static void restore(Requester previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    @Override
    public JsonNode request(String method, String path, Object body) {
        return current().request(method, path, body);
    }

    @Override
    public JsonNode request(String method, String path, Object body,
                            Map<String, String> headers) {
        return current().request(method, path, body, headers);
    }

    @Override
    public JsonNode request(String method, String path, Object body,
                            Map<String, String> headers, Duration timeout) {
        return current().request(method, path, body, headers, timeout);
    }

    @Override
    public Flux<JsonNode> stream(String method, String path, Object body) {
        return current().stream(method, path, body);
    }

    @Override
    public Flux<JsonNode> stream(String method, String path, Object body,
                                 Map<String, String> headers) {
        return current().stream(method, path, body, headers);
    }

    @Override
    public Flux<JsonNode> stream(String method, String path, Object body,
                                 Map<String, String> headers, Duration timeout) {
        return current().stream(method, path, body, headers, timeout);
    }

    private static Requester current() {
        Requester requester = CURRENT.get();
        if (requester == null) {
            throw new IllegalStateException("当前线程不在通道请求上下文中");
        }
        return requester;
    }
}
