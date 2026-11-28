package cn.procsl.ping.boot.ai.orchestrator;

import cn.procsl.ping.boot.ai.domain.AiMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.prompt.ChatOptions;
import reactor.core.Disposable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 一个会话的状态机状态（2026-11-27 状态机重构）——<b>纯数据，可整体序列化</b>。
 *
 * <p>一次用户请求 = 事件把这份数据从 IDLE 推到终态的一串转变；
 * 挂起（WAITING_ANSWER）只是 phase 字段的取值，没有任何线程/锁/latch
 * 与之关联。并发由 Runtime 对本对象的短临界区串行化（状态转变是快操作）。</p>
 */
public class ChatState {

    // ── 相位 ──
    private ChatPhase phase = ChatPhase.IDLE;

    // ── 请求上下文（LOADING 起填充）──
    private Long sessionId;
    private Long userOrderId;
    /** 消息燃料（Q37 全量重建，循环内只增不减） */
    private List<Message> history = new ArrayList<>();
    private ChatOptions options;
    /** 工具轮次（Q11 上限） */
    private int round;

    // ── 当前轮进度 ──
    /** 本轮 assistant 落库行（frame 归属） */
    private AiMessage row;
    private String text = "";
    /** 本轮思维链（作为 ReasoningPart 入列 history，2026-11-28 重构） */
    private String reasoning = "";
    private List<ChatOrchestrator.AccToolCall> toolCalls = List.of();
    /** 本轮已收工具结果（含 ask 的答案） */
    private List<Message> toolResults = new ArrayList<>();
    /** 执行到第几个工具（ask 挂起后从这里续） */
    private int toolIndex;

    // ── 在飞资源引用（可取消句柄，不是"等待"）──
    private Disposable stream;
    /** 片段帧序号（token/reasoning/tool 帧共用，消息内单调 Q46） */
    private final java.util.concurrent.atomic.AtomicInteger frameSeq =
        new java.util.concurrent.atomic.AtomicInteger(0);

    // ── WAITING_ANSWER 现场 ──
    /** ask 帧 id（WS 关联、闹钟校验） */
    private String askFrameId;
    /** ask 对应的模型 tool_call id（TOOL 消息/归并用，ask-xxx 对不上） */
    private String askCallId;
    private String question;

    // ── Q20 排队（纯数据）──
    private final Deque<Long> pendingUserOrders = new ArrayDeque<>();

    // ── 便捷判断 ──

    public boolean isIdle() {
        return phase == ChatPhase.IDLE;
    }

    public boolean busy() {
        return phase != ChatPhase.IDLE;
    }

    /** 复位（终态/停止后回到空闲，保留 sessionId 供续聊） */
    public void reset() {
        phase = ChatPhase.IDLE;
        history = new ArrayList<>();
        options = null;
        round = 0;
        row = null;
        text = "";
        toolCalls = List.of();
        toolResults = new ArrayList<>();
        toolIndex = 0;
        stream = null;
        askFrameId = null;
        askCallId = null;
        question = null;
    }

    // ── Lombok 风格访问器（手写，避免链式 setter）──

    public ChatPhase getPhase() {
        return phase;
    }

    public void setPhase(ChatPhase phase) {
        this.phase = phase;
    }

    public Long getSessionId() {
        return sessionId;
    }

    public void setSessionId(Long sessionId) {
        this.sessionId = sessionId;
    }

    public Long getUserOrderId() {
        return userOrderId;
    }

    public void setUserOrderId(Long userOrderId) {
        this.userOrderId = userOrderId;
    }

    public List<Message> getHistory() {
        return history;
    }

    public void setHistory(List<Message> history) {
        this.history = history;
    }

    public ChatOptions getOptions() {
        return options;
    }

    public void setOptions(ChatOptions options) {
        this.options = options;
    }

    public int getRound() {
        return round;
    }

    public void setRound(int round) {
        this.round = round;
    }

    public AiMessage getRow() {
        return row;
    }

    public void setRow(AiMessage row) {
        this.row = row;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public String getReasoning() {
        return reasoning;
    }

    public void setReasoning(String reasoning) {
        this.reasoning = reasoning;
    }

    public List<ChatOrchestrator.AccToolCall> getToolCalls() {
        return toolCalls;
    }

    public void setToolCalls(List<ChatOrchestrator.AccToolCall> toolCalls) {
        this.toolCalls = toolCalls;
    }

    public List<Message> getToolResults() {
        return toolResults;
    }

    public void setToolResults(List<Message> toolResults) {
        this.toolResults = toolResults;
    }

    public int getToolIndex() {
        return toolIndex;
    }

    public void setToolIndex(int toolIndex) {
        this.toolIndex = toolIndex;
    }

    public Disposable getStream() {
        return stream;
    }

    public void setStream(Disposable stream) {
        this.stream = stream;
    }

    public String getAskFrameId() {
        return askFrameId;
    }

    public void setAskFrameId(String askFrameId) {
        this.askFrameId = askFrameId;
    }

    public String getAskCallId() {
        return askCallId;
    }

    public void setAskCallId(String askCallId) {
        this.askCallId = askCallId;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public java.util.concurrent.atomic.AtomicInteger getFrameSeq() {
        return frameSeq;
    }

    public Deque<Long> getPendingUserOrders() {
        return pendingUserOrders;
    }
}
