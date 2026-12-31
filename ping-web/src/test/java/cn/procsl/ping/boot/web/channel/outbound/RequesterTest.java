package cn.procsl.ping.boot.web.channel.outbound;

import cn.procsl.ping.boot.common.ErrorVO;
import cn.procsl.ping.boot.web.channel.protocol.FrameType;
import cn.procsl.ping.boot.web.channel.protocol.RequestFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseHeaders;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("通道主动请求（不依赖 WebSocket）")
class RequesterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    @DisplayName("request 阻塞等待 response")
    void requestAndResponseWithoutWebSocket() {
        ChannelRequester[] holder = new ChannelRequester[1];
        RequestFrame[] sent = new RequestFrame[1];

        // 假通道：写出 request 后立刻注入一个 response，模拟对端处理。
        holder[0] = new ChannelRequester(frame -> {
            sent[0] = (RequestFrame) frame;
            ResponseHeaders headers = new ResponseHeaders(200, null, true);
            holder[0].acceptResponse(new ResponseFrame(sent[0].requestId(), "/client/ping",
                headers, JSON.valueToTree(Map.of("message", "pong"))));
        }, JSON);

        JsonNode body = holder[0].request("GET", "/client/ping", Map.of());

        assertEquals(FrameType.REQUEST, sent[0].frameType());
        assertEquals("GET", sent[0].method());
        assertEquals("pong", body.path("message").asString());
    }

    @Test
    @DisplayName("错误响应直接抛异常")
    void errorResponseThrows() {
        ChannelRequester[] holder = new ChannelRequester[1];
        holder[0] = new ChannelRequester(frame -> {
            RequestFrame request = (RequestFrame) frame;
            ResponseHeaders headers = new ResponseHeaders(500, null, true);
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/error",
                headers, JSON.valueToTree(ErrorVO.builder("CHANNEL_ERROR", "boom"))));
        }, JSON);

        Requester.RequestException error = assertThrows(
            Requester.RequestException.class,
            () -> holder[0].request("GET", "/client/error", Map.of()));
        assertEquals(500, error.statusCode());
        assertEquals("boom", error.getMessage());
    }

    @Test
    @DisplayName("没有 response 时按超时失败")
    void timeoutThrows() {
        ChannelRequester requester = new ChannelRequester(frame -> {
            // 不响应
        }, JSON);

        Requester.RequestException error = assertThrows(
            Requester.RequestException.class,
            () -> requester.request("GET", "/client/timeout", Map.of(),
                Map.of(), Duration.ofMillis(10)));
        assertEquals(504, error.statusCode());
        assertTrue(error.getMessage().contains("超时"));
    }

    @Test
    @DisplayName("连接关闭时唤醒等待者")
    void closeWakesUpWaiter() {
        ChannelRequester[] holder = new ChannelRequester[1];
        holder[0] = new ChannelRequester(frame ->
            Thread.ofVirtual().start(() -> holder[0].close("连接已关闭")), JSON);

        Requester.RequestException error = assertThrows(
            Requester.RequestException.class,
            () -> holder[0].request("GET", "/client/close", Map.of(),
                Map.of(), Duration.ofSeconds(5)));
        assertEquals(500, error.statusCode());
        assertTrue(error.getMessage().contains("连接已关闭"));
    }

    @Test
    @DisplayName("帧类型序列化为协议字符串")
    void frameSerializationUsesWireNames() {
        RequestFrame request = new RequestFrame("r1", "GET", "/test",
            Map.of(), JSON.valueToTree(Map.of()));
        JsonNode node = JSON.readTree(JSON.writeValueAsString(request));

        assertEquals("request", node.path("frame_type").asString());
        assertEquals("r1", node.path("request_id").asString());
        assertInstanceOf(JsonNode.class, node.get("body"));
    }

    @Test
    @DisplayName("stream 收集多帧并忽略终止帧空 body")
    void streamCollectsMultipleFrames() {
        ChannelRequester[] holder = new ChannelRequester[1];
        holder[0] = new ChannelRequester(frame -> {
            RequestFrame request = (RequestFrame) frame;
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(206, null, false), JSON.valueToTree("first")));
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(206, null, false), JSON.valueToTree("second")));
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(200, "complete", true), null));
        }, JSON);

        List<String> values = holder[0].stream("GET", "/client/stream", Map.of())
            .map(JsonNode::asString)
            .collectList()
            .block(Duration.ofSeconds(5));

        assertEquals(List.of("first", "second"), values);
    }

    @Test
    @DisplayName("stream 响应错误帧时先推送已收到帧再抛异常")
    void streamErrorFrameThrowsAfterItems() {
        ChannelRequester[] holder = new ChannelRequester[1];
        holder[0] = new ChannelRequester(frame -> {
            RequestFrame request = (RequestFrame) frame;
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(206, null, false), JSON.valueToTree("first")));
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(500, null, true),
                JSON.valueToTree(ErrorVO.builder("CHANNEL_ERROR", "stream boom"))));
        }, JSON);

        List<String> items = new ArrayList<>();
        Requester.RequestException error = assertThrows(Requester.RequestException.class,
            () -> holder[0].stream("GET", "/client/stream", Map.of())
                .doOnNext(item -> items.add(item.asString()))
                .blockLast(Duration.ofSeconds(5)));

        assertEquals(List.of("first"), items);
        assertEquals(500, error.statusCode());
        assertEquals("stream boom", error.getMessage());
    }

    @Test
    @DisplayName("stream 帧间空闲超时抛 504")
    void streamTimeoutThrows() {
        ChannelRequester[] holder = new ChannelRequester[1];
        holder[0] = new ChannelRequester(frame -> {
            RequestFrame request = (RequestFrame) frame;
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(206, null, false), JSON.valueToTree("first")));
        }, JSON);

        List<String> items = new ArrayList<>();
        Requester.RequestException error = assertThrows(Requester.RequestException.class,
            () -> holder[0].stream("GET", "/client/stream", Map.of(), Map.of(),
                    Duration.ofMillis(80))
                .doOnNext(item -> items.add(item.asString()))
                .blockLast(Duration.ofSeconds(5)));

        assertEquals(List.of("first"), items);
        assertEquals(504, error.statusCode());
        assertTrue(error.getMessage().contains("超时"));
    }

    @Test
    @DisplayName("stream 在连接关闭时被唤醒")
    void streamWakesUpOnClose() {
        ChannelRequester[] holder = new ChannelRequester[1];
        holder[0] = new ChannelRequester(frame ->
            Thread.ofVirtual().start(() -> holder[0].close("连接已关闭")), JSON);

        Requester.RequestException error = assertThrows(Requester.RequestException.class,
            () -> holder[0].stream("GET", "/client/stream", Map.of())
                .blockLast(Duration.ofSeconds(5)));

        assertEquals(500, error.statusCode());
        assertTrue(error.getMessage().contains("连接已关闭"));
    }

    @Test
    @DisplayName("request 等待多帧时返回最终帧 body 或最后一项")
    void requestReturnsLastItemWhenFinalBodyIsNull() {
        ChannelRequester[] holder = new ChannelRequester[1];
        holder[0] = new ChannelRequester(frame -> {
            RequestFrame request = (RequestFrame) frame;
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(206, null, false), JSON.valueToTree("first")));
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(206, null, false), JSON.valueToTree("last")));
            holder[0].acceptResponse(new ResponseFrame(request.requestId(), "/client/stream",
                new ResponseHeaders(200, "complete", true), null));
        }, JSON);

        JsonNode body = holder[0].request("GET", "/client/stream", Map.of());

        assertEquals("last", body.asString());
    }
}
