package cn.procsl.ping.boot.ai.orchestrator;

import cn.procsl.ping.boot.ai.channel.ChannelRegistry;
import cn.procsl.ping.boot.ai.channel.WsFrames.AskFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.DoneFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.ErrorFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.QueuedFrame;
import cn.procsl.ping.boot.ai.config.PingAiProperties;
import cn.procsl.ping.boot.ai.tools.AskUserTool;
import cn.procsl.ping.boot.ai.domain.AiMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 对话运行时（2026-11-27 状态机重构）：<b>事件分发 + 动作执行</b>。
 *
 * <p>结构：事件（WS 帧/模型回调/工具完成/闹钟）→ {@link ChatStateMachine#on}
 * （纯状态转变，短临界区串行）→ 动作序列 → 本类执行副作用（发帧/落库/订阅模型/
 * 执行工具/闹钟）。<b>没有工作线程池</b>：事件处理跑在投递它的线程上（WS 线程、
 * 模型回调线程），处理完即返回；等待用户回答只是状态数据 + 一个闹钟。</p>
 *
 * <p>落库/构帧/历史装载/流订阅等辅助沿用 {@link ChatOrchestrator}（保留其
 * 数据访问与帧构造能力，循环已由状态机取代）。</p>
 */
@Slf4j
@Component
public class ChatRuntime {

    final ChatOrchestrator helpers;
    final ChatStateMachine machine;
    final ChannelRegistry registry;
    final PingAiProperties properties;

    /** sessionId → 状态机状态（每会话一份，短临界区串行化事件） */
    final ConcurrentMap<Long, ChatState> states = new ConcurrentHashMap<>();

    /** sessionId → ask 闹钟（等待超时兜底，非执行体） */
    final ConcurrentMap<Long, ScheduledFuture<?>> askTimers = new ConcurrentHashMap<>();

    final ScheduledExecutorService clocks = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ai-state-clock");
        t.setDaemon(true);
        return t;
    });

    public ChatRuntime(ChatOrchestrator helpers, ChannelRegistry registry,
                       PingAiProperties properties, ObjectMapper objectMapper) {
        this.helpers = helpers;
        this.registry = registry;
        this.properties = properties;
        this.machine = new ChatStateMachine(properties, objectMapper);
    }

    // ==================== 事件入口（WS 线程投递） ====================

    /**
     * 用户消息（chat 帧）：落用户消息 + 回执（快 IO），随后推进状态机
     */
    public void chat(Long sessionId, String content, ArrayNode media, WebSocketSession connection) {
        helpers.sessionService.requireAlive(sessionId);
        registry.bind(sessionId, connection);
        JsonNode userContent = helpers.buildUserContent(content, media);
        AiMessage userRow = helpers.saveUserMessage(sessionId, userContent);
        helpers.transactionTemplate.executeWithoutResult(
            tx -> helpers.sessionService.backfillTitleIfAbsent(sessionId, content));
        registry.push(sessionId, helpers.messageFrame(userRow, "complete"));
        dispatch(sessionId, new ChatEvent.UserMessage(userRow.getOrderId()));
    }

    /**
     * 用户回答 ask_user（answer 帧）
     */
    public boolean answer(Long sessionId, String askFrameId, String text) {
        return dispatch(sessionId, new ChatEvent.Answer(askFrameId, text));
    }

    /**
     * 停止（stop 帧）
     */
    public void stop(Long sessionId) {
        dispatch(sessionId, new ChatEvent.Stop());
    }

    /**
     * 重连恢复（resume 帧，Q45）：绑定新连接 → 副本重放或转接口
     */
    public void resume(Long sessionId, Long orderId, WebSocketSession connection) {
        registry.bind(sessionId, connection);
        if (!registry.replay(sessionId, orderId)) {
            registry.push(sessionId, cn.procsl.ping.boot.ai.channel.WsFrames.ResumedByApiFrame.of(sessionId, orderId));
        }
    }

    // ==================== 事件分发 ====================

    /**
     * 推进状态机一格：状态转变在短临界区串行（纯数据、快），
     * 副作用在临界区外顺序执行。返回是否有动作产出。
     */
    public boolean dispatch(Long sessionId, ChatEvent event) {
        ChatState state = states.computeIfAbsent(sessionId, k -> new ChatState());
        List<ChatAction> actions;
        synchronized (state) {
            state.setSessionId(sessionId);
            actions = machine.on(state, event);
        }
        for (ChatAction action : actions) {
            try {
                execute(sessionId, state, action);
            } catch (Throwable t) {
                log.error("动作执行异常 session={} action={}", sessionId, action, t);
                helpers.handleRoundError(state, sessionId, t);
                state.reset();
                drainPending(sessionId, state);
                return true;
            }
        }
        return !actions.isEmpty();
    }

    // ==================== 动作执行（副作用） ====================

    void execute(Long sessionId, ChatState s, ChatAction action) {
        switch (action) {
            case ChatAction.LoadContext c -> {
                s.setHistory(helpers.loadHistory(sessionId, c.userOrderId()));
                s.setOptions(helpers.buildOptions());
            }
            case ChatAction.StartRound ignored -> startRound(sessionId, s);
            case ChatAction.FinishRound f -> finishRound(sessionId, s, f.result());
            case ChatAction.FailRound f -> failRound(sessionId, s, f.result());
            case ChatAction.CommitAssistantWithTools c -> helpers.finalizeRowWithTools(
                sessionId, s.getRow(), c.result().text(), c.result().reasoning(),
                c.result().toolCalls(), c.result().usage(), c.result().response());
            case ChatAction.Enqueue e ->
                registry.push(sessionId, QueuedFrame.of(sessionId, e.position()));
            case ChatAction.PersistAskAnswer p -> persistAskAnswer(sessionId, s, p);
            case ChatAction.RunTool r -> runTool(sessionId, s, r.call());
            case ChatAction.PushAsk p -> pushAsk(sessionId, s, p);
            case ChatAction.CancelAskTimer ignored -> cancelAskTimer(sessionId);
            case ChatAction.End e -> end(sessionId, s, e.stopReason());
            case ChatAction.Abort ignored -> abort(sessionId, s);
        }
    }

    /** 开一轮：插 running 行 → 占位帧 → 订阅模型流（订阅即返回，回调驱动） */
    private void startRound(Long sessionId, ChatState s) {
        s.setRound(s.getRound() + 1);
        s.getFrameSeq().set(0);
        AiMessage row = helpers.insertRunningRow(sessionId,
            helpers.buildRequestJson(s.getHistory(), s.getOptions()));
        s.setRow(row);
        registry.startReplica(sessionId, row.getOrderId());
        registry.push(sessionId, helpers.messageFrame(row, "running"));
        s.setPhase(ChatPhase.CALLING_MODEL);
        helpers.subscribeRound(s, result -> dispatch(sessionId, new ChatEvent.ModelResult(result)));
    }

    /** 终态：落库 + 终态帧 + done + 复位续排队 */
    private void finishRound(Long sessionId, ChatState s, ChatOrchestrator.StreamResult r) {
        helpers.finalizeRow(sessionId, s.getRow(), r.text(), r.reasoning(), "complete",
            r.usage(), r.response());
        registry.push(sessionId, helpers.messageFrame(s.getRow(), "complete"));
        registry.push(sessionId, DoneFrame.of(sessionId, ChatOrchestrator.STOP_COMPLETE));
        s.reset();
        drainPending(sessionId, s);
    }

    /** 失败/中断轮：按 stopped/error 分支收尾 */
    private void failRound(Long sessionId, ChatState s, ChatOrchestrator.StreamResult r) {
        if (r.stopped()) {
            helpers.finalizeRow(sessionId, s.getRow(), r.text(), r.reasoning(), "incomplete",
                r.usage(), r.response());
            registry.push(sessionId, DoneFrame.of(sessionId, ChatOrchestrator.STOP_STOPPED));
        } else {
            helpers.handleRoundError(s, sessionId, r.error());
        }
        s.reset();
        drainPending(sessionId, s);
    }

    /**
     * ask_user 回答落库（TOOL 消息）+ tool_end 帧——历史可回看问答。
     * tool_call_id 用模型的 call id（与 assistant tool_calls 对齐，前端才能归并）。
     */
    private void persistAskAnswer(Long sessionId, ChatState s, ChatAction.PersistAskAnswer p) {
        AiMessage row = s.getRow();
        int frameId = s.getFrameSeq().getAndIncrement();
        registry.push(sessionId, cn.procsl.ping.boot.ai.channel.WsFrames.ToolEndFrame.of(
            sessionId, row.getOrderId(), frameId, AskUserTool.NAME, p.toolCallId(), p.answer(), true));
        AiMessage toolRow = helpers.saveToolMessage(sessionId, p.toolCallId(), p.answer());
        registry.push(sessionId, helpers.messageFrame(toolRow, "complete"));
    }

    /** 执行普通工具（同步、事件线程内完成）→ 派发 ToolFinished 推进状态机 */
    private void runTool(Long sessionId, ChatState s, ChatOrchestrator.AccToolCall call) {
        int frameId = s.getFrameSeq().getAndIncrement();
        AiMessage row = s.getRow();
        registry.push(sessionId, cn.procsl.ping.boot.ai.channel.WsFrames.ToolStartFrame.of(
            sessionId, row.getOrderId(), frameId, call.name(), call.id(), call.arguments()));
        String output;
        boolean success = true;
        try {
            output = helpers.executeTool(call);
        } catch (Exception e) {
            success = false;
            output = "工具执行失败: " + e.getMessage();
        }
        registry.push(sessionId, cn.procsl.ping.boot.ai.channel.WsFrames.ToolEndFrame.of(
            sessionId, row.getOrderId(), frameId, call.name(), call.id(), output, success));
        AiMessage toolRow = helpers.saveToolMessage(sessionId, call.id(), output);
        registry.push(sessionId, helpers.messageFrame(toolRow, "complete"));
        dispatch(sessionId, new ChatEvent.ToolFinished(call, output, success));
    }

    /** 推 ask 帧 + 上闹钟 */
    private void pushAsk(Long sessionId, ChatState s, ChatAction.PushAsk p) {
        registry.push(sessionId, AskFrame.of(sessionId, s.getRow().getOrderId(),
            p.askFrameId(), p.question()));
        ScheduledFuture<?> future = clocks.schedule(
            () -> dispatch(sessionId, new ChatEvent.AskTimeout(p.askFrameId())),
            ChatOrchestrator.ASK_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        askTimers.put(sessionId, future);
    }

    private void cancelAskTimer(Long sessionId) {
        ScheduledFuture<?> future = askTimers.remove(sessionId);
        if (future != null) {
            future.cancel(false);
        }
    }

    /** 正常收尾：done + 复位 + 续排队 */
    private void end(Long sessionId, ChatState s, String stopReason) {
        registry.push(sessionId, DoneFrame.of(sessionId, stopReason));
        s.reset();
        drainPending(sessionId, s);
    }

    /** 停止：取消在飞订阅 + 已生成部分标 incomplete（Q26）+ done + 复位续排队 */
    private void abort(Long sessionId, ChatState s) {
        cancelAskTimer(sessionId);
        var stream = s.getStream();
        if (stream != null) {
            stream.dispose();           // 在飞模型流取消（回调到达时相位已变，自然丢弃）
        }
        // Q26：已生成部分入库标 incomplete（running → incomplete，不覆盖增量内容）
        if (s.getPhase() == ChatPhase.CALLING_MODEL && s.getRow() != null) {
            helpers.markRowIncomplete(sessionId, s.getRow());
        }
        registry.push(sessionId, DoneFrame.of(sessionId, ChatOrchestrator.STOP_STOPPED));
        s.reset();
        drainPending(sessionId, s);
    }

    /** 续排队（Q20：排队是状态里的数据，取一条推进即走） */
    private void drainPending(Long sessionId, ChatState s) {
        Long next = s.getPendingUserOrders().pollFirst();
        if (next != null) {
            dispatch(sessionId, new ChatEvent.UserMessage(next));
        }
    }

    /** 清理（应用停机） */
    public void shutdown() {
        clocks.shutdownNow();
    }
}
