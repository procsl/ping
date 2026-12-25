package cn.procsl.ping.boot.ai.channel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("通道入站分发（不依赖 WebSocket）")
class DispatcherTest {

    private static final JsonMapper JSON = JsonMapper.builder()
        .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
        .build();

    @Test
    @DisplayName("普通返回值只写一帧")
    void normalResponseWithoutWebSocket() {
        Dispatcher dispatcher = dispatcher();
        List<Map<String, Object>> responses = new ArrayList<>();

        dispatcher.handle(exchange("request-1", "GET", "/test/hello",
            null, responses::add));

        assertEquals(1, responses.size());
        assertEquals("response", responses.get(0).get("frame_type"));
        assertEquals("request-1", responses.get(0).get("response_id"));
        assertEquals(200, headers(responses.get(0)).get("status_code"));
        assertEquals("ok", ((Map<?, ?>) responses.get(0).get("body")).get("message"));
    }

    @Test
    @DisplayName("Flux 返回值写成多帧")
    void streamResponseWithoutWebSocket() {
        Dispatcher dispatcher = dispatcher();
        List<Map<String, Object>> responses = new ArrayList<>();

        dispatcher.handle(exchange("request-2", "GET", "/test/stream",
            null, responses::add));

        assertEquals(4, responses.size());
        assertEquals("chunk-1", responses.get(0).get("body"));
        assertEquals("chunk-2", responses.get(1).get("body"));
        assertEquals("chunk-3", responses.get(2).get("body"));
        assertEquals(true, headers(responses.get(3)).get("is_final"));
    }

    @Test
    @DisplayName("body 自动转换为方法参数")
    void bodyConvertedToParameter() {
        Dispatcher dispatcher = dispatcher();
        List<Map<String, Object>> responses = new ArrayList<>();

        dispatcher.handle(exchange("request-3", "POST", "/test/echo",
            "{\"name\":\"ping\"}", responses::add));

        assertEquals("ping", ((Map<?, ?>) responses.get(0).get("body")).get("name"));
    }

    @Test
    @DisplayName("方法参数可以拿到包装对象上的 sessionId")
    void sessionIdAvailableOnExchange() {
        Dispatcher dispatcher = dispatcher();
        List<Map<String, Object>> responses = new ArrayList<>();

        dispatcher.handle(exchange("request-4", "GET", "/test/session",
            null, responses::add));

        assertEquals("test-session", ((Map<?, ?>) responses.get(0).get("body"))
            .get("session_id"));
    }

    @Test
    @DisplayName("方法可以注入绑定当前会话的 requester 参数")
    void requesterParameterInjected() {
        Dispatcher dispatcher = dispatcher();
        List<Map<String, Object>> responses = new ArrayList<>();
        WebSocketHandler.SessionRequester responding = respondingRequester("allowed");

        dispatcher.handle(exchange("request-5", "POST", "/test/confirm",
            "{\"tool\":\"delete_file\"}", responses::add, responding));

        assertEquals(1, responses.size());
        assertEquals("allowed",
            ((Map<?, ?>) responses.get(0).get("body")).get("decision"));
    }

    @Test
    @DisplayName("业务 bean 注入 Requester 字段后自动切换当前会话")
    void requesterFieldInjected() {
        Dispatcher dispatcher = dispatcher();
        List<Map<String, Object>> responses = new ArrayList<>();
        WebSocketHandler.SessionRequester responding = respondingRequester("allowed");

        dispatcher.handle(exchange("request-6", "POST", "/test/field_requester",
            null, responses::add, responding));

        assertEquals(1, responses.size());
        assertEquals("allowed",
            ((Map<?, ?>) responses.get(0).get("body")).get("decision"));
    }

    @Test
    @DisplayName("不在通道请求线程中调用注入的 requester 会报错")
    void requesterProxyFailsOutsideRequest() {
        assertThrows(IllegalStateException.class,
            () -> new RequesterProxy()
                .request("GET", "/client/ping", Map.of()));
    }

    @Test
    @DisplayName("Flux 跨调度器线程仍能解析当前 Requester")
    void requesterPropagatesAcrossReactorScheduler() {
        Dispatcher dispatcher = dispatcher();
        List<Map<String, Object>> responses = new ArrayList<>();
        WebSocketHandler.SessionRequester responding = respondingRequester("allowed");

        dispatcher.handle(exchange("request-9", "GET", "/test/stream_requester",
            null, responses::add, responding));

        assertEquals(2, responses.size());
        assertEquals("allowed", responses.get(0).get("body"));
        assertEquals(true, headers(responses.get(1)).get("is_final"));
    }

    /**
     * 模拟客户端：收到服务端的 request 后立刻回 response。
     */
    private static WebSocketHandler.SessionRequester respondingRequester(String decision) {
        WebSocketHandler.SessionRequester[] holder = new WebSocketHandler.SessionRequester[1];
        holder[0] = new WebSocketHandler.SessionRequester(frame -> {
            String responseId = String.valueOf(frame.get("request_id"));
            holder[0].acceptResponse(JSON.readTree("""
                {
                  "frame_type": "response",
                  "response_id": "%s",
                  "path": "/client/tool_confirmation",
                  "headers": {"status_code": 200, "is_final": true},
                  "body": {"decision": "%s"}
                }
                """.formatted(responseId, decision)));
        }, JSON);
        return holder[0];
    }

    @Test
    @DisplayName("path 参数可以解析并注入")
    void pathVariableParsed() {
        Dispatcher dispatcher = dispatcher();
        List<Map<String, Object>> responses = new ArrayList<>();

        dispatcher.handle(exchange("request-8", "GET",
            "/v1/ai/items/abc-123", null, responses::add));

        assertEquals("abc-123", ((Map<?, ?>) responses.get(0).get("body"))
            .get("item_id"));
    }

    private static Map<?, ?> headers(Map<String, Object> response) {
        return (Map<?, ?>) response.get("headers");
    }

    private static Exchange exchange(
        String requestId,
        String method,
        String path,
        String body,
        Exchange.Writer writer
    ) {
        return exchange(requestId, method, path, body, writer,
            new WebSocketHandler.SessionRequester(frame -> {
                // 默认不需要主动请求
            }, JSON));
    }

    private static Exchange exchange(
        String requestId,
        String method,
        String path,
        String body,
        Exchange.Writer writer,
        Requester requester
    ) {
        JsonNode node = body == null ? null : JSON.readTree(body);
        return new Exchange(
            new Exchange.Parameters(
                "test-session", requestId, method, path, Map.of(), node),
            writer,
            requester);
    }

    private static Dispatcher dispatcher() {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(RequesterProxy.class);
        context.registerBean(TestChannel.class,
            () -> new TestChannel(context.getBean(Requester.class)));
        context.refresh();
        Dispatcher dispatcher = new Dispatcher(context, JSON);
        dispatcher.scanHandlers();
        return dispatcher;
    }

    public static class TestChannel {

        private final Requester requester;

        public TestChannel(Requester requester) {
            this.requester = requester;
        }

        @Mapping("/test/hello")
        public Map<String, Object> hello() {
            return Map.of("message", "ok");
        }

        @Mapping("/test/stream")
        public Flux<String> stream() {
            return Flux.just("chunk-1", "chunk-2", "chunk-3");
        }

        @Mapping("/test/stream_requester")
        public Flux<String> streamRequester() {
            return Flux.just("go")
                .publishOn(Schedulers.boundedElastic())
                .map(item -> requester.request(
                    "POST", "/client/tool_confirmation", Map.of())
                    .path("decision").asString());
        }

        @Mapping(value = "/test/echo", method = "POST")
        public Map<String, Object> echo(Map<String, Object> body) {
            return body;
        }

        @Mapping("/test/session")
        public Map<String, Object> session(Exchange.Parameters parameters) {
            return Map.of("session_id", parameters.connectionId());
        }

        @Mapping(value = "/test/confirm", method = "POST")
        public Map<String, Object> confirm(Exchange.Parameters parameters,
                                    Requester requester) {
            JsonNode answer = requester.request(
                "POST", "/client/tool_confirmation", parameters.body());
            return Map.of("decision", answer.path("decision").asString());
        }

        @Mapping(value = "/test/field_requester", method = "POST")
        public Map<String, Object> fieldRequester() {
            // requester 是注入的代理字段，调用时自动解析到当前会话
            JsonNode answer = requester.request(
                "POST", "/client/tool_confirmation", Map.of());
            return Map.of("decision", answer.path("decision").asString());
        }

        @Mapping("/v1/ai/items/{item_id}")
        public Map<String, Object> item(@PathVariable("item_id") String itemId) {
            return Map.of("item_id", itemId);
        }
    }
}
