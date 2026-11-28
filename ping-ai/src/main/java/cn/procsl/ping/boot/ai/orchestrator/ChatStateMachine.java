package cn.procsl.ping.boot.ai.orchestrator;

import cn.procsl.ping.boot.ai.config.PingAiProperties;
import cn.procsl.ping.boot.ai.tools.AskUserTool;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * 对话状态机（2026-11-27 重构）：<b>on(event) → 状态数据转变 + 产出动作</b>。
 *
 * <p>纯逻辑、无 IO、无线程、无锁——给定 (state, event) 结果确定，可脱离
 * 运行时单测。副作用（发帧/落库/订阅模型/执行工具/闹钟）全部由
 * {@link ChatRuntime} 按动作执行。ask_user 挂起只是 phase=WAITING_ANSWER
 * 的一条数据；answer 事件与普通工具完成走<b>同一段续走逻辑</b>（continueTools），
 * 没有"恢复路径"分叉。</p>
 */
public class ChatStateMachine {

    final PingAiProperties properties;
    final ObjectMapper objectMapper;

    public ChatStateMachine(PingAiProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /**
     * 事件 → （状态转变，动作序列）
     */
    public List<ChatAction> on(ChatState s, ChatEvent e) {
        return switch (e) {
            case ChatEvent.UserMessage m -> onUserMessage(s, m);
            case ChatEvent.ModelResult r -> onModelResult(s, r);
            case ChatEvent.ToolFinished t -> onToolFinished(s, t);
            case ChatEvent.Answer a -> onAnswer(s, a);
            case ChatEvent.AskTimeout t -> onAskTimeout(s, t);
            case ChatEvent.Stop ignored -> onStop(s);
        };
    }

    // ── 用户消息：IDLE 起步，忙则排队（纯数据）──

    private List<ChatAction> onUserMessage(ChatState s, ChatEvent.UserMessage e) {
        if (s.busy()) {
            s.getPendingUserOrders().add(e.userOrderId());
            return List.of(new ChatAction.Enqueue(s.getPendingUserOrders().size()));
        }
        s.setPhase(ChatPhase.LOADING);
        s.setRound(0);
        s.setUserOrderId(e.userOrderId());
        return List.of(new ChatAction.LoadContext(e.userOrderId()), new ChatAction.StartRound());
    }

    // ── 模型流完成 ──

    private List<ChatAction> onModelResult(ChatState s, ChatEvent.ModelResult e) {
        if (s.getPhase() != ChatPhase.CALLING_MODEL) {
            return List.of();                       // 已 stop/复位 → 丢弃在飞回调
        }
        s.setStream(null);
        ChatOrchestrator.StreamResult r = e.result();

        if (r.error() != null || r.stopped()) {
            return List.of(new ChatAction.FailRound(r));      // error / 中断 → incomplete
        }
        if (r.toolCalls().isEmpty()) {
            return List.of(new ChatAction.FinishRound(r));    // ★ 终态：无 tool_calls
        }

        // 有 tool_calls → 中间消息落定，进入工具相位
        s.setText(r.text() == null ? "" : r.text());
        s.setReasoning(r.reasoning() == null ? "" : r.reasoning());
        s.setToolCalls(r.toolCalls());
        s.setToolResults(new ArrayList<>());
        s.setToolIndex(0);
        s.setPhase(ChatPhase.EXECUTING_TOOLS);
        return combine(new ChatAction.CommitAssistantWithTools(r), continueTools(s));
    }

    // ── 工具完成 / 用户回答：同一段续走逻辑 ──

    private List<ChatAction> onToolFinished(ChatState s, ChatEvent.ToolFinished e) {
        if (s.getPhase() != ChatPhase.EXECUTING_TOOLS) {
            return List.of();                       // 已 stop → 丢弃迟到结果
        }
        appendToolResult(s, e.call().id(), e.call().name(), e.output());
        return continueTools(s);
    }

    private List<ChatAction> onAnswer(ChatState s, ChatEvent.Answer e) {
        if (s.getPhase() != ChatPhase.WAITING_ANSWER || !e.askFrameId().equals(s.getAskFrameId())) {
            return List.of();                       // 无等待中提问 / 帧 id 不匹配
        }
        String answer = (e.text() == null || e.text().isBlank()) ? "用户跳过了该问题" : e.text();
        appendToolResult(s, s.getAskCallId(), AskUserTool.NAME, answer);
        return combine(new ChatAction.CancelAskTimer(),
            combine(new ChatAction.PersistAskAnswer(s.getAskCallId(), s.getQuestion(), answer),
                continueTools(s)));
    }

    private List<ChatAction> onAskTimeout(ChatState s, ChatEvent.AskTimeout e) {
        if (s.getPhase() != ChatPhase.WAITING_ANSWER || !e.askFrameId().equals(s.getAskFrameId())) {
            return List.of();
        }
        String answer = "用户 5 分钟内未回答（超时），请自行合理决策继续。";
        appendToolResult(s, s.getAskCallId(), AskUserTool.NAME, answer);
        return combine(new ChatAction.CancelAskTimer(),
            combine(new ChatAction.PersistAskAnswer(s.getAskCallId(), s.getQuestion(), answer),
                continueTools(s)));
    }

    /**
     * 续走（★ 唯一入口）：还有工具 → 执行/挂起；全齐 → 入列并开下一轮。
     * ask_user 不执行工具，而是转入 WAITING_ANSWER（存数据、推帧、上闹钟）。
     */
    private List<ChatAction> continueTools(ChatState s) {
        if (s.getToolIndex() < s.getToolCalls().size()) {
            ChatOrchestrator.AccToolCall next = s.getToolCalls().get(s.getToolIndex());
            if (AskUserTool.NAME.equals(next.name())) {
                String askFrameId = "ask-" + s.getSessionId() + "-" + System.nanoTime();
                s.setAskFrameId(askFrameId);
                s.setAskCallId(next.id());          // 模型 tool_call id（落库/归并要用它）
                s.setQuestion(parseQuestion(next.arguments()));
                s.setPhase(ChatPhase.WAITING_ANSWER);
                return List.of(new ChatAction.PushAsk(askFrameId, s.getQuestion()));
            }
            s.setPhase(ChatPhase.EXECUTING_TOOLS);
            return List.of(new ChatAction.RunTool(next));
        }

        // 本轮工具结果全齐 → assistant + 结果入列（数据），开下一轮
        s.getHistory().add(buildAssistant(s));
        s.getHistory().addAll(s.getToolResults());
        s.setToolResults(new ArrayList<>());
        if (s.getRound() >= properties.getMaxRounds()) {
            return List.of(new ChatAction.End(ChatOrchestrator.STOP_MAX_ROUNDS));
        }
        s.setPhase(ChatPhase.LOADING);
        return List.of(new ChatAction.StartRound());
    }

    // ── 停止：停当前请求（排队保留、由收尾续跑，与 Q26/约定 12 一致）──

    private List<ChatAction> onStop(ChatState s) {
        if (s.isIdle()) {
            return List.of(new ChatAction.End(ChatOrchestrator.STOP_STOPPED));
        }
        return List.of(new ChatAction.Abort());
    }

    // ── 辅助（纯数据）──

    private void appendToolResult(ChatState s, String toolCallId, String name, String output) {
        s.getToolResults().add(ToolResponseMessage.builder()
            .responses(List.of(new ToolResponseMessage.ToolResponse(toolCallId, name, output)))
            .build());
        s.setToolIndex(s.getToolIndex() + 1);
    }

    private org.springframework.ai.chat.messages.Message buildAssistant(ChatState s) {
        org.springframework.ai.chat.messages.AssistantMessage.Builder<?> builder =
            org.springframework.ai.chat.messages.AssistantMessage.builder().content(s.getText());
        if (s.getReasoning() != null && !s.getReasoning().isEmpty()) {
            builder.reasoning(org.springframework.ai.chat.messages.part.ReasoningPart.of(s.getReasoning()));
        }
        List<ChatOrchestrator.AccToolCall> calls = s.getToolCalls();
        if (calls != null && !calls.isEmpty()) {
            List<org.springframework.ai.chat.messages.AssistantMessage.ToolCall> tc = calls.stream()
                .map(c -> new org.springframework.ai.chat.messages.AssistantMessage.ToolCall(
                    c.id(), "function", c.name(), c.arguments()))
                .toList();
            builder.toolCalls(tc);
        }
        return builder.build();
    }

    private String parseQuestion(String arguments) {
        try {
            JsonNode node = objectMapper.readTree(arguments == null || arguments.isBlank() ? "{}" : arguments);
            String q = node.path("question").asText("");
            return q.isEmpty() ? "（模型未提供问题内容）" : q;
        } catch (Exception e) {
            return arguments == null ? "（模型未提供问题内容）" : arguments;
        }
    }

    private static List<ChatAction> combine(ChatAction first, List<ChatAction> rest) {
        List<ChatAction> all = new ArrayList<>(rest.size() + 1);
        all.add(first);
        all.addAll(rest);
        return all;
    }
}
