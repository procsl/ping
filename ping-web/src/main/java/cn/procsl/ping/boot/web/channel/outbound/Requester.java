package cn.procsl.ping.boot.web.channel.outbound;

import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;

/**
 * 主动请求接口。
 *
 * <p>业务 bean 可以把它作为字段注入；容器里注入的是 {@link RequesterProxy}，
 * 调用时自动切换到当前线程正在处理的通道请求所对应的会话。</p>
 *
 * <p>代理不持有连接状态，可以安全地作为单例使用；不需要业务自己维护 session。
 * 不在通道请求线程中调用时会抛 {@link IllegalStateException}。</p>
 */
public interface Requester {

    JsonNode request(String method, String path, Object body);

    JsonNode request(String method, String path, Object body,
                     Map<String, String> headers);

    /**
     * 发请求并阻塞等待最终响应帧。
     *
     * @throws RequestException 超时、中断或响应状态码 &gt;= 400
     */
    JsonNode request(String method, String path, Object body,
                     Map<String, String> headers, Duration timeout);

    /**
     * 发请求并按帧返回流式响应；每个非终止帧的 body 作为流元素，
     * 最终帧成功后完成，错误帧或超时以 {@link RequestException} 结束。
     * timeout 为相邻帧之间的空闲超时。
     */
    Flux<JsonNode> stream(String method, String path, Object body);

    Flux<JsonNode> stream(String method, String path, Object body,
                          Map<String, String> headers);

    Flux<JsonNode> stream(String method, String path, Object body,
                          Map<String, String> headers, Duration timeout);

    /** 主动请求失败。 */
    final class RequestException extends RuntimeException {

        private final int statusCode;

        public RequestException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        public int statusCode() {
            return statusCode;
        }
    }
}
