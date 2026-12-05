package cn.procsl.ping.boot.ai.api;

import lombok.RequiredArgsConstructor;
import cn.procsl.ping.boot.ai.agent.AgentService;
import cn.procsl.ping.boot.jpa.domain.id.SegmentIdentifierGenerator;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 会话管理接口。 */
@RestController
@RequestMapping("/v1/ai/sessions")
@RequiredArgsConstructor
public class SessionController {

    private static final String AGENT_METADATA = "agent";
    private static final String SESSION_ID_SEGMENT = "ai_session";

    private final SessionService sessions;
    private final AgentService agent;
    private final SegmentIdentifierGenerator idGenerator;

    @GetMapping
    public SessionPage list(@RequestParam(defaultValue = "1") int offset,
                            @RequestParam(defaultValue = "20") int limit) {
        int page = Math.max(offset, 1) - 1;
        int size = Math.min(Math.max(limit, 1), 100);

        List<SessionView> all = sessions.findByMetadata(AGENT_METADATA, "true").stream()
            .sorted(Comparator.comparing(Session::createdAt).reversed())
            .map(this::view)
            .toList();

        int from = Math.min(page * size, all.size());
        int to = Math.min(from + size, all.size());
        return new SessionPage(all.size(), all.subList(from, to));
    }

    @PostMapping
    public ResponseEntity<SessionView> create(
        @RequestBody(required = false) CreateSession body) {
        String title = body == null || body.title() == null || body.title().isBlank()
            ? "新会话" : body.title().trim();
        Session session = sessions.create(CreateSessionRequest.builder()
            .id(newSessionId())
            .metadata(Map.of(AGENT_METADATA, "true", "title", title))
            .build());
        return ResponseEntity.status(HttpStatus.CREATED).body(view(session));
    }

    /** 会话 ID 生成点：使用 ping_sequence 表生成的 long id（字符串形式）。 */
    private String newSessionId() {
        return String.valueOf(idGenerator.nextId(SESSION_ID_SEGMENT));
    }

    @GetMapping("/{sessionId}")
    public SessionView get(@PathVariable String sessionId) {
        return view(require(sessionId));
    }

    @DeleteMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String sessionId) {
        require(sessionId);
        sessions.delete(sessionId);
    }

    @GetMapping("/{sessionId}/messages")
    public List<MessageView> messages(@PathVariable String sessionId) {
        require(sessionId);
        return sessions.getActiveMessages(sessionId).stream()
            .map(message -> new MessageView(
                message.getMessageType().getValue(),
                message.getText(),
                reasoning(message),
                toolCalls(message)))
            .toList();
    }

    private static String reasoning(Message message) {
        if (!(message instanceof AssistantMessage assistant)
            || assistant.getReasoning() == null) {
            return null;
        }
        return assistant.getReasoning().stream()
            .map(ReasoningPart::text)
            .filter(Objects::nonNull)
            .collect(Collectors.joining());
    }

    private static List<ToolCallView> toolCalls(Message message) {
        if (!(message instanceof AssistantMessage assistant)) {
            return List.of();
        }
        return assistant.getToolCalls().stream()
            .map(call -> new ToolCallView(call.id(), call.name(), call.arguments()))
            .toList();
    }

    @PostMapping("/{sessionId}/messages")
    public AgentService.AgentResult chat(
        @PathVariable String sessionId,
        @RequestBody ChatRequest request
    ) {
        require(sessionId);
        if (request == null || request.text() == null || request.text().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "text 不能为空");
        }
        return agent.chat(sessionId, request.text());
    }

    private Session require(String sessionId) {
        Session session = sessions.findById(sessionId);
        if (session == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                "会话不存在: " + sessionId);
        }
        return session;
    }

    private SessionView view(Session session) {
        Object title = session.metadata() == null
            ? null : session.metadata().get("title");
        return new SessionView(
            session.id(),
            title == null ? "新会话" : title.toString(),
            session.createdAt(),
            session.expiresAt());
    }

    public record CreateSession(String title) {
    }

    public record ChatRequest(String text) {
    }

    public record SessionView(String id, String title,
                              Instant createdAt, Instant expiresAt) {
    }

    public record SessionPage(long total, List<SessionView> items) {
    }

    public record MessageView(String type, String text, String reasoning,
                              List<ToolCallView> toolCalls) {
    }

    public record ToolCallView(String id, String name, String arguments) {
    }
}
