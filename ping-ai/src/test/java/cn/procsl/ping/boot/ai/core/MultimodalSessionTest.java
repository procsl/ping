package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.common.ServiceException;

import cn.procsl.ping.boot.ai.domain.MediaFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.util.MimeType;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("多模态会话与媒体注水")
class MultimodalSessionTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Test
    @DisplayName("纯图片消息以 byte[] 注入模型，但会话事件只保存轻量引用并支持多轮媒体上下文")
    void hydratesMediaWithoutPersistingBytes() {
        SessionRepository repository = InMemorySessionRepository.builder().build();
        repository.save(Session.builder().id("1").metadata(Map.of("agent", "true")).build());
        SessionService sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);

        JpaRepository<MediaFile, String> fileRepo = inMemoryFileRepo();
        MediaFileService files = new MediaFileService(fileRepo, 10_000_000L, TestMediaQueryGateways.fromRepository(fileRepo));
        byte[] png = new byte[]{0x50, 0x4e, 0x47, 1, 2, 3, 4, 5};
        MediaFileService.FileInfo stored = files.store("cat.png", "image/png", png);

        List<Prompt> prompts = new CopyOnWriteArrayList<>();
        SessionManager agent = agent(recordingModel(prompts), sessions, turns, files, repository);

        List<StreamEvent> events = agent.send("1", SessionManager.SendCommand.direct("", List.of(stored.id())))
            .collectList().block(TIMEOUT);
        assertNotNull(events);
        assertEquals("llm.done", events.get(events.size() - 1).type());

        UserMessage modelUser = lastUserWithMedia(prompts.get(0));
        assertNotNull(modelUser, "模型请求中应包含注水后的图片媒体");
        assertEquals(1, modelUser.getMedia().size());
        Media media = modelUser.getMedia().get(0);
        assertEquals(MimeType.valueOf("image/png"), media.getMimeType());
        assertTrue(media.getData() instanceof byte[]);
        assertArrayEquals(png, (byte[]) media.getData());

        List<org.springframework.ai.chat.messages.Message> storedMessages = sessions.getActiveMessages("1");
        UserMessage storedUser = (UserMessage) storedMessages.stream()
            .filter(message -> message instanceof UserMessage).findFirst().orElseThrow();
        assertEquals(List.of(stored.id()),
            MediaFileService.fileIdsOf(storedUser.getMetadata()));
        assertTrue(storedUser.getMedia().isEmpty(), "落库消息不应携带二进制 MediaPart");

        agent.send("1", SessionManager.SendCommand.direct("换个角度再说说")).collectList().block(TIMEOUT);
        List<UserMessage> secondPromptUsers = prompts.get(1).getInstructions().stream()
            .filter(UserMessage.class::isInstance).map(UserMessage.class::cast).toList();
        assertEquals(2, secondPromptUsers.size());
        assertEquals(1, secondPromptUsers.stream().filter(u -> !u.getMedia().isEmpty()).count(),
            "多轮请求只应保留一份历史图片且不重复插入用户消息");
    }

    @Test
    @DisplayName("不支持的多媒体类型、缺失文件与空输入同步拒绝")
    void validatesAttachmentsBeforeTurn() {
        SessionRepository repository = InMemorySessionRepository.builder().build();
        repository.save(Session.builder().id("1").metadata(Map.of("agent", "true")).build());
        SessionService sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        JpaRepository<MediaFile, String> fileRepo = inMemoryFileRepo();
        MediaFileService files = new MediaFileService(fileRepo, 100L, TestMediaQueryGateways.fromRepository(fileRepo));
        SessionManager agent = agent(recordingModel(new CopyOnWriteArrayList<>()), sessions, turns, files, repository);

        MediaFileService.FileInfo zip = files.store("archive.zip", "application/zip", new byte[]{80, 75, 3, 4});
        ServiceException unsupported = assertThrows(ServiceException.class,
            () -> agent.send("1", SessionManager.SendCommand.direct("总结", List.of(zip.id()))));
        assertEquals(415, unsupported.getStatusCode());
        assertEquals("UNSUPPORTED_MEDIA_TYPE", unsupported.getCode());

        MediaFileService.FileInfo txt = files.store("note.txt", "text/plain", "正文内容".getBytes());
        agent.send("1", SessionManager.SendCommand.direct("总结", List.of(txt.id()))).collectList().block(TIMEOUT);

        ServiceException missing = assertThrows(ServiceException.class,
            () -> agent.send("1", SessionManager.SendCommand.direct("看图", List.of("missing-id"))));
        assertEquals(404, missing.getStatusCode());

        ServiceException empty = assertThrows(ServiceException.class,
            () -> agent.send("1", SessionManager.SendCommand.direct("  ", List.of())));
        assertEquals(400, empty.getStatusCode());
    }

    private static SessionManager agent(ChatModel model, SessionService sessions,
                                        TurnService turns, MediaFileService files, SessionRepository repository) {
        ToolCallingManager toolManager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, metadata) -> true)
            .maxTotalToolCalls(5)
            .build();
        ChatClientFactory factory = new ChatClientFactory(
            model, null, sessions, toolManager, List.of(TestToolProvider.provider()));
        return TestSessionManagers.create(sessions, turns, factory, null, null, repository, files);
    }

    private static ChatModel recordingModel(List<Prompt> prompts) {
        return new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                prompts.add(prompt);
                return response();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                prompts.add(prompt);
                return Flux.just(response());
            }

            private ChatResponse response() {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("看到了"))));
            }
        };
    }

    private static UserMessage lastUserWithMedia(Prompt prompt) {
        List<UserMessage> users = prompt.getInstructions().stream()
            .filter(UserMessage.class::isInstance)
            .map(UserMessage.class::cast)
            .filter(message -> !message.getMedia().isEmpty())
            .toList();
        return users.isEmpty() ? null : users.get(users.size() - 1);
    }

    @SuppressWarnings("unchecked")
    private static JpaRepository<MediaFile, String> inMemoryFileRepo() {
        JpaRepository<MediaFile, String> repo = mock(JpaRepository.class);
        Map<String, MediaFile> store = new HashMap<>();
        when(repo.save(any(MediaFile.class))).thenAnswer(invocation -> {
            MediaFile file = invocation.getArgument(0);
            store.put(file.getId(), file);
            return file;
        });
        when(repo.findById(anyString())).thenAnswer(invocation ->
            Optional.ofNullable(store.get(invocation.getArgument(0, String.class))));
        when(repo.findAllById(any())).thenAnswer(invocation -> {
            Iterable<String> ids = invocation.getArgument(0);
            List<MediaFile> result = new ArrayList<>();
            for (String id : ids) {
                if (store.containsKey(id)) {
                    result.add(store.get(id));
                }
            }
            return result;
        });
        org.mockito.Mockito.doAnswer(invocation -> {
            MediaFile file = invocation.getArgument(0);
            store.remove(file.getId());
            return null;
        }).when(repo).delete(any(MediaFile.class));
        return repo;
    }
}
