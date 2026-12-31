package cn.procsl.ping.boot.agent.cli;

import cn.procsl.ping.boot.agent.session.SessionRuntime;
import cn.procsl.ping.boot.agent.session.SessionRuntimeRegistry;
import cn.procsl.ping.boot.agent.session.value.SessionCommand;
import cn.procsl.ping.boot.agent.session.value.SessionSpecification;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import cn.procsl.ping.boot.agent.workspace.WorkspaceRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentCliTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void streamsTextAndReturnsZero() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(command -> {
            Sinks.Many<SessionStreamEvent> sink = rig.sink;
            sink.tryEmitNext(SessionStreamEvent.Ack.of(command.commandId()));
            sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("你好")));
            sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
        });

        int code = rig.cli.execute(new String[]{"run", "--dir", rig.workspace.toString(), "帮我看看"},
            new ByteArrayInputStream(new byte[0]), rig.out, rig.err, true);

        assertEquals(0, code);
        assertTrue(rig.stdout().contains("你好"));
        SessionSpecification spec = rig.capturedSpecification();
        assertTrue(spec.model().getModel().equals("test-model"));
        assertEquals(rig.workspace.toString(), spec.workspace().displayRoot());
    }

    @Test
    void readsPipedStdinAndAppendsToArgument() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(command -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("ok")));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
        });

        int code = rig.cli.execute(new String[]{"run", "--dir", rig.workspace.toString(), "总结"},
            new ByteArrayInputStream("第一行\n第二行".getBytes(StandardCharsets.UTF_8)),
            rig.out, rig.err, false);

        assertEquals(0, code);
        SessionCommand.Message message = rig.capturedMessage();
        assertEquals("总结\n第一行\n第二行", message.text());
    }

    @Test
    void jsonFormatWritesJsonLines() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(command -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("hi")));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
        });

        int code = rig.cli.execute(new String[]{"run", "--dir", rig.workspace.toString(),
                "--session", rig.sessionId, "--format", "json", "hi"},
            new ByteArrayInputStream(new byte[0]), rig.out, rig.err, true);

        assertEquals(0, code);
        String[] lines = rig.stdout().strip().split("\\R");
        assertEquals(2, lines.length);
        JsonNode first = JSON.readTree(lines[0]);
        assertEquals("llm.text.delta", first.get("type").asString());
        assertEquals(rig.sessionId, first.get("session_id").asString());
        JsonNode second = JSON.readTree(lines[1]);
        assertEquals("session.turn.end", second.get("type").asString());
    }

    @Test
    void autoApprovesToolCallsAndCompletes() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(command -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Approval.of("q-1",
                List.of(new SessionStreamEvent.Approval.Call("call-1", "write", "{}"))));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.waitingApproval());
        });
        doAnswer(invocation -> {
            SessionCommand.Approval approval = invocation.getArgument(0);
            rig.sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("完成")));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
            return null;
        }).when(rig.runtime).submit(any(SessionCommand.Approval.class));

        int code = rig.cli.execute(new String[]{"run", "--dir", rig.workspace.toString(), "--auto", "写文件"},
            new ByteArrayInputStream(new byte[0]), rig.out, rig.err, true);

        assertEquals(0, code);
        assertTrue(rig.stdout().contains("完成"));
        ArgumentCaptor<SessionCommand> captor = ArgumentCaptor.forClass(SessionCommand.class);
        org.mockito.Mockito.verify(rig.runtime, org.mockito.Mockito.atLeast(2)).submit(captor.capture());
        SessionCommand.Approval approval = captor.getAllValues().stream()
            .filter(SessionCommand.Approval.class::isInstance)
            .map(SessionCommand.Approval.class::cast)
            .findFirst().orElseThrow();
        assertTrue(approval.decisions().getFirst().approved());
    }

    @Test
    void rejectsApprovalByDefaultAndReturnsNonZero() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(command -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Approval.of("q-1",
                List.of(new SessionStreamEvent.Approval.Call("call-1", "write", "{}"))));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.waitingApproval());
        });
        doAnswer(invocation -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("已拒绝")));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
            return null;
        }).when(rig.runtime).submit(any(SessionCommand.Approval.class));

        int code = rig.cli.execute(new String[]{"run", "--dir", rig.workspace.toString(), "写文件"},
            new ByteArrayInputStream(new byte[0]), rig.out, rig.err, true);

        assertEquals(1, code);
        ArgumentCaptor<SessionCommand> captor = ArgumentCaptor.forClass(SessionCommand.class);
        org.mockito.Mockito.verify(rig.runtime, org.mockito.Mockito.atLeast(2)).submit(captor.capture());
        SessionCommand.Approval approval = captor.getAllValues().stream()
            .filter(SessionCommand.Approval.class::isInstance)
            .map(SessionCommand.Approval.class::cast)
            .findFirst().orElseThrow();
        assertEquals(false, approval.decisions().getFirst().approved());
    }

    private static final class TestRig {

        final SessionRuntimeRegistry sessionRuntimes = mock(SessionRuntimeRegistry.class);
        final WorkspaceRegistry workspaceRegistry = mock(WorkspaceRegistry.class);
        final SessionRuntime runtime = mock(SessionRuntime.class);
        final OpenAiChatProperties properties = new OpenAiChatProperties();
        final Sinks.Many<SessionStreamEvent> sink = Sinks.many().multicast().onBackpressureBuffer();
        final Path workspace;
        final AgentCli cli;
        final String sessionId = "ses_test";
        final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        final PrintStream out = new PrintStream(this.outBytes, true, StandardCharsets.UTF_8);
        final PrintStream err = new PrintStream(this.errBytes, true, StandardCharsets.UTF_8);

        TestRig() throws Exception {
            this.properties.setModel("test-model");
            this.workspace = Files.createTempDirectory("agent-cli-test");
            this.cli = new AgentCli(this.sessionRuntimes, this.workspaceRegistry, this.properties, JSON);
            when(this.runtime.stream()).thenReturn(this.sink.asFlux());
            when(this.sessionRuntimes.open(anyString(), any(SessionSpecification.class))).thenReturn(this.runtime);
        }

        void answerMessage(java.util.function.Consumer<SessionCommand.Message> handler) {
            doAnswer(invocation -> {
                handler.accept(invocation.getArgument(0));
                return null;
            }).when(this.runtime).submit(any(SessionCommand.Message.class));
        }

        String stdout() {
            return this.outBytes.toString(StandardCharsets.UTF_8);
        }

        String stderr() {
            return this.errBytes.toString(StandardCharsets.UTF_8);
        }

        SessionSpecification capturedSpecification() {
            ArgumentCaptor<SessionSpecification> captor = ArgumentCaptor.forClass(SessionSpecification.class);
            org.mockito.Mockito.verify(this.sessionRuntimes).open(anyString(), captor.capture());
            return captor.getValue();
        }

        SessionCommand.Message capturedMessage() {
            ArgumentCaptor<SessionCommand> captor = ArgumentCaptor.forClass(SessionCommand.class);
            org.mockito.Mockito.verify(this.runtime).submit(captor.capture());
            return captor.getAllValues().stream()
                .filter(SessionCommand.Message.class::isInstance)
                .map(SessionCommand.Message.class::cast)
                .findFirst().orElseThrow();
        }
    }
}
