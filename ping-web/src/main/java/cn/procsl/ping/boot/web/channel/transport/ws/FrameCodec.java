package cn.procsl.ping.boot.web.channel.transport.ws;

import cn.procsl.ping.boot.web.channel.protocol.Frame;
import cn.procsl.ping.boot.web.channel.protocol.FrameType;
import cn.procsl.ping.boot.web.channel.protocol.PingFrame;
import cn.procsl.ping.boot.web.channel.protocol.PongFrame;
import cn.procsl.ping.boot.web.channel.protocol.RequestFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseFrame;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class FrameCodec {

    private final JsonMapper json;

    FrameCodec(JsonMapper json) {
        this.json = json;
    }

    JsonNode readTree(String payload) {
        return json.readTree(payload);
    }

    Frame decode(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("帧必须是 JSON 对象");
        }
        String frameType = text(node, "frame_type");
        FrameType type = FrameType.from(frameType);
        if (type == null) {
            throw new IllegalArgumentException("不支持的 frame_type: " + frameType);
        }
        return switch (type) {
            case REQUEST -> convert(node, RequestFrame.class);
            case RESPONSE -> convert(node, ResponseFrame.class);
            case PING -> new PingFrame(node.path("ts").isNumber()
                ? node.get("ts").asLong() : System.currentTimeMillis());
            case PONG -> convert(node, PongFrame.class);
        };
    }

    String encode(Frame frame) {
        return json.writeValueAsString(frame);
    }

    private <T> T convert(JsonNode node, Class<T> type) {
        try {
            return json.convertValue(node, type);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("无效的通道帧: " + ex.getMessage(), ex);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }
}
