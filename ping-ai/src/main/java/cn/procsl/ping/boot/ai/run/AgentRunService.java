package cn.procsl.ping.boot.ai.run;
import cn.procsl.ping.boot.ai.turn.ToolDecision;

import cn.procsl.ping.boot.ai.session.SessionManager;import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.permission.PermissionEffect;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.PermissionRuleService;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.common.ServiceException;

import org.springframework.ai.session.Session;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** 非交互运行的统一编排核心：会话准备、审批策略决策与回合循环全部收敛在这里。 */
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
    private final PermissionRuleService permissionRules;
    private final Duration turnTimeout;

    @Autowired
    public AgentRunService(SessionManager sessions, PermissionRuleService permissionRules) {
        this(sessions, permissionRules, DEFAULT_TURN_TIMEOUT);
    }

    public AgentRunService(SessionManager sessions, PermissionRuleService permissionRules,
                           Duration turnTimeout) {
        this.sessions = Objects.requireNonNull(sessions, "sessions 不能为空");
        this.permissionRules = Objects.requireNonNull(permissionRules, "permissionRules 不能为空");
        this.turnTimeout = Objects.requireNonNull(turnTimeout, "turnTimeout 不能为空");
    }

    public RunResult runBlocking(RunCommand command, Consumer<StreamEvent> listener) {
        return executePrepared(prepare(command), listener);
    }

    public Flux<StreamEvent> runStream(RunCommand command) {
        PreparedRun prepared = prepare(command);
        return Flux.<StreamEvent>push(emitter -> {
            emitter.onCancel(() -> cancelQuietly(prepared.session().id()));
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

    private void cancelQuietly(String sessionId) {
        try {
            sessions.cancel(sessionId);
        } catch (RuntimeException ignored) {
            // 取消接口在回合已结束或等待审批时会拒绝，无需向上抛出
        }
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

        Session session = null;
        String forkedFrom = null;
        boolean created = false;
        if (hasSessionId) {
            session = sessions.findSession(sessionId.trim());
        } else if (cont) {
            session = sessions.findLatestAgentSession(Boolean.TRUE.equals(command.archived()));
        }

        if (session != null && fork) {
            forkedFrom = session.id();
            session = sessions.fork(session.id());
            created = true;
        } else if (session == null) {
            session = createSessionFor(command);
            created = true;
        }

        String targetId = session.id();
        if (command.permissions() != null && !command.permissions().isEmpty()
                && (!created || Boolean.TRUE.equals(command.fork()))) {
            List<PermissionRule> merged = new ArrayList<>(sessions.sessionPermissionRules(targetId));
            merged.addAll(command.permissions());
            sessions.updatePermissionRules(targetId, merged);
        }
        sessions.updateRunConfig(targetId, command.agentId(), command.modelId(),
            command.modelName(), command.archived());
        return new PreparedRun(sessions.findSession(targetId), command, created, forkedFrom);
    }

    private Session createSessionFor(RunCommand command) {
        Map<String, Object> inherited = new LinkedHashMap<>();
        if (command.modelId() != null) {
            inherited.put(SessionManager.MODEL_ID_METADATA, String.valueOf(command.modelId()));
        }
        if (command.modelName() != null && !command.modelName().isBlank()) {
            inherited.put(SessionManager.MODEL_NAME_METADATA, command.modelName().trim());
        }
        return sessions.createSession(command.title(), command.agentId(), null, inherited,
            command.permissions(), command.archived());
    }

    private RunResult executePrepared(PreparedRun prepared, Consumer<StreamEvent> rawListener) {
        Consumer<StreamEvent> listener = rawListener == null ? event -> { } : rawListener;
        RunCommand command = prepared.command();
        String sessionId = prepared.session().id();
        listener.accept(StreamEvent.of(EVENT_STARTED, payloadMap(
            "session_id", sessionId,
            "created", prepared.created(),
            "forked_from", prepared.forkedFrom())));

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
                ? sessions.chat(sessionId, command.text(), command.fileIds(), command.modelFileIds())
                : sessions.decide(sessionId, questionId, nextDecisions);
            boolean threwSignal = false;
            try {
                turn.doOnNext(event -> {
                    capture.accept(event);
                    listener.accept(event);
                }).blockLast(turnTimeout);
            } catch (RuntimeException error) {
                threwSignal = true;
                ServiceException serviceError = SessionManager.toServiceException(error, sessionId);
                errorCode = serviceError.getCode() == null ? "AGENT_ERROR" : serviceError.getCode();
                errorMessage = serviceError.getMessage() == null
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
            "session_id", result.sessionId(),
            "status", result.status(),
            "text", result.text(),
            "finish_reason", result.finishReason(),
            "error_code", result.errorCode(),
            "error_message", result.errorMessage())));
        return result;
    }

    private List<ToolDecision> decisionsFor(List<Map<String, Object>> calls,
                                                           RunCommand command,
                                                           String sessionId) {
        ToolPermissionPolicy policy = permissionRules.policyForSession(
            sessions.findSession(sessionId), List.of());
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
                             Boolean archived, Boolean auto,
                             List<PermissionRule> permissions) {

        public RunCommand {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
            modelFileIds = modelFileIds == null ? List.of() : List.copyOf(modelFileIds);
            permissions = permissions == null ? null : List.copyOf(permissions);
        }
    }

    public record PreparedRun(Session session, RunCommand command,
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
                            for (Map.Entry<?, ?> entry : map.entrySet()) {
                                row.put(String.valueOf(entry.getKey()), entry.getValue());
                            }
                            calls.add(row);
                        }
                    }
                    approvalCalls = calls;
                }
            }
        }
    }
}
