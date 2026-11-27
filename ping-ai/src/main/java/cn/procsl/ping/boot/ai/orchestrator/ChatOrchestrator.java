package cn.procsl.ping.boot.ai.orchestrator;

import cn.procsl.ping.boot.ai.channel.ChannelRegistry;
import cn.procsl.ping.boot.ai.channel.WsFrames.DoneFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.ErrorFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.MessageEnvelope;
import cn.procsl.ping.boot.ai.channel.WsFrames.MessageFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.QueuedFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.ReasoningFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.ResumedByApiFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.TokenFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.ToolEndFrame;
import cn.procsl.ping.boot.ai.channel.WsFrames.ToolStartFrame;
import cn.procsl.ping.boot.ai.config.PingAiProperties;
import cn.procsl.ping.boot.ai.domain.AiMessage;
import cn.procsl.ping.boot.ai.domain.AiSession;
import cn.procsl.ping.boot.ai.domain.repository.AiMessageRepository;
import cn.procsl.ping.boot.ai.service.ConfigService;
import cn.procsl.ping.boot.ai.service.MediaService;
import cn.procsl.ping.boot.ai.service.PromptService;
import cn.procsl.ping.boot.ai.service.SessionService;
import cn.procsl.ping.boot.ai.tools.ToolProvider;
import cn.procsl.ping.boot.jpa.domain.id.SegmentIdentifierGenerator;
import com.openai.models.completions.CompletionUsage;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.MimeType;
import org.springframework.web.socket.WebSocketSession;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 一轮对话的编排（Q20 排队、Q11 工具循环上限、Q26 stop、Q40 断线继续、Q43 边生成边写、Q44 副本）。
 *
 * <p>存储模型（实现约定 13）：每次模型调用产生一条 ASSISTANT 消息——
 * 流式期间 status=running 增量更新，出现 tool_calls 则该条落定为中间消息并继续下一轮，
 * 否则落定为终态；TOOL 结果消息各自成条，保证 OpenAI 上下文可无损重建。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatOrchestrator {

    static final String TYPE_USER = "USER";
    static final String TYPE_ASSISTANT = "ASSISTANT";
    static final String TYPE_TOOL = "TOOL";

    static final String STOP_COMPLETE = "complete";
    static final String STOP_MAX_ROUNDS = "max_rounds";
    static final String STOP_STOPPED = "stopped";
    static final String STOP_ERROR = "error";

    final PingAiProperties properties;
    final PromptService promptService;
    final ConfigService configService;
    final SessionService sessionService;
    final MediaService mediaService;
    final AiMessageRepository messageRepository;
    final SegmentIdentifierGenerator idGenerator;
    final ChatModel chatModel;
    final ToolProvider toolProvider;
    final ChannelRegistry registry;
    final ObjectMapper objectMapper;
    final TransactionTemplate transactionTemplate;

    final ConcurrentMap<Long, SessionExec> execs = new ConcurrentHashMap<>();

    final ExecutorService workers = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ai-chat-worker");
        t.setDaemon(true);
        return t;
    });

    /**
     * 每会话执行状态：单执行流 + 排队（Q20），全内存（Q42）
     */
    static final class SessionExec {

        final Deque<ChatTask> pending = new ArrayDeque<>();
        boolean running;
        final ReentrantLock lock = new ReentrantLock();

        /**
         * 当前流式订阅（stop 取消用）
         */
        volatile Disposable stream;
        volatile java.util.concurrent.CountDownLatch roundLatch;

        /**
         * 当前生成中消息（frame_id 归属，Q46）
         */
        volatile Long currentOrderId;
        final AtomicInteger frameSeq = new AtomicInteger(0);
        volatile boolean stopping;
    }

    /**
     * 一条排队中的用户请求（session 内按到达顺序执行）
     */
    record ChatTask(Long sessionId, Long userOrderId) {
    }

    // ==================== 入口 ====================

    /**
     * 提交用户消息（chat 帧）：先落用户消息并回执，空闲即执行、繁忙则排队（Q20）
     */
    public void chat(Long sessionId, String content, ArrayNode media, WebSocketSession connection) {
        sessionService.requireAlive(sessionId);
        registry.bind(sessionId, connection);

        JsonNode userContent = buildUserContent(content, media);
        AiMessage userRow = saveUserMessage(sessionId, userContent);
        transactionTemplate.executeWithoutResult(s ->
            sessionService.backfillTitleIfAbsent(sessionId, content));
        registry.push(sessionId, messageFrame(userRow, "complete"));

        SessionExec exec = execs.computeIfAbsent(sessionId, k -> new SessionExec());
        boolean startNow;
        int position;
        exec.lock.lock();
        try {
            if (exec.running) {
                exec.pending.add(new ChatTask(sessionId, userRow.getOrderId()));
                position = exec.pending.size();
                startNow = false;
            } else {
                exec.running = true;
                exec.stopping = false;
                startNow = true;
                position = 0;
            }
        } finally {
            exec.lock.unlock();
        }

        if (startNow) {
            workers.submit(() -> runLoop(exec, new ChatTask(sessionId, userRow.getOrderId())));
        } else {
            registry.push(sessionId, QueuedFrame.of(sessionId, position));
        }
    }

    /**
     * 停止生成（stop 帧，Q26）：取消当前执行流，已生成部分入库标 incomplete；
     * 无执行流但有排队时移出队列（实现约定 12）
     */
    public void stop(Long sessionId) {
        SessionExec exec = execs.get(sessionId);
        if (exec == null) {
            registry.push(sessionId, DoneFrame.of(sessionId, STOP_STOPPED));
            return;
        }
        exec.lock.lock();
        try {
            if (exec.running) {
                exec.stopping = true;
                Disposable stream = exec.stream;
                if (stream != null) {
                    stream.dispose();
                }
                java.util.concurrent.CountDownLatch latch = exec.roundLatch;
                if (latch != null) {
                    latch.countDown();
                }
                return;
            }
            if (!exec.pending.isEmpty()) {
                exec.pending.pollLast();
            }
        } finally {
            exec.lock.unlock();
        }
        registry.push(sessionId, DoneFrame.of(sessionId, STOP_STOPPED));
    }

    /**
     * 重连恢复（resume 帧，Q45）：先绑定新连接（保证后续帧可达），
     * 副本在且 orderId 匹配 → 全量重放；否则回 resumed-by-api 由前端走接口
     */
    public void resume(Long sessionId, Long orderId, WebSocketSession connection) {
        registry.bind(sessionId, connection);
        if (!registry.replay(sessionId, orderId)) {
            registry.push(sessionId, ResumedByApiFrame.of(sessionId, orderId));
        }
    }

    // ==================== 执行循环 ====================

    void runLoop(SessionExec exec, ChatTask first) {
        ChatTask task = first;
        try {
            while (task != null) {
                executeOne(exec, task);
                exec.lock.lock();
                try {
                    task = exec.pending.pollFirst();
                    if (task == null) {
                        exec.running = false;
                        exec.stopping = false;
                    }
                } finally {
                    exec.lock.unlock();
                }
            }
        } catch (Throwable t) {
            log.error("会话执行流异常 session={}", task == null ? null : task.sessionId(), t);
            exec.lock.lock();
            try {
                exec.running = false;
                exec.stopping = false;
                exec.pending.clear();
            } finally {
                exec.lock.unlock();
            }
        }
    }

    /**
     * 执行一次用户请求：全量上下文（Q37）+ 工具循环（Q11）直到终态
     */
    void executeOne(SessionExec exec, ChatTask task) {
        Long sessionId = task.sessionId();
        exec.stopping = false;
        try {
            List<Message> history = loadHistory(sessionId, task.userOrderId());
            ChatOptions options = buildOptions();
            int round = 0;

            while (true) {
                if (exec.stopping) {
                    registry.push(sessionId, DoneFrame.of(sessionId, STOP_STOPPED));
                    return;
                }
                if (round >= properties.getMaxRounds()) {
                    registry.push(sessionId, DoneFrame.of(sessionId, STOP_MAX_ROUNDS));
                    return;
                }
                round++;

                AiMessage row = insertRunningRow(sessionId, buildRequestJson(history, options));
                exec.currentOrderId = row.getOrderId();
                exec.frameSeq.set(0);
                registry.startReplica(sessionId, row.getOrderId());
                registry.push(sessionId, messageFrame(row, "running"));

                StreamResult result = streamRound(exec, sessionId, row, history, options);

                if (result.stopped()) {
                    finalizeRow(sessionId, row, result.text(), result.reasoning(), "incomplete",
                        result.usage(), result.response());
                    registry.push(sessionId, DoneFrame.of(sessionId, STOP_STOPPED));
                    return;
                }
                if (result.error() != null) {
                    throw result.error();
                }

                if (result.toolCalls().isEmpty()) {
                    finalizeRow(sessionId, row, result.text(), result.reasoning(), "complete",
                        result.usage(), result.response());
                    registry.push(sessionId, DoneFrame.of(sessionId, STOP_COMPLETE));
                    return;
                }

                // 中间消息落定（tool_calls），继续工具循环
                finalizeRowWithTools(sessionId, row, result.text(), result.reasoning(), result.toolCalls(),
                    result.usage(), result.response());
                history.add(buildAssistantMessage(result.text(), result.toolCalls()));
                history.addAll(runTools(exec, sessionId, row, result.toolCalls()));
            }
        } catch (Throwable e) {
            handleRoundError(exec, sessionId, e);
        } finally {
            registry.endReplica(sessionId);
            exec.stream = null;
            exec.roundLatch = null;
            exec.currentOrderId = null;
        }
    }

    /**
     * 单轮流式：token 推送（50ms 聚合，约定 7）+ 增量入库（Q43）+ 工具调用分片聚合（Q46 防御式合并）
     */
    StreamResult streamRound(SessionExec exec, Long sessionId, AiMessage row,
                             List<Message> history, ChatOptions options) {
        Prompt prompt = new Prompt(history, options);
        Aggregator agg = new Aggregator();
        AtomicReference<Throwable> error = new AtomicReference<>();
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        exec.roundLatch = latch;

        Flux<ChatResponse> flux = chatModel.stream(prompt);
        Disposable stream = flux.subscribe(
            chunk -> onChunk(exec, sessionId, row, agg, chunk),
            err -> {
                error.set(err);
                latch.countDown();
            },
            latch::countDown);
        exec.stream = stream;

        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        flushTokens(exec, sessionId, row, agg, true);
        boolean stopped = exec.stopping && error.get() == null;
        JsonNode response = buildResponseJson(agg);
        if (error.get() != null) {
            return new StreamResult(agg.text.toString(), agg.reasoning.toString(), List.of(), false,
                error.get(), agg.usage, response);
        }
        return new StreamResult(agg.text.toString(), agg.reasoning.toString(),
            new ArrayList<>(agg.tools.values()), stopped, null, agg.usage, response);
    }

    void onChunk(SessionExec exec, Long sessionId, AiMessage row, Aggregator agg, ChatResponse chunk) {
        if (exec.stopping) {
            return;
        }
        if (chunk == null) {
            return;
        }
        // 观测数据（2026-11-27 观测面板）：id/model/usage 在 ChatResponseMetadata——
        // 流末尾的 usage 帧 generations 为空（getResult()==null），必须先于 result 判空抓取
        extractObservability(chunk, agg);
        // 无 result 的普通 chunk（仅含 usage 的末尾帧已被上面处理）跳过
        if (chunk.getResult() == null) {
            return;
        }
        AssistantMessage output = chunk.getResult().getOutput();
        if (output == null) {
            return;
        }
        // 思维链：OpenAiChatModel 把 delta.reasoning_content 放 metadata（key=reasoningContent）
        Object reasoning = output.getMetadata() == null ? null : output.getMetadata().get("reasoningContent");
        if (reasoning instanceof String r && !r.isEmpty()) {
            if (agg.reasoning.length() > 0 && r.startsWith(agg.reasoning.toString())) {
                agg.reasoning.setLength(0);        // 累积覆盖风格
                agg.reasoning.append(r);
            } else {
                agg.reasoning.append(r);           // 分片追加风格
            }
        }
        String text = output.getText();
        if (text != null && !text.isEmpty()) {
            agg.text.append(text);
        }
        if (output.hasToolCalls()) {
            agg.mergeToolCalls(output.getToolCalls());
        }
        long now = System.currentTimeMillis();
        if (now - agg.lastFlushAt >= properties.getTokenFlushIntervalMs()) {
            flushTokens(exec, sessionId, row, agg, false);
        }
    }

    /**
     * 抓取观测数据（2026-11-27 观测面板）。
     * id/model/usage 来自 ChatResponseMetadata；finishReason 来自 Generation metadata
     * （OpenAiChatModel 写入的原始 JsonValue，toString 带引号需剥除）。
     * usage 只认 totalTokens>0——正常 content 帧是 EmptyUsage，末尾 usage 帧才有值。
     */
    void extractObservability(ChatResponse chunk, Aggregator agg) {
        ChatResponseMetadata meta = chunk.getMetadata();
        if (meta != null) {
            if (agg.responseId == null && meta.getId() != null) {
                agg.responseId = meta.getId();
            }
            if (agg.responseModel == null && meta.getModel() != null) {
                agg.responseModel = meta.getModel();
            }
            Usage usage = meta.getUsage();
            if (usage != null && usage.getTotalTokens() != null && usage.getTotalTokens() > 0) {
                agg.usage = usage;
            }
        }
        if (agg.finishReason == null && chunk.getResult() != null
            && chunk.getResult().getOutput() != null) {
            Object value = chunk.getResult().getOutput().getMetadata() == null
                ? null : chunk.getResult().getOutput().getMetadata().get("finishReason");
            if (value != null) {
                String fr = String.valueOf(value);
                agg.finishReason = fr.length() >= 2 && fr.startsWith("\"") && fr.endsWith("\"")
                    ? fr.substring(1, fr.length() - 1) : fr;
            }
        }
    }

    /**
     * 推送积攒的思维链与 token 并按节奏增量入库（version 乐观锁，Q43）。
     * reasoning 与 token 共用 frameSeq——消息内单调递增（Q46），前端统一去重水位。
     */
    void flushTokens(SessionExec exec, Long sessionId, AiMessage row, Aggregator agg, boolean force) {
        int fromReasoning = agg.sentReasoningChars;
        String pendingReasoning = agg.reasoning.substring(fromReasoning);
        if (!pendingReasoning.isEmpty()) {
            int frameId = exec.frameSeq.getAndIncrement();
            registry.push(sessionId, ReasoningFrame.of(sessionId, row.getOrderId(), frameId, pendingReasoning));
            agg.sentReasoningChars = agg.reasoning.length();
        }
        int from = agg.sentChars;
        String pending = agg.text.substring(from);
        if (!pending.isEmpty()) {
            int frameId = exec.frameSeq.getAndIncrement();
            registry.push(sessionId, TokenFrame.of(sessionId, row.getOrderId(), frameId, pending));
            agg.sentChars = agg.text.length();
        }
        long now = System.currentTimeMillis();
        boolean textChanged = agg.text.length() != agg.persistedChars;
        if (force ? textChanged
            : now - agg.lastPersistAt >= 500 && textChanged) {
            updateRunningContent(row.getId(), agg.text.toString(), agg.reasoning.toString());
            agg.persistedChars = agg.text.length();
            agg.lastPersistAt = now;
        }
        agg.lastFlushAt = now;
    }

    /**
     * 工具执行（Q10/Q12：逐个推送 tool_start/tool_end，异常喂回模型不中断）
     */
    List<Message> runTools(SessionExec exec, Long sessionId, AiMessage assistantRow, List<AccToolCall> toolCalls) {
        List<ToolCallback> callbacks = List.of(ToolCallbacks.from(toolProvider.tools().toArray()));
        List<Message> results = new ArrayList<>();
        for (AccToolCall call : toolCalls) {
            int frameId = exec.frameSeq.getAndIncrement();
            registry.push(sessionId, ToolStartFrame.of(sessionId, assistantRow.getOrderId(), frameId,
                call.name(), call.id(), call.arguments()));
            String resultText;
            boolean success = true;
            try {
                ToolCallback callback = callbacks.stream()
                    .filter(c -> c.getToolDefinition().name().equals(call.name()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("工具未注册: " + call.name()));
                resultText = callback.call(call.arguments());
            } catch (Exception e) {
                // Q12：异常信息喂回模型自行处理，不中断对话
                success = false;
                resultText = "工具执行失败: " + e.getMessage();
            }
            registry.push(sessionId, ToolEndFrame.of(sessionId, assistantRow.getOrderId(), frameId,
                call.name(), call.id(), resultText, success));
            AiMessage toolRow = saveToolMessage(sessionId, call.id(), resultText);
            registry.push(sessionId, messageFrame(toolRow, "complete"));
            results.add(ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(call.id(), call.name(), resultText)))
                .build());
        }
        return results;
    }

    // ==================== 错误与终止 ====================

    void handleRoundError(SessionExec exec, Long sessionId, Throwable e) {
        log.warn("对话执行出错 session={}", sessionId, e);
        boolean overflow = isContextOverflow(e);
        String code = overflow ? "CONTEXT_OVERFLOW" : "MODEL_ERROR";
        String message = overflow ? "上下文已超出模型上限，请新建会话" : safeMessage(e);

        Long currentRow = exec.currentOrderId;
        if (currentRow != null) {
            transactionTemplate.executeWithoutResult(s -> {
                AiMessage row = messageRepository.findById(currentRow).orElse(null);
                if (row != null && "running".equals(extractStatus(row.getContent()))) {
                    row.setContent(withStatus(row.getContent(), "incomplete"));
                    messageRepository.save(row);
                }
            });
        }
        registry.push(sessionId, ErrorFrame.of(sessionId, message, code));
        registry.push(sessionId, DoneFrame.of(sessionId, STOP_ERROR));
    }

    static boolean isContextOverflow(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage() == null ? "" : t.getMessage().toLowerCase();
            if (msg.contains("context_length_exceeded")
                || msg.contains("maximum context")
                || msg.contains("context window")
                || msg.contains("too many tokens")
                || msg.contains("上下文")) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    static String safeMessage(Throwable e) {
        String msg = e.getMessage();
        return msg == null || msg.isBlank() ? "模型服务调用失败" : msg;
    }

    // ==================== 消息落库 ====================

    /**
     * content 序列化（受检异常在 lambda 外消化——事务回调不声明受检异常）。
     * 序列化失败属编程错误，直接转运行时异常。
     */
    String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException e) {
            throw new IllegalStateException("消息 content 序列化失败", e);
        }
    }

    AiMessage saveUserMessage(Long sessionId, JsonNode content) {
        String json = toJson(content);
        return transactionTemplate.execute(s -> {
            AiMessage row = newRow(sessionId, TYPE_USER);
            row.setContent(json);
            return messageRepository.save(row);
        });
    }

    AiMessage saveToolMessage(Long sessionId, String toolCallId, String result) {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("role", "tool");
        content.put("tool_call_id", toolCallId);
        content.put("content", result);
        String json = toJson(content);
        return transactionTemplate.execute(s -> {
            AiMessage row = newRow(sessionId, TYPE_TOOL);
            row.setContent(json);
            return messageRepository.save(row);
        });
    }

    /**
     * 插入 running 占位行（request_data 为本轮原始请求 JSON，观测面板用，2026-11-27）
     */
    AiMessage insertRunningRow(Long sessionId, String requestData) {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("role", "assistant");
        content.put("content", "");
        content.put("status", "running");
        String json = toJson(content);
        return transactionTemplate.execute(s -> {
            AiMessage row = newRow(sessionId, TYPE_ASSISTANT);
            row.setContent(json);
            row.setRequestData(requestData);
            return messageRepository.save(row);
        });
    }

    /**
     * 终态落定（Q43：running → complete/incomplete），随后推 message 终态帧。
     * usage/response 为观测面板数据（2026-11-27），中断/异常时可能为空。
     */
    void finalizeRow(Long sessionId, AiMessage row, String text, String reasoning, String status,
                     Usage usage, JsonNode response) {
        String content = assistantContent(text, reasoning, status, null, usage, response);
        transactionTemplate.executeWithoutResult(s -> {
            AiMessage managed = messageRepository.findById(row.getId()).orElse(row);
            managed.setContent(content);
            messageRepository.save(managed);
            row.setContent(content);
        });
        registry.push(sessionId, messageFrame(row, status));
    }

    /**
     * 中间消息落定（含 tool_calls，status=complete）
     */
    void finalizeRowWithTools(Long sessionId, AiMessage row, String text, String reasoning,
                              List<AccToolCall> toolCalls, Usage usage, JsonNode response) {
        String content = assistantContent(text, reasoning, "complete", toolCalls, usage, response);
        transactionTemplate.executeWithoutResult(s -> {
            AiMessage managed = messageRepository.findById(row.getId()).orElse(row);
            managed.setContent(content);
            messageRepository.save(managed);
            row.setContent(content);
        });
        registry.push(sessionId, messageFrame(row, "complete"));
    }

    void updateRunningContent(Long rowId, String text, String reasoning) {
        try {
            // 流中增量：usage/response 终态才有，此处不带（2026-11-27）
            String json = assistantContent(text, reasoning, "running", null, null, null);
            transactionTemplate.executeWithoutResult(s -> {
                AiMessage managed = messageRepository.findById(rowId).orElse(null);
                if (managed == null) {
                    return;
                }
                managed.setContent(json);
                messageRepository.save(managed);
            });
        } catch (Exception e) {
            // 乐观锁冲突或断线竞态：丢弃本次增量，终态落定时以全量覆盖
            log.debug("增量入库失败（忽略，终态覆盖）: {}", e.getMessage());
        }
    }

    AiMessage newRow(Long sessionId, String messageType) {
        AiMessage row = new AiMessage();
        row.setSessionId(sessionId);
        row.setOrderId(idGenerator.nextId("ai_message_" + sessionId));
        row.setMessageType(messageType);
        row.setVersion(0);
        row.setCreateDate(LocalDateTime.now());
        return row;
    }

    // ==================== 上下文构建（Q37 全量历史） ====================

    List<Message> loadHistory(Long sessionId, Long upToOrderId) {
        return transactionTemplate.execute(s -> {
            List<AiMessage> rows = messageRepository.findAll(
                (root, query, cb) -> {
                    query.where(cb.equal(root.get("sessionId"), sessionId),
                        cb.lessThanOrEqualTo(root.get("orderId"), upToOrderId));
                    query.orderBy(cb.asc(root.get("orderId")));
                    return null;
                });
            List<Message> messages = new ArrayList<>();
            messages.add(new SystemMessage(promptService.defaultPrompt("chat")));
            Map<String, String> toolNames = new java.util.HashMap<>();
            for (AiMessage row : rows) {
                try {
                    JsonNode content = objectMapper.readTree(row.getContent());
                    switch (row.getMessageType()) {
                        case TYPE_ASSISTANT -> {
                            List<AccToolCall> calls = readToolCalls(content);
                            calls.forEach(c -> toolNames.put(c.id(), c.name()));
                            messages.add(buildAssistantMessage(content.path("content").asText(""), calls));
                        }
                        case TYPE_TOOL -> {
                            String id = content.path("tool_call_id").asText("");
                            String name = toolNames.getOrDefault(id, "");
                            messages.add(ToolResponseMessage.builder()
                                .responses(List.of(new ToolResponseMessage.ToolResponse(
                                    id, name, content.path("content").asText(""))))
                                .build());
                        }
                        default -> messages.add(buildUserMessage(content));
                    }
                } catch (Exception e) {
                    log.warn("历史消息解析失败跳过 orderId={}: {}", row.getOrderId(), e.getMessage());
                }
            }
            return messages;
        });
    }

    Message buildUserMessage(JsonNode content) {
        JsonNode contentNode = content.get("content");
        if (contentNode != null && contentNode.isArray()) {
            StringBuilder text = new StringBuilder();
            List<Media> medias = new ArrayList<>();
            for (JsonNode part : contentNode) {
                String type = part.path("type").asText("");
                if ("text".equals(type)) {
                    text.append(part.path("text").asText(""));
                } else if ("image_url".equals(type) || "audio_url".equals(type)) {
                    String key = "image_url".equals(type) ? "image_url" : "audio_url";
                    String url = part.path(key).path("url").asText("");
                    if (!url.isEmpty()) {
                        medias.add(toMedia(url, "image_url".equals(type)));
                    }
                }
            }
            return UserMessage.builder().text(text.toString()).media(medias).build();
        }
        return new UserMessage(contentNode == null ? "" : contentNode.asText(""));
    }

    /**
     * 库内真实路径 → Spring AI Media（Q31 无损还原）
     */
    Media toMedia(String realPath, boolean image) {
        return Media.builder()
            .mimeType(MimeType.valueOf(mimeOf(realPath, image ? "image/png" : "audio/mpeg")))
            .data(java.nio.file.Path.of(realPath).toUri())
            .build();
    }

    static String mimeOf(String path, String fallback) {
        String suffix = path.substring(path.lastIndexOf('.') + 1).toLowerCase();
        return switch (suffix) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "mp3" -> "audio/mpeg";
            case "wav" -> "audio/wav";
            case "ogg" -> "audio/ogg";
            default -> fallback;
        };
    }

    Message buildAssistantMessage(String text, List<AccToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return new AssistantMessage(text == null ? "" : text);
        }
        List<AssistantMessage.ToolCall> calls = toolCalls.stream()
            .map(c -> new AssistantMessage.ToolCall(c.id(), "function", c.name(), c.arguments()))
            .toList();
        return AssistantMessage.builder()
            .content(text == null ? "" : text)
            .toolCalls(calls)
            .build();
    }

    List<AccToolCall> readToolCalls(JsonNode content) {
        List<AccToolCall> calls = new ArrayList<>();
        JsonNode array = content.path("tool_calls");
        if (!array.isArray()) {
            return calls;
        }
        for (JsonNode item : array) {
            calls.add(new AccToolCall(
                item.path("id").asText(""),
                item.path("function").path("name").asText(""),
                item.path("function").path("arguments").asText("")));
        }
        return calls;
    }

    // ==================== 帧与内容构造 ====================

    JsonNode buildUserContent(String content, ArrayNode media) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("role", "user");
        if (media == null || media.isEmpty()) {
            root.put("content", content == null ? "" : content);
            return root;
        }
        ArrayNode parts = root.putArray("content");
        ObjectNode textPart = parts.addObject();
        textPart.put("type", "text");
        textPart.put("text", content == null ? "" : content);
        parts.addAll(mediaService.toStorageParts(media));
        return root;
    }

    MessageFrame messageFrame(AiMessage row, String status) {
        String outbound = mediaService.encryptContentUrls(row.getContent());
        return MessageFrame.of(row.getSessionId(),
            new MessageEnvelope(row.getOrderId(), row.getMessageType(), status, outbound,
                row.getCreateDate(), row.getRequestData()));
    }

    /**
     * assistant content JSON（OpenAI 格式 + status，Q59）。
     * reasoning 非空时写 {@code reasoning_content}（DeepSeek 社区事实标准，2026-11-27 补充）；
     * usage/response 为观测面板数据（2026-11-27），空则不写。
     */
    String assistantContent(String text, String reasoning, String status, List<AccToolCall> toolCalls,
                            Usage usage, JsonNode response) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("role", "assistant");
            root.put("content", text == null ? "" : text);
            root.put("status", status);
            if (reasoning != null && !reasoning.isEmpty()) {
                root.put("reasoning_content", reasoning);
            }
            if (toolCalls != null && !toolCalls.isEmpty()) {
                ArrayNode array = root.putArray("tool_calls");
                for (AccToolCall call : toolCalls) {
                    ObjectNode item = array.addObject();
                    item.put("id", call.id());
                    item.put("type", "function");
                    ObjectNode fn = item.putObject("function");
                    fn.put("name", call.name());
                    fn.put("arguments", call.arguments());
                }
            }
            if (usage != null) {
                root.set("usage", usageJson(usage));
            }
            if (response != null) {
                root.set("response", response);
            }
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("assistant content 构造失败", e);
        }
    }

    String extractStatus(String content) {
        try {
            String status = objectMapper.readTree(content).path("status").asText("");
            return status.isEmpty() ? "complete" : status;
        } catch (Exception e) {
            return "complete";
        }
    }

    // ==================== 观测面板数据（2026-11-27） ====================

    /**
     * 本轮原始请求 JSON（OpenAI 兼容格式）：model + stream + messages + tools。
     * media 出站即加密（面板直接展示，不落真实路径）；构造失败返回 null（不影响对话）。
     */
    String buildRequestJson(List<Message> history, ChatOptions options) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            String model = options instanceof OpenAiChatOptions o ? o.getModel() : null;
            root.put("model", model == null ? "" : model);
            root.put("stream", true);
            ArrayNode messages = root.putArray("messages");
            for (Message m : history) {
                appendRequestMessage(messages, m);
            }
            ArrayNode tools = root.putArray("tools");
            for (var cb : ToolCallbacks.from(toolProvider.tools().toArray())) {
                ObjectNode tool = tools.addObject();
                tool.put("type", "function");
                ObjectNode fn = tool.putObject("function");
                fn.put("name", cb.getToolDefinition().name());
                fn.put("description", cb.getToolDefinition().description());
                fn.set("parameters", objectMapper.readTree(cb.getToolDefinition().inputSchema()));
            }
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            log.warn("原始请求 JSON 构造失败（不影响对话）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 单条 Message → OpenAI 请求消息（system / user（含 media parts）/ assistant（含 tool_calls）/ tool）
     */
    void appendRequestMessage(ArrayNode messages, Message m) {
        if (m instanceof ToolResponseMessage tr) {
            for (ToolResponseMessage.ToolResponse r : tr.getResponses()) {
                ObjectNode item = messages.addObject();
                item.put("role", "tool");
                item.put("tool_call_id", r.id());
                item.put("content", r.responseData());
            }
            return;
        }
        ObjectNode item = messages.addObject();
        if (m instanceof UserMessage um && !um.getMedia().isEmpty()) {
            item.put("role", "user");
            ArrayNode parts = item.putArray("content");
            ObjectNode textPart = parts.addObject();
            textPart.put("type", "text");
            textPart.put("text", um.getText());
            for (Media media : um.getMedia()) {
                ObjectNode part = parts.addObject();
                boolean image = String.valueOf(media.getMimeType()).startsWith("image");
                part.put("type", image ? "image_url" : "audio_url");
                ObjectNode holder = part.putObject(image ? "image_url" : "audio_url");
                holder.put("url", mediaOutboundUrl(media));
            }
        } else if (m instanceof AssistantMessage am) {
            item.put("role", "assistant");
            item.put("content", am.getText() == null ? "" : am.getText());
            List<AssistantMessage.ToolCall> calls = am.getToolCalls();
            if (calls != null && !calls.isEmpty()) {
                ArrayNode arr = item.putArray("tool_calls");
                for (AssistantMessage.ToolCall c : calls) {
                    ObjectNode tc = arr.addObject();
                    tc.put("id", c.id());
                    tc.put("type", c.type() == null ? "function" : c.type());
                    ObjectNode fn = tc.putObject("function");
                    fn.put("name", c.name());
                    fn.put("arguments", c.arguments());
                }
            }
        } else {
            item.put("role", m instanceof SystemMessage ? "system" : "user");
            item.put("content", m.getText() == null ? "" : m.getText());
        }
    }

    /**
     * Media → 出站加密 url（构造请求 JSON 时即加密，落库与出站都无真实路径）
     */
    String mediaOutboundUrl(Media media) {
        Object data = media.getData();
        java.nio.file.Path path = data instanceof java.net.URI uri
            ? java.nio.file.Path.of(uri) : java.nio.file.Path.of(String.valueOf(data));
        return mediaService.encryptPath(path.toString());
    }

    /**
     * Usage → 扁平 usage JSON（prompt/completion/total/cached/reasoning，观测面板）
     */
    ObjectNode usageJson(Usage usage) {
        ObjectNode u = objectMapper.createObjectNode();
        if (usage.getPromptTokens() != null) {
            u.put("prompt_tokens", usage.getPromptTokens());
        }
        if (usage.getCompletionTokens() != null) {
            u.put("completion_tokens", usage.getCompletionTokens());
        }
        if (usage.getTotalTokens() != null) {
            u.put("total_tokens", usage.getTotalTokens());
        }
        if (usage.getCacheReadInputTokens() != null) {
            u.put("cached_tokens", usage.getCacheReadInputTokens());
        }
        if (usage.getNativeUsage() instanceof CompletionUsage nativeUsage) {
            nativeUsage.completionTokensDetails()
                .flatMap(d -> d.reasoningTokens())
                .ifPresent(rt -> u.put("reasoning_tokens", rt.longValue()));
        }
        return u;
    }

    /**
     * 聚合结果 → 原始响应 JSON（OpenAI 兼容：id/model/choices/usage，观测面板）
     */
    JsonNode buildResponseJson(Aggregator agg) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            if (agg.responseId != null) {
                root.put("id", agg.responseId);
            }
            root.put("model", agg.responseModel == null ? "" : agg.responseModel);
            ObjectNode choice = root.putArray("choices").addObject();
            choice.put("index", 0);
            ObjectNode message = choice.putObject("message");
            message.put("role", "assistant");
            message.put("content", agg.text.toString());
            if (!agg.reasoning.isEmpty()) {
                message.put("reasoning_content", agg.reasoning.toString());
            }
            if (!agg.tools.isEmpty()) {
                ArrayNode arr = message.putArray("tool_calls");
                for (AccToolCall call : agg.tools.values()) {
                    ObjectNode tc = arr.addObject();
                    tc.put("id", call.id());
                    tc.put("type", "function");
                    ObjectNode fn = tc.putObject("function");
                    fn.put("name", call.name());
                    fn.put("arguments", call.arguments());
                }
            }
            // finish_reason：metadata 值可能为 SDK 未知枚举（toString=_UNKNOWN），
            // 此时按聚合结果推断——有 tool_calls 即 tool_calls，否则 stop
            String finish = agg.finishReason;
            if (finish == null || finish.isEmpty() || "_UNKNOWN".equals(finish)) {
                finish = agg.tools.isEmpty() ? "stop" : "tool_calls";
            }
            choice.put("finish_reason", finish);
            if (agg.usage != null) {
                root.set("usage", usageJson(agg.usage));
            }
            return root;
        } catch (Exception e) {
            log.warn("原始响应 JSON 构造失败（不影响对话）: {}", e.getMessage());
            return null;
        }
    }

    String withStatus(String content, String status) {
        try {
            ((ObjectNode) objectMapper.readTree(content)).put("status", status);
            return objectMapper.writeValueAsString(objectMapper.readTree(content));
        } catch (Exception e) {
            return content;
        }
    }

    /**
     * 每轮基于模型默认项（自动配置的 model 等）变异出带工具回调的 options——
     * OpenAiChatModel 内部强转 OpenAiChatOptions，不能用通用 DefaultToolCallingChatOptions。
     * 模型取 config 当前值（ai_config 覆盖 properties 缺省，2026-11-27 config REST）。
     */
    ChatOptions buildOptions() {
        List<ToolCallback> callbacks = List.of(ToolCallbacks.from(toolProvider.tools().toArray()));
        OpenAiChatOptions base = (OpenAiChatOptions) chatModel.getDefaultOptions();
        OpenAiChatOptions.Builder builder = base.mutate().toolCallbacks(callbacks);
        String model = configService.currentModel();
        if (model != null && !model.isBlank()) {
            builder.model(model);
        }
        return builder.build();
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    // ==================== 聚合器 ====================

    /**
     * 单轮聚合：文本增量 + 工具调用分片合并。
     * 兼容「分片追加」与「累积覆盖」两种流式风格（分片以 startsWith 判定）。
     */
    static final class Aggregator {

        final StringBuilder text = new StringBuilder();
        /** 思维链增量（DeepSeek 风格 reasoning_content，2026-11-27 补充） */
        final StringBuilder reasoning = new StringBuilder();
        final TreeMap<Integer, AccToolCall> tools = new TreeMap<>();
        int sentChars;
        int sentReasoningChars;
        int persistedChars;
        long lastFlushAt = System.currentTimeMillis();
        long lastPersistAt = System.currentTimeMillis();

        /** 观测数据（2026-11-27 观测面板）：响应 id / 模型 / 结束原因 */
        volatile String responseId;
        volatile String responseModel;
        volatile String finishReason;
        /** 本轮 usage（流末尾帧携带，generations 为空但 metadata 有值） */
        volatile Usage usage;

        void mergeToolCalls(List<AssistantMessage.ToolCall> calls) {
            int index = 0;
            for (AssistantMessage.ToolCall call : calls) {
                AccToolCall existing = tools.get(index);
                if (existing == null) {
                    tools.put(index, new AccToolCall(call.id(), call.name(), call.arguments()));
                } else {
                    tools.put(index, existing.merge(call.id(), call.name(), call.arguments()));
                }
                index++;
            }
        }
    }

    /**
     * 一条工具调用（Q46：tool_call_id 关联 tool_start/tool_end 与 content.tool_calls）
     */
    record AccToolCall(String id, String name, String arguments) {

        AccToolCall merge(String newId, String newName, String newArgs) {
            String id2 = (id == null || id.isEmpty()) ? newId : id;
            String name2 = (name == null || name.isEmpty()) ? newName : name;
            String args2;
            if (arguments == null || arguments.isEmpty()) {
                args2 = newArgs == null ? "" : newArgs;
            } else if (newArgs == null || newArgs.isEmpty()) {
                args2 = arguments;
            } else if (newArgs.startsWith(arguments)) {
                args2 = newArgs;
            } else {
                args2 = arguments + newArgs;
            }
            return new AccToolCall(id2, name2, args2);
        }
    }

    /**
     * 单轮流式结果（usage/response 为观测面板数据，2026-11-27）
     */
    record StreamResult(String text, String reasoning, List<AccToolCall> toolCalls, boolean stopped,
                        Throwable error, Usage usage, JsonNode response) {
    }
}
