package cn.procsl.ping.boot.web.channel.outbound;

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
