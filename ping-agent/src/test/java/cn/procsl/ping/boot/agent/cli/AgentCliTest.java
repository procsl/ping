package cn.procsl.ping.boot.agent.cli;

import cn.procsl.ping.boot.agent.model.ModelSelection;
import cn.procsl.ping.boot.agent.session.AgentSession;
import cn.procsl.ping.boot.agent.session.AgentSessionFactory;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import cn.procsl.ping.boot.agent.workspace.Workspace;
import cn.procsl.ping.boot.agent.workspace.WorkspaceRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.model.tool.ToolCallDecision;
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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentCliTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void streamsTextAndReturnsZero() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(text -> {
            Sinks.Many<SessionStreamEvent> sink = rig.sink;
            sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("你好")));
            sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
        });

        int code = rig.cli.execute(new String[]{"run", "--provider", "anthropic", "--dir", rig.workspace.toString(),
                "-m", "test-model", "--reasoning-effort", "high", "帮我看看"},
            new ByteArrayInputStream(new byte[0]), rig.out, rig.err, true);

        assertEquals(0, code);
        assertTrue(rig.stdout().contains("你好"));
        CreateArgs createArgs = rig.capturedCreate();
        assertEquals("anthropic", createArgs.model().provider());
        assertEquals("test-model", createArgs.model().model());
        assertEquals("high", createArgs.model().reasoningEffort());
        assertEquals(rig.workspace.toString(), createArgs.workspace().displayRoot());
    }

    @Test
    void readsPipedStdinAndAppendsToArgument() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(text -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("ok")));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
        });

        int code = rig.cli.execute(new String[]{"run", "--dir", rig.workspace.toString(), "总结"},
            new ByteArrayInputStream("第一行\n第二行".getBytes(StandardCharsets.UTF_8)),
            rig.out, rig.err, false);

        assertEquals(0, code);
        assertEquals("总结\n第一行\n第二行", rig.capturedMessage());
    }

    @Test
    void jsonFormatWritesJsonLines() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(text -> {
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
        rig.answerMessage(text -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Approval.of("q-1",
                List.of(new SessionStreamEvent.Approval.Call("call-1", "write", "{}"))));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.waitingApproval());
        });
        doAnswer(invocation -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("完成")));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
            return null;
        }).when(rig.runtime).approve(anyString(), anyList());

        int code = rig.cli.execute(new String[]{"run", "--dir", rig.workspace.toString(), "--auto", "写文件"},
            new ByteArrayInputStream(new byte[0]), rig.out, rig.err, true);

        assertEquals(0, code);
        assertTrue(rig.stdout().contains("完成"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ToolCallDecision>> captor = ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(rig.runtime, org.mockito.Mockito.atLeastOnce())
            .approve(anyString(), captor.capture());
        assertTrue(captor.getValue().getFirst().allowed());
    }

    @Test
    void rejectsApprovalByDefaultAndReturnsNonZero() throws Exception {
        TestRig rig = new TestRig();
        rig.answerMessage(text -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Approval.of("q-1",
                List.of(new SessionStreamEvent.Approval.Call("call-1", "write", "{}"))));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.waitingApproval());
        });
        doAnswer(invocation -> {
            rig.sink.tryEmitNext(SessionStreamEvent.Delta.of(new AssistantMessage("已拒绝")));
            rig.sink.tryEmitNext(SessionStreamEvent.TurnEnd.completed());
            return null;
        }).when(rig.runtime).approve(anyString(), anyList());

        int code = rig.cli.execute(new String[]{"run", "--dir", rig.workspace.toString(), "写文件"},
            new ByteArrayInputStream(new byte[0]), rig.out, rig.err, true);

        assertEquals(1, code);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ToolCallDecision>> captor = ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(rig.runtime, org.mockito.Mockito.atLeastOnce())
            .approve(anyString(), captor.capture());
        assertEquals(false, captor.getValue().getFirst().allowed());
    }

    private record CreateArgs(Workspace workspace, ModelSelection model, String title) {
    }

    private static final class TestRig {

        final AgentSessionFactory agentSessionFactory = mock(AgentSessionFactory.class);
        final WorkspaceRegistry workspaceRegistry = mock(WorkspaceRegistry.class);
        final AgentSession runtime = mock(AgentSession.class);
        final Sinks.Many<SessionStreamEvent> sink = Sinks.many().multicast().onBackpressureBuffer();
        final Path workspace;
        final AgentCli cli;
        final String sessionId = "ses_test";
        final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        final PrintStream out = new PrintStream(this.outBytes, true, StandardCharsets.UTF_8);
        final PrintStream err = new PrintStream(this.errBytes, true, StandardCharsets.UTF_8);

        TestRig() throws Exception {
            this.workspace = Files.createTempDirectory("agent-cli-test");
            this.cli = new AgentCli(this.agentSessionFactory, this.workspaceRegistry, JSON,
                new CliSessionStore(this.workspace.resolve("cli-session.properties")));
            when(this.runtime.stream()).thenReturn(this.sink.asFlux());
            when(this.agentSessionFactory.create(anyString(), any(Workspace.class), any(ModelSelection.class), any()))
                .thenReturn(this.runtime);
        }

        void answerMessage(java.util.function.Consumer<String> handler) {
            doAnswer(invocation -> {
                handler.accept(invocation.getArgument(0));
                return null;
            }).when(this.runtime).send(anyString());
        }

        String stdout() {
            return this.outBytes.toString(StandardCharsets.UTF_8);
        }

        String stderr() {
            return this.errBytes.toString(StandardCharsets.UTF_8);
        }

        CreateArgs capturedCreate() {
            ArgumentCaptor<Workspace> workspaceCaptor = ArgumentCaptor.forClass(Workspace.class);
            ArgumentCaptor<ModelSelection> modelCaptor = ArgumentCaptor.forClass(ModelSelection.class);
            ArgumentCaptor<String> titleCaptor = ArgumentCaptor.forClass(String.class);
            org.mockito.Mockito.verify(this.agentSessionFactory)
                .create(anyString(), workspaceCaptor.capture(), modelCaptor.capture(), titleCaptor.capture());
            return new CreateArgs(workspaceCaptor.getValue(), modelCaptor.getValue(), titleCaptor.getValue());
        }

        String capturedMessage() {
            ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
            org.mockito.Mockito.verify(this.runtime).send(captor.capture());
            return captor.getValue();
        }
    }
}
