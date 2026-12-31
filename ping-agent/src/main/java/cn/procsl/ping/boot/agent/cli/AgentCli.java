package cn.procsl.ping.boot.agent.cli;

import cn.procsl.ping.boot.agent.session.AgentSession;
import cn.procsl.ping.boot.agent.session.AgentSessionFactory;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import cn.procsl.ping.boot.agent.workspace.Workspace;
import cn.procsl.ping.boot.agent.workspace.WorkspaceRegistry;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.Disposable;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class AgentCli {

    private static final int MAX_APPROVAL_ROUNDS = 32;
    private static final int TITLE_LIMIT = 50;
    private static final String DENY_MESSAGE = "非交互模式默认拒绝工具调用，使用 --auto 自动批准";

    private final AgentSessionFactory agentSessionFactory;
    private final CliSessionStore sessionStore;
    private final WorkspaceRegistry workspaceRegistry;
    private final OpenAiChatProperties chatProperties;
    private final JsonMapper json;

    @org.springframework.beans.factory.annotation.Autowired
    public AgentCli(AgentSessionFactory agentSessionFactory, WorkspaceRegistry workspaceRegistry,
                    OpenAiChatProperties chatProperties, JsonMapper json) {
        this(agentSessionFactory, workspaceRegistry, chatProperties, json, new CliSessionStore());
    }

    AgentCli(AgentSessionFactory agentSessionFactory, WorkspaceRegistry workspaceRegistry,
             OpenAiChatProperties chatProperties, JsonMapper json, CliSessionStore sessionStore) {
        this.agentSessionFactory = agentSessionFactory;
        this.workspaceRegistry = workspaceRegistry;
        this.chatProperties = chatProperties;
        this.json = json;
        this.sessionStore = sessionStore;
    }

    public int execute(String[] args, InputStream stdin, PrintStream out, PrintStream err,
                       boolean stdinTerminal) {
        try {
            CliInvocation invocation = CliParser.parse(args);
            return switch (invocation) {
                case CliInvocation.Help ignored -> {
                    out.print(CliParser.USAGE);
                    out.flush();
                    yield 0;
                }
                case CliInvocation.Run run -> this.executeRun(run.options(), stdin, out, err, stdinTerminal);
            };
        } catch (CliException error) {
            err.println("Error: " + error.getMessage());
            err.println(CliParser.USAGE);
            err.flush();
            return 1;
        } catch (RuntimeException error) {
            err.println("Error: " + messageOf(error));
            err.flush();
            return 1;
        }
    }

    private int executeRun(CliRunOptions options, InputStream stdin, PrintStream out, PrintStream err,
                           boolean stdinTerminal) {
        String message = CliStdin.resolve(stdin, stdinTerminal, options.message());
        Workspace workspace = this.resolveWorkspace(options);
        String sessionId = this.resolveSessionId(options, workspace);
        String title = StringUtils.hasText(options.title()) ? options.title() : deriveTitle(message);
        OpenAiChatOptions model = this.buildModel(options);
        this.sessionStore.remember(workspace.id(), sessionId);
        AgentSession session = this.agentSessionFactory.create(sessionId, workspace, model, title);

        CliEventRenderer renderer = new CliEventRenderer(options.format(), out, err, this.json, sessionId);
        BlockingQueue<CliSignal> queue = new LinkedBlockingQueue<>();
        AtomicReference<Throwable> streamError = new AtomicReference<>();
        Disposable subscription = session.stream().subscribe(
            event -> queue.offer(new CliSignal.Event(event)),
            error -> {
                streamError.set(error);
                queue.offer(new CliSignal.Closed());
            },
            () -> queue.offer(new CliSignal.Closed()));
        Thread cancelHook = new Thread(() -> this.cancelQuietly(session, "收到终止信号"), "ping-agent-cli-cancel");
        Runtime.getRuntime().addShutdownHook(cancelHook);
        boolean failed = false;
        int approvalRounds = 0;
        SessionStreamEvent.Approval pendingApproval = null;
        try {
            session.send(message);
            long deadline = options.timeout() == null ? Long.MAX_VALUE
                : System.nanoTime() + options.timeout().toNanos();
            while (true) {
                CliSignal signal = awaitSignal(queue, options, deadline);
                if (signal == null) {
                    this.cancelQuietly(session, "运行超时");
                    err.println("Error: 运行超时");
                    err.flush();
                    failed = true;
                    break;
                }
                if (signal instanceof CliSignal.Closed) {
                    Throwable error = streamError.get();
                    if (error != null) {
                        err.println("Error: " + messageOf(error));
                        err.flush();
                    }
                    failed = true;
                    break;
                }
                SessionStreamEvent event = ((CliSignal.Event) signal).value();
                renderer.render(event);
                if (event instanceof SessionStreamEvent.Error) {
                    failed = true;
                } else if (event instanceof SessionStreamEvent.Approval approval) {
                    pendingApproval = approval;
                } else if (event instanceof SessionStreamEvent.TurnEnd end
                    && SessionStreamEvent.TurnEnd.WAITING_APPROVAL.equals(end.status())) {
                    if (pendingApproval == null) {
                        err.println("Error: 会话等待审批但缺少审批信息");
                        err.flush();
                        failed = true;
                        break;
                    }
                    if (++approvalRounds > MAX_APPROVAL_ROUNDS) {
                        this.cancelQuietly(session, "审批轮次超限");
                        err.println("Error: 工具审批轮次超过上限");
                        err.flush();
                        failed = true;
                        break;
                    }
                    SessionStreamEvent.Approval approval = pendingApproval;
                    pendingApproval = null;
                    boolean approve = options.autoApprove();
                    if (!approve) {
                        failed = true;
                    }
                    List<ToolCallDecision> decisions = approval.toolCalls().stream()
                        .map(call -> approve
                            ? ToolCallDecision.allow(call.key())
                            : ToolCallDecision.deny(call.key(), DENY_MESSAGE))
                        .toList();
                    session.approve(approval.questionId(), decisions);
                } else if (event instanceof SessionStreamEvent.TurnEnd) {
                    break;
                }
            }
            return failed ? 1 : 0;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            this.cancelQuietly(session, "用户取消");
            return 130;
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(cancelHook);
            } catch (IllegalStateException ignored) {
            }
            subscription.dispose();
            out.flush();
            err.flush();
        }
    }

    private static CliSignal awaitSignal(BlockingQueue<CliSignal> queue, CliRunOptions options,
                                         long deadline) throws InterruptedException {
        if (options.timeout() == null) {
            return queue.take();
        }
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            return null;
        }
        return queue.poll(remaining, TimeUnit.NANOSECONDS);
    }

    private Workspace resolveWorkspace(CliRunOptions options) {
        if (StringUtils.hasText(options.directory())) {
            return Workspace.local(Path.of(options.directory()));
        }
        return this.workspaceRegistry.open(options.workspaceId());
    }

    private String resolveSessionId(CliRunOptions options, Workspace workspace) {
        if (StringUtils.hasText(options.sessionId())) {
            return options.sessionId();
        }
        if (options.continueSession()) {
            return this.sessionStore.latest(workspace.id())
                .orElseThrow(() -> new CliException("当前工作区没有可继续的会话"));
        }
        return "ses_" + UUID.randomUUID().toString().replace("-", "");
    }

    private OpenAiChatOptions buildModel(CliRunOptions options) {
        OpenAiChatOptions.Builder builder = this.chatProperties.toOptions().mutate();
        if (StringUtils.hasText(options.model())) {
            builder.model(options.model());
        }
        if (StringUtils.hasText(options.reasoningEffort())) {
            builder.reasoningEffort(options.reasoningEffort());
        }
        return builder.build();
    }

    private void cancelQuietly(AgentSession session, String reason) {
        try {
            session.cancel(reason);
        } catch (RuntimeException ignored) {
        }
    }

    private static String deriveTitle(String message) {
        String normalized = message.strip().replaceAll("\\s+", " ");
        return normalized.length() <= TITLE_LIMIT ? normalized : normalized.substring(0, TITLE_LIMIT);
    }

    private static String messageOf(Throwable error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private sealed interface CliSignal {

        record Event(SessionStreamEvent value) implements CliSignal {
        }

        record Closed() implements CliSignal {
        }
    }
}
