package cn.procsl.ping.boot.ai.channel;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

/**
 * 后端 → 前端帧（Q30：9 种）。字段名由全局 SNAKE_CASE 命名策略转换；
 * 生成中的片段帧带 order_id + frame_id（Q46），终态/状态帧不带。
 */
public final class WsFrames {

    private WsFrames() {
    }

    /**
     * message — 一条消息已入库（用户回执、工具消息、终态回复共用）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MessageFrame(String type, Long sessionId, MessageEnvelope message) {

        public static MessageFrame of(Long sessionId, MessageEnvelope message) {
            return new MessageFrame("message", sessionId, message);
        }
    }

    /**
     * 信封：status 由 content 解析（Q59），content 出站前已做媒体加密（Q36.1）；
     * request_data 为本轮原始请求 JSON（观测面板，2026-11-27，仅 ASSISTANT 终态带，
     * 构造时媒体已加密）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MessageEnvelope(Long orderId, String messageType, String status,
                                  String content, LocalDateTime createDate, String requestData) {
    }

    /**
     * token — 流式增量文本（frame_id 从 0 递增，消息生成完成即止，Q46）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TokenFrame(String type, Long sessionId, Long orderId, Integer frameId, String text) {

        public static TokenFrame of(Long sessionId, Long orderId, int frameId, String text) {
            return new TokenFrame("token", sessionId, orderId, frameId, text);
        }
    }

    /**
     * reasoning — 流式增量思维链（DeepSeek 风格 delta.reasoning_content，2026-11-27 补充）。
     * 与 token 同构：order_id 归属消息、frame_id 片段去重；终态帧不带。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReasoningFrame(String type, Long sessionId, Long orderId, Integer frameId, String text) {

        public static ReasoningFrame of(Long sessionId, Long orderId, int frameId, String text) {
            return new ReasoningFrame("reasoning", sessionId, orderId, frameId, text);
        }
    }

    /**
     * tool_start — 工具开始执行（tool_call_id 与 content 里 toolCalls[].id 一致，Q30）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToolStartFrame(String type, Long sessionId, Long orderId, Integer frameId,
                                 String toolName, String toolCallId, String args) {

        public static ToolStartFrame of(Long sessionId, Long orderId, int frameId,
                                        String toolName, String toolCallId, String args) {
            return new ToolStartFrame("tool_start", sessionId, orderId, frameId, toolName, toolCallId, args);
        }
    }

    /**
     * tool_end — 工具执行完毕
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToolEndFrame(String type, Long sessionId, Long orderId, Integer frameId,
                               String toolName, String toolCallId, String result, Boolean success) {

        public static ToolEndFrame of(Long sessionId, Long orderId, int frameId,
                                      String toolName, String toolCallId, String result, boolean success) {
            return new ToolEndFrame("tool_end", sessionId, orderId, frameId, toolName, toolCallId, result, success);
        }
    }

    /**
     * done — 本轮结束（stop_reason 与 message.status 的映射见 Q30）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DoneFrame(String type, Long sessionId, String stopReason) {

        public static DoneFrame of(Long sessionId, String stopReason) {
            return new DoneFrame("done", sessionId, stopReason);
        }
    }

    /**
     * error — 错误（code 区分场景，CONTEXT_OVERFLOW 见 Q37.1）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ErrorFrame(String type, Long sessionId, String message, String code) {

        public static ErrorFrame of(Long sessionId, String message, String code) {
            return new ErrorFrame("error", sessionId, message, code);
        }
    }

    /**
     * queued — 已排队（Q20：position 为排队序号，从 1 开始）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record QueuedFrame(String type, Long sessionId, Integer position) {

        public static QueuedFrame of(Long sessionId, int position) {
            return new QueuedFrame("queued", sessionId, position);
        }
    }

    /**
     * pong — 心跳响应（无会话，直连回发）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PongFrame(String type) {

        public static PongFrame of() {
            return new PongFrame("pong");
        }
    }

    /**
     * resumed-by-api — resume 的消息已生成完成，走接口取（Q45）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ResumedByApiFrame(String type, Long sessionId, Long orderId) {

        public static ResumedByApiFrame of(Long sessionId, Long orderId) {
            return new ResumedByApiFrame("resumed-by-api", sessionId, orderId);
        }
    }

    /**
     * ask — 工具向用户提问（第 11 种出站帧，2026-11-27）。
     * 前端渲染提问卡片，用户作答经入站 answer 帧回传（ask_user 工具阻塞等待）。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AskFrame(String type, Long sessionId, Long orderId, String toolCallId, String question) {

        public static AskFrame of(Long sessionId, Long orderId, String toolCallId, String question) {
            return new AskFrame("ask", sessionId, orderId, toolCallId, question);
        }
    }
}
