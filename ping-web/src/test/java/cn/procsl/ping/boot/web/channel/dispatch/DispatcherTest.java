package cn.procsl.ping.boot.web.channel.dispatch;

import cn.procsl.ping.boot.common.ErrorEntity;
import cn.procsl.ping.boot.web.channel.annotation.Mapping;
import cn.procsl.ping.boot.web.channel.annotation.PathVariable;
import cn.procsl.ping.boot.web.channel.annotation.QueryParam;
import cn.procsl.ping.boot.web.channel.outbound.ChannelRequester;
import cn.procsl.ping.boot.web.channel.outbound.Requester;
import cn.procsl.ping.boot.web.channel.outbound.RequesterProxy;
import cn.procsl.ping.boot.web.channel.protocol.Frame;
import cn.procsl.ping.boot.web.channel.protocol.FrameType;
import cn.procsl.ping.boot.web.channel.protocol.FrameWriter;
import cn.procsl.ping.boot.web.channel.protocol.RequestFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseHeaders;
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
        List<Frame> frames = new ArrayList<>();

        dispatcher.handle(exchange("request-1", "GET", "/test/hello",
            null, frames::add));

        assertEquals(1, frames.size());
        ResponseFrame response = response(frames.get(0));
        assertEquals(FrameType.RESPONSE, response.frameType());
        assertEquals("request-1", response.responseId());
        assertEquals(200, response.headers().statusCode());
        assertEquals("ok", response.body().path("message").asString());
    }

    @Test
    @DisplayName("Flux 返回值写成多帧")
    void streamResponseWithoutWebSocket() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();

        dispatcher.handle(exchange("request-2", "GET", "/test/stream",
            null, frames::add));

        assertEquals(4, frames.size());
        assertEquals("chunk-1", response(frames.get(0)).body().asString());
        assertEquals("chunk-2", response(frames.get(1)).body().asString());
        assertEquals("chunk-3", response(frames.get(2)).body().asString());
        assertEquals(true, response(frames.get(3)).headers().finalFrame());
    }

    @Test
    @DisplayName("body 自动转换为方法参数")
    void bodyConvertedToParameter() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();

        dispatcher.handle(exchange("request-3", "POST", "/test/echo",
            "{\"name\":\"ping\"}", frames::add));

        assertEquals("ping", response(frames.get(0)).body().path("name").asString());
    }

    @Test
    @DisplayName("方法参数可以拿到包装对象上的 sessionId")
    void sessionIdAvailableOnExchange() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();

        dispatcher.handle(exchange("request-4", "GET", "/test/session",
            null, frames::add));

        assertEquals("test-session",
            response(frames.get(0)).body().path("session_id").asString());
    }

    @Test
    @DisplayName("方法可以注入绑定当前会话的 requester 参数")
    void requesterParameterInjected() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();
        ChannelRequester responding = respondingRequester("allowed");

        dispatcher.handle(exchange("request-5", "POST", "/test/confirm",
            "{\"tool\":\"delete_file\"}", frames::add, responding));

        assertEquals(1, frames.size());
        assertEquals("allowed", response(frames.get(0)).body().path("decision").asString());
    }

    @Test
    @DisplayName("业务 bean 注入 Requester 字段后自动切换当前会话")
    void requesterFieldInjected() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();
        ChannelRequester responding = respondingRequester("allowed");

        dispatcher.handle(exchange("request-6", "POST", "/test/field_requester",
            null, frames::add, responding));

        assertEquals(1, frames.size());
        assertEquals("allowed", response(frames.get(0)).body().path("decision").asString());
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
        List<Frame> frames = new ArrayList<>();
        ChannelRequester responding = respondingRequester("allowed");

        dispatcher.handle(exchange("request-9", "GET", "/test/stream_requester",
            null, frames::add, responding));

        assertEquals(2, frames.size());
        assertEquals("allowed", response(frames.get(0)).body().asString());
        assertEquals(true, response(frames.get(1)).headers().finalFrame());
    }

    @Test
    @DisplayName("ErrorEntity 使用自身状态码与错误码")
    void errorEntityStatusAndCode() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();

        dispatcher.handle(exchange("request-10", "GET", "/test/conflict",
            null, frames::add));

        ResponseFrame response = response(frames.get(0));
        assertEquals(409, response.headers().statusCode());
        assertEquals("CONFLICT", response.body().path("code").asString());
        assertEquals("重复提交", response.body().path("message").asString());
    }

    @Test
    @DisplayName("path 参数可以解析并注入")
    void pathVariableParsed() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();

        dispatcher.handle(exchange("request-8", "GET",
            "/v1/ai/items/abc-123", null, frames::add));

        assertEquals("abc-123", response(frames.get(0)).body().path("item_id").asString());
    }

    @Test
    @DisplayName("查询参数支持同名多值")
    void queryParametersSupportMultipleValues() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();

        dispatcher.handle(exchange("request-11", "GET",
            "/test/query?tag=a&tag=b&size=3", null, frames::add));

        JsonNode body = response(frames.get(0)).body();
        assertEquals("a", body.path("tags").get(0).asString());
        assertEquals("b", body.path("tags").get(1).asString());
        assertEquals(3, body.path("size").asInt());
    }

    @Test
    @DisplayName("流中异常写成最终错误帧")
    void streamErrorWritesFinalErrorFrame() {
        Dispatcher dispatcher = dispatcher();
        List<Frame> frames = new ArrayList<>();

        dispatcher.handle(exchange("request-12", "GET",
            "/test/stream_fail", null, frames::add));

        assertEquals(2, frames.size());
        ResponseFrame item = response(frames.get(0));
        assertEquals(206, item.headers().statusCode());
        assertEquals("ok", item.body().asString());
        ResponseFrame error = response(frames.get(1));
        assertEquals(true, error.headers().finalFrame());
        assertEquals(500, error.headers().statusCode());
        assertTrue(error.body().path("message").asString().contains("stream boom"));
    }

    @Test
    @DisplayName("等价通道映射注册直接报错")
    void equivalentMappingRejected() {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(DuplicateChannel.class);
        context.refresh();
        Dispatcher dispatcher = new Dispatcher(context, JSON);

        IllegalStateException error = assertThrows(IllegalStateException.class,
            dispatcher::scanHandlers);
        assertTrue(error.getMessage().contains("重复的通道映射"));
    }

    private static ResponseFrame response(Frame frame) {
        return (ResponseFrame) frame;
    }

    /**
     * 模拟客户端：收到服务端的 request 后立刻回 response。
     */
    private static ChannelRequester respondingRequester(String decision) {
        ChannelRequester[] holder = new ChannelRequester[1];
        holder[0] = new ChannelRequester(frame -> {
            RequestFrame request = (RequestFrame) frame;
            ResponseHeaders headers = new ResponseHeaders(200, null, true);
            holder[0].acceptResponse(new ResponseFrame(request.requestId(),
                "/client/tool_confirmation", headers,
                JSON.valueToTree(Map.of("decision", decision))));
        }, JSON);
        return holder[0];
    }

    private static Exchange exchange(
        String requestId,
        String method,
        String path,
        String body,
        FrameWriter writer
    ) {
        return exchange(requestId, method, path, body, writer,
            new ChannelRequester(frame -> {
                // 默认不需要主动请求
            }, JSON));
    }

    private static Exchange exchange(
        String requestId,
        String method,
        String path,
        String body,
        FrameWriter writer,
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

        @Mapping("/test/stream_fail")
        public Flux<String> streamFail() {
            return Flux.just("ok")
                .concatWith(Flux.error(new IllegalStateException("stream boom")));
        }

        @Mapping("/test/query")
        public Map<String, Object> query(@QueryParam("tag") List<String> tags,
                                         @QueryParam("size") int size) {
            return Map.of("tags", tags, "size", size);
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

        @Mapping("/test/conflict")
        public Map<String, Object> conflict() {
            throw new ConflictError();
        }

        @Mapping("/v1/ai/items/{item_id}")
        public Map<String, Object> item(@PathVariable("item_id") String itemId) {
            return Map.of("item_id", itemId);
        }
    }

    public static class DuplicateChannel {

        @Mapping("/test/duplicate/{first}")
        public Map<String, Object> first(@PathVariable("first") String first) {
            return Map.of("value", first);
        }

        @Mapping("/test/duplicate/{second}")
        public Map<String, Object> second(@PathVariable("second") String second) {
            return Map.of("value", second);
        }
    }

    static final class ConflictError extends RuntimeException implements ErrorEntity {

        ConflictError() {
            super("重复提交");
        }

        @Override
        public String getCode() {
            return "CONFLICT";
        }

        @Override
        public int getStatusCode() {
            return 409;
        }
    }
}
