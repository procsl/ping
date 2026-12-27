package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.api.dto.SessionApiParser;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.tool.ToolCallingManagerProvider;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;
import cn.procsl.ping.boot.ai.workspace.TestWorkspaces;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("会话按创建工作区绑定并驱动工具执行")
class SessionWorkspaceBindingTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("创建时选择的 workspace_id 决定工具写盘目录，fork 继承且更新拒绝切换")
    void sessionToolsWriteIntoSelectedWorkspace() throws Exception {
        Path rootA = Files.createDirectories(tempDir.resolve("ws-a"));
        Path rootB = Files.createDirectories(tempDir.resolve("ws-b"));
        Workspaces workspaces = TestWorkspaces.create(rootA);
        workspaces.saveDefinitions(List.of(
            new Workspaces.WorkspaceItem("ws-a", "甲目录", "local", Map.of("root", rootA.toString())),
            new Workspaces.WorkspaceItem("ws-b", "乙目录", "local", Map.of("root", rootB.toString()))), "ws-a");

        SessionRepository repository = InMemorySessionRepository.builder().build();
        SessionService sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        AtomicInteger calls = new AtomicInteger();
        ChatModel model = new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                return next();
            }

            @Override
            public reactor.core.publisher.Flux<ChatResponse> stream(Prompt prompt) {
                return reactor.core.publisher.Flux.just(next());
            }

            private ChatResponse next() {
                if (calls.getAndIncrement() < 2) {
                    AssistantMessage message = AssistantMessage.builder().content("")
                        .toolCalls(List.of(new AssistantMessage.ToolCall(
                            "call-write-" + calls.get(), "function", "write",
                            "{\"path\":\"marker.txt\",\"content\":\"inside chosen workspace\"}")))
                        .build();
                    return new ChatResponse(List.of(new Generation(message)));
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage("done"))));
            }
        };
        ToolCallingManager tools = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> false).maxTotalToolCalls(5).build();
        ToolCallingManagerProvider provider = mock(ToolCallingManagerProvider.class);
        when(provider.create(any())).thenReturn(tools);
        ToolRegistry registry = new ToolRegistry(List.of(), mock(MediaFileService.class));
        ChatClientFactory chatClients = new ChatClientFactory(model, null, sessions, registry, provider);

        SessionManager manager = TestSessionManagers.createWithWorkspaces(
            sessions, turns, chatClients, null, mock(MediaFileService.class), repository, null, workspaces);

        SessionManager.CreateCommand cmdB = new SessionManager.CreateCommand(
            "B会话", null, null, null, null, null, null, null, null, null, "ws-b");
        SessionManager.SessionView sessionB = manager.create(cmdB);
        assertEquals("ws-b", sessionB.workspaceId());
        assertEquals("乙目录", sessionB.workspaceName());

        manager.send(sessionB.id(), SessionManager.SendCommand.direct("写入标记")).blockLast();
        assertTrue(Files.exists(rootB.resolve("marker.txt")), "工具文件应写入所选工作区 B");
        assertFalse(Files.exists(rootA.resolve("marker.txt")), "不应写入另一个工作区 A");

        SessionManager.SessionView defaultSession = manager.create(SessionManager.CreateCommand.of("默认会话"));
        assertEquals("ws-a", defaultSession.workspaceId());
        SessionManager.SessionView forked = manager.create(SessionManager.CreateCommand.fork(sessionB.id(), null));
        assertEquals("ws-b", forked.workspaceId(), "fork 应继承源会话工作区");

        tools.jackson.databind.JsonNode patch = JsonMapper.builder().build()
            .readTree("{\"workspace_id\":\"ws-a\"}");
        ServiceException immutable = assertThrows(ServiceException.class,
            () -> SessionApiParser.toUpdateCommand(patch));
        assertEquals("WORKSPACE_IMMUTABLE", immutable.getCode());
        workspaces.close();
    }
}
