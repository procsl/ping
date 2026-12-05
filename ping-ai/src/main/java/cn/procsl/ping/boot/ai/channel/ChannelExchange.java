package cn.procsl.ping.boot.ai.channel;

import tools.jackson.databind.JsonNode;

import java.util.Map;

/**
 * 入站请求包装对象：传输层解析出原始帧后构造它，交给 {@link ChannelDispatcher}。
 *
 * <p>它只在框架内部使用：dispatcher 通过 {@link #writer()} 写回响应帧。
 * 业务方法不会拿到整个 exchange，只能注入只读的 {@link Parameters}
 * 或绑定当前会话的 {@link ChannelRequester}，避免手动构帧、绕过统一写回逻辑。</p>
 *
 * <p>它不依赖任何具体传输实现（WebSocket、MQ、队列皆可）。
 * 会话标识是服务端侧概念，客户端不需要。</p>
 *
 * @param parameters 原始请求参数（含服务端会话标识）
 * @param writer     写回通道，仅框架内部使用
 * @param requester  绑定当前会话的主动请求器，供业务方法反向请求客户端
 */
public record ChannelExchange(
    Parameters parameters,
    Writer writer,
    ChannelRequester requester
) {

    /** 服务端会话标识，用于定位客户端。 */
    public String sessionId() {
        return parameters.sessionId();
    }

    /**
     * 只读请求参数。业务方法可以声明这个类型来获取会话标识和原始请求信息，
     * 但拿不到 {@link Writer}。
     *
     * @param sessionId 服务端会话标识
     * @param requestId 请求 id；响应帧会原样带回
     * @param method    逻辑方法
     * @param path      请求路径
     * @param headers   请求头
     * @param body      请求体
     * @param pathVariables 从 path 模板解析出的路径参数
     */
    public record Parameters(
        String sessionId,
        String requestId,
        String method,
        String path,
        Map<String, String> headers,
        JsonNode body,
        Map<String, String> pathVariables
    ) {

        public Parameters {
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            pathVariables = pathVariables == null ? Map.of() : Map.copyOf(pathVariables);
        }

        /** 兼容不需要路径参数的调用方。 */
        public Parameters(String sessionId, String requestId, String method,
                          String path, Map<String, String> headers, JsonNode body) {
            this(sessionId, requestId, method, path, headers, body, Map.of());
        }
    }

    /** 写回通道；一帧一次调用，仅框架内部使用。 */
    @FunctionalInterface
    public interface Writer {

        void write(Map<String, Object> frame);
    }
}
