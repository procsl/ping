package cn.procsl.ping.boot.ai.run;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.permission.PermissionEffect;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionManager.CreateCommand;
import cn.procsl.ping.boot.ai.session.SessionManager.Field;
import cn.procsl.ping.boot.ai.session.SessionManager.Projection;
import cn.procsl.ping.boot.ai.session.SessionManager.SendCommand;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolDecision;
import cn.procsl.ping.boot.ai.session.SessionManager.UpdateCommand;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

@Service
public class AgentRunService {

    public static final String EVENT_STARTED = "run.started";
    public static final String EVENT_FINISHED = "run.finished";

    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_APPROVAL_DENIED = "approval_denied";
    public static final String STATUS_CANCELLED = "cancelled";

    private static final int MAX_APPROVAL_ROUNDS = 32;
    private static final Duration DEFAULT_TURN_TIMEOUT = Duration.ofMinutes(30);
    private static final String AUTO_DENY_MESSAGE =
        "非交互运行未开启 auto，已自动拒绝需要确认的工具调用";

    private final SessionManager sessions;
    private final ToolSettingService toolSettings;
    private final Duration turnTimeout;

    @Autowired
    public AgentRunService(SessionManager sessions, ToolSettingService toolSettings) {
        this(sessions, toolSettings, DEFAULT_TURN_TIMEOUT);
    }

    public AgentRunService(SessionManager sessions, ToolSettingService toolSettings,
                           Duration turnTimeout) {
        this.sessions = Objects.requireNonNull(sessions, "sessions 不能为空");
        this.toolSettings = Objects.requireNonNull(toolSettings, "toolSettings 不能为空");
        this.turnTimeout = Objects.requireNonNull(turnTimeout, "turnTimeout 不能为空");
    }

    public RunResult runBlocking(RunCommand command, Consumer<StreamEvent> listener) {
        return executePrepared(prepare(command), listener);
    }

    public Flux<StreamEvent> runStream(RunCommand command) {
        PreparedRun prepared = prepare(command);
        return Flux.<StreamEvent>push(emitter -> {
            emitter.onCancel(() -> cancelQuietly(prepared.sessionId()));
            Thread.startVirtualThread(() -> {
                try {
                    executePrepared(prepared, event -> {
                        if (!emitter.isCancelled()) {
                            emitter.next(event);
                        }
                    });
                    if (!emitter.isCancelled()) {
                        emitter.complete();
                    }
                } catch (RuntimeException error) {
                    if (!emitter.isCancelled()) {
                        emitter.error(error);
                    }
                }
            });
        });
    }

    public PreparedRun prepare(RunCommand command) {
        if (command == null) {
            throw invalid("运行请求不能为空");
        }
        String sessionId = command.sessionId();
        boolean hasSessionId = sessionId != null && !sessionId.isBlank();
        boolean cont = Boolean.TRUE.equals(command.continueSession());
        boolean fork = Boolean.TRUE.equals(command.fork());
        if (hasSessionId && cont) {
            throw invalid("session_id 与 continue 不能同时使用");
        }
        if (fork && !hasSessionId && !cont) {
            throw invalid("fork 需配合 session_id 或 continue 使用");
        }
        boolean hasText = command.text() != null && !command.text().isBlank();
        boolean hasFiles = !command.fileIds().isEmpty() || !command.modelFileIds().isEmpty();
        if (!hasText && !hasFiles) {
            throw invalid("text 和 file_ids 不能同时为空");
        }

        String existingId = null;
        if (hasSessionId) {
            existingId = sessions.get(sessionId.trim(), Projection.RUNTIME).id();
        } else if (cont) {
            existingId = sessions.latest(Boolean.TRUE.equals(command.archived()))
                .map(SessionManager.SessionView::id).orElse(null);
        }

        String targetId;
        String forkedFrom = null;
        boolean created = false;
        if (existingId != null && fork) {
            forkedFrom = existingId;
            targetId = sessions.create(CreateCommand.fork(existingId, null)).id();
            created = true;
        } else if (existingId != null) {
            targetId = existingId;
        } else {
            targetId = sessions.create(new CreateCommand(command.title(), command.agentId(), null,
                command.modelId(), command.modelName(), null, null, null, null, command.archived())).id();
            created = true;
        }
        if (command.workspaceId() != null && !command.workspaceId().isBlank()) {
            String bound = sessions.get(targetId, Projection.RUNTIME).workspaceId();
            if (!command.workspaceId().trim().equals(bound)) {
                throw invalid("已有会话不能切换 workspace_id");
            }
        }
        applyRunConfig(targetId, command);
        return new PreparedRun(targetId, command, created, forkedFrom);
    }

    private void applyRunConfig(String sessionId, RunCommand command) {
        EnumSet<Field> provided = EnumSet.noneOf(Field.class);
        if (command.agentId() != null) provided.add(Field.AGENT_ID);
        if (command.modelId() != null) provided.add(Field.MODEL_ID);
        if (command.modelName() != null && !command.modelName().isBlank()) provided.add(Field.MODEL_NAME);
        if (command.archived() != null) provided.add(Field.ARCHIVED);
        if (provided.isEmpty()) {
            return;
        }
        sessions.update(sessionId, new UpdateCommand(provided, null, command.agentId(), command.modelId(),
            command.modelName(), null, null, command.archived(), null, false, null, false));
    }

    private void cancelQuietly(String sessionId) {
        try {
            sessions.update(sessionId, UpdateCommand.cancelAction());
        } catch (RuntimeException ignored) {
        }
    }

    private RunResult executePrepared(PreparedRun prepared, Consumer<StreamEvent> rawListener) {
        Consumer<StreamEvent> listener = rawListener == null ? event -> { } : rawListener;
        RunCommand command = prepared.command();
        String sessionId = prepared.sessionId();
        listener.accept(StreamEvent.of(EVENT_STARTED, payloadMap(
            "session_id", sessionId, "created", prepared.created(), "forked_from", prepared.forkedFrom())));

        StringBuilder textBuffer = new StringBuilder();
        String finishReason = null;
        String errorCode = null;
        String errorMessage = null;
        String status;
        boolean approvalDeniedOnce = false;
        String questionId = null;
        List<ToolDecision> nextDecisions = List.of();

        for (int round = 0; ; round++) {
            RoundCapture capture = new RoundCapture(textBuffer);
            Flux<StreamEvent> turn = round == 0
                ? sessions.send(sessionId, SendCommand.direct(command.text(), command.fileIds(),
                    command.modelFileIds(), command.permissions()))
                : sessions.send(sessionId, SendCommand.approve(questionId, nextDecisions, command.permissions()));
            boolean threwSignal = false;
            try {
                turn.doOnNext(event -> {
                    capture.accept(event);
                    listener.accept(event);
                }).blockLast(turnTimeout);
            } catch (RuntimeException error) {
                threwSignal = true;
                ServiceException serviceError = SessionManager.toServiceException(error, sessionId);
                errorCode = serviceError == null || serviceError.getCode() == null
                    ? "AGENT_ERROR" : serviceError.getCode();
                errorMessage = serviceError == null || serviceError.getMessage() == null
                    ? "执行失败" : serviceError.getMessage();
            }

            if (errorCode == null && capture.errorEvent != null) {
                errorCode = textOf(capture.errorEvent.payload().get("code"), "AGENT_ERROR");
                errorMessage = textOf(capture.errorEvent.payload().get("message"), "执行失败");
            }
            if (errorCode != null) {
                if (threwSignal) {
                    listener.accept(StreamEvent.of(EventMapper.ERROR, payloadMap(
                        "code", errorCode, "message", errorMessage)));
                }
                status = STATUS_FAILED;
                break;
            }
            if (capture.questionId != null) {
                if (round + 1 >= MAX_APPROVAL_ROUNDS) {
                    status = STATUS_FAILED;
                    errorCode = "APPROVAL_LOOP_LIMIT";
                    errorMessage = "自动审批轮数超过上限: " + MAX_APPROVAL_ROUNDS;
                    break;
                }
                questionId = capture.questionId;
                nextDecisions = decisionsFor(capture.approvalCalls, command, sessionId);
                if (nextDecisions.isEmpty()) {
                    status = STATUS_FAILED;
                    errorCode = "APPROVAL_EMPTY";
                    errorMessage = "审批事件缺少待决定工具调用";
                    break;
                }
                for (ToolDecision decision : nextDecisions) {
                    if (!decision.approved()) {
                        approvalDeniedOnce = true;
                    }
                }
                continue;
            }
            if (capture.doneReason != null) {
                finishReason = capture.doneReason;
                status = approvalDeniedOnce ? STATUS_APPROVAL_DENIED : STATUS_COMPLETED;
                break;
            }
            status = approvalDeniedOnce ? STATUS_APPROVAL_DENIED : STATUS_CANCELLED;
            errorCode = "TURN_INCOMPLETE";
            errorMessage = "回合未正常结束（可能被取消）";
            break;
        }

        RunResult result = new RunResult(sessionId, prepared.created(), prepared.forkedFrom(),
            status, textBuffer.toString(), finishReason, errorCode, errorMessage);
        listener.accept(StreamEvent.of(EVENT_FINISHED, payloadMap(
            "session_id", result.sessionId(), "status", result.status(), "text", result.text(),
            "finish_reason", result.finishReason(), "error_code", result.errorCode(),
            "error_message", result.errorMessage())));
        return result;
    }

    private List<ToolDecision> decisionsFor(List<Map<String, Object>> calls,
                                            RunCommand command, String sessionId) {
        ToolPermissionPolicy policy = toolSettings.policyForSession(sessionId,
            command.permissions() == null ? List.of() : command.permissions());
        List<ToolDecision> decisions = new ArrayList<>();
        for (Map<String, Object> call : calls) {
            if (!Boolean.TRUE.equals(call.get("awaiting_decision"))) {
                continue;
            }
            String key = Objects.toString(call.get("key"), "");
            String name = Objects.toString(call.get("name"), "");
            String arguments = Objects.toString(call.get("arguments"), "");
            PermissionEffect effect = policy.effectOf(name, arguments, null);
            if (Boolean.TRUE.equals(command.auto()) && effect != PermissionEffect.DENY) {
                decisions.add(new ToolDecision(key, true, null));
            } else {
                String message = effect == PermissionEffect.DENY
                    ? "权限策略拒绝执行该工具调用" : AUTO_DENY_MESSAGE;
                decisions.add(new ToolDecision(key, false, message));
            }
        }
        return decisions;
    }

    private static String textOf(Object value, String fallback) {
        String text = value == null ? "" : value.toString();
        return text.isBlank() ? fallback : text;
    }

    private static Map<String, Object> payloadMap(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }

    public record RunCommand(String sessionId, Boolean continueSession, Boolean fork,
                             String text, List<String> fileIds, List<String> modelFileIds,
                             Long agentId, Long modelId, String modelName, String title,
                             Boolean archived, Boolean auto, List<PermissionRule> permissions,
                             String workspaceId) {
        public RunCommand {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
            modelFileIds = modelFileIds == null ? List.of() : List.copyOf(modelFileIds);
            permissions = permissions == null ? null : List.copyOf(permissions);
        }

        public RunCommand(String sessionId, Boolean continueSession, Boolean fork, String text,
                          List<String> fileIds, List<String> modelFileIds, Long agentId, Long modelId,
                          String modelName, String title, Boolean archived, Boolean auto,
                          List<PermissionRule> permissions) {
            this(sessionId, continueSession, fork, text, fileIds, modelFileIds, agentId, modelId, modelName,
                title, archived, auto, permissions, null);
        }
    }

    public record PreparedRun(String sessionId, RunCommand command,
                              boolean created, String forkedFrom) {
    }

    public record RunResult(String sessionId, boolean created, String forkedFrom,
                            String status, String text, String finishReason,
                            String errorCode, String errorMessage) {
        public int exitCode() {
            return STATUS_COMPLETED.equals(status) ? 0 : 1;
        }
    }

    private static final class RoundCapture {
        private final StringBuilder textBuffer;
        private String questionId;
        private List<Map<String, Object>> approvalCalls = List.of();
        private String doneReason;
        private StreamEvent errorEvent;

        RoundCapture(StringBuilder textBuffer) {
            this.textBuffer = textBuffer;
        }

        void accept(StreamEvent event) {
            if (event == null) {
                return;
            }
            if (EventMapper.TEXT_DELTA.equals(event.type())) {
                Object value = event.payload().get("text");
                if (value != null) {
                    textBuffer.append(value);
                }
            } else if (EventMapper.DONE.equals(event.type())) {
                doneReason = Objects.toString(event.payload().get("reason"), "stop");
            } else if (EventMapper.ERROR.equals(event.type())) {
                errorEvent = event;
            } else if (EventMapper.APPROVAL_REQUIRED.equals(event.type())) {
                Object qid = event.payload().get("question_id");
                questionId = qid == null ? null : qid.toString();
                Object rawCalls = event.payload().get("tool_calls");
                if (rawCalls instanceof List<?> list) {
                    List<Map<String, Object>> calls = new ArrayList<>();
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> map) {
                            Map<String, Object> row = new LinkedHashMap<>();
                            map.forEach((key, value) -> row.put(String.valueOf(key), value));
                            calls.add(row);
                        }
                    }
                    approvalCalls = calls;
                }
            }
        }
    }
}
