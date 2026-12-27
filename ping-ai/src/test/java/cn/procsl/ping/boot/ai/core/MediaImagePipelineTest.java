package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.tool.ReadTool;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.media.MediaHydrationAdvisor;
import cn.procsl.ping.boot.ai.tool.ToolWorkspace;

import cn.procsl.ping.boot.ai.domain.MediaFile;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.data.jpa.repository.JpaRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("图片附件归一、压缩与回退读取")
class MediaImagePipelineTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("GIF 统一转为模型友好的 PNG/JPEG 并附 file_id 引用")
    void convertsGifToModelFriendlyFormat() throws Exception {
        JpaRepository<MediaFile, String> repo = inMemoryFileRepo();
        MediaFileService files = new MediaFileService(repo, 50_000_000L, TestMediaQueryGateways.fromRepository(repo));
        BufferedImage frame = new BufferedImage(120, 90, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(frame, "gif", out);

        var stored = files.store("motion.gif", "image/gif", out.toByteArray());
        MediaFileService.ModelPayload payload = files.toModelPayload(List.of(stored.id()), null);

        assertEquals(1, payload.media().size());
        var media = payload.media().get(0);
        assertTrue(media.getMimeType().toString().startsWith("image/png")
            || media.getMimeType().toString().startsWith("image/jpeg"));
        assertNotNull(ImageIO.read(new java.io.ByteArrayInputStream((byte[]) media.getData())));
        assertFalse(media.getName().endsWith(".gif"));
        assertTrue(payload.notes().stream().anyMatch(note -> note.contains("file_id=" + stored.id())));
    }

    @Test
    @DisplayName("超大噪声图压缩到 base64 预算内且长边不超过 2000，合规小图原样保留")
    void compressesOversizedImagesWithinBudget() throws Exception {
        JpaRepository<MediaFile, String> repo = inMemoryFileRepo();
        MediaFileService files = new MediaFileService(repo, 50_000_000L, TestMediaQueryGateways.fromRepository(repo));

        BufferedImage big = noiseImage(2600, 2100);
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        ImageIO.write(big, "png", pngOut);
        var bigInfo = files.store("huge.png", "image/png", pngOut.toByteArray());

        var compressed = files.toModelPayload(List.of(bigInfo.id()), null).media().get(0);
        byte[] encoded = (byte[]) compressed.getData();
        BufferedImage decoded = ImageIO.read(new java.io.ByteArrayInputStream(encoded));
        long base64Length = (encoded.length + 2L) / 3L * 4L;
        assertTrue(base64Length <= 4L * 1024 * 1024, "base64 大小应不超过 4MiB，实际 " + base64Length);
        assertTrue(decoded.getWidth() <= 2000 && decoded.getHeight() <= 2000);
        assertFalse(compressed.getName().endsWith(".png.png") || compressed.getName().endsWith(".png.jpg"));

        BufferedImage small = noiseImage(32, 24);
        ByteArrayOutputStream smallOut = new ByteArrayOutputStream();
        ImageIO.write(small, "png", smallOut);
        var smallInfo = files.store("small.png", "image/png", smallOut.toByteArray());
        var kept = files.toModelPayload(List.of(smallInfo.id()), null).media().get(0);
        assertArrayEquals(smallOut.toByteArray(), (byte[]) kept.getData());
    }

    @Test
    @DisplayName("模型可调用 read 按 file_id 补读附件图片并注入下一轮提示词")
    void readByFileIdInjectsMediaIntoNextRound() throws Exception {
        JpaRepository<MediaFile, String> repo = inMemoryFileRepo();
        MediaFileService files = new MediaFileService(repo, 50_000_000L, TestMediaQueryGateways.fromRepository(repo));
        byte[] png = solidPng(80, 60);
        var stored = files.store("photo.png", "image/png", png);

        ReadTool readTool = new ReadTool(new ToolWorkspace(tempDir), files);
        String direct = readTool.read(null, stored.id(), null, null);
        assertTrue(direct.contains("file_id=\"" + stored.id() + "\""));
        String byUrl = readTool.read("/v1/ai/files/" + stored.id(), null, null, null);
        assertTrue(byUrl.contains("file_id=\"" + stored.id() + "\""));

        List<Prompt> prompts = new CopyOnWriteArrayList<>();
        ChatModel model = new ChatModel() {
            private int calls = 0;
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }
            @Override
            public ChatResponse call(Prompt prompt) {
                return next(prompt);
            }
            @Override
            public reactor.core.publisher.Flux<ChatResponse> stream(Prompt prompt) {
                return reactor.core.publisher.Flux.just(next(prompt));
            }
            private synchronized ChatResponse next(Prompt prompt) {
                prompts.add(prompt);
                calls++;
                if (calls == 1) {
                    return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                        .toolCalls(List.of(new AssistantMessage.ToolCall(
                            "call_read_1", "function", "read", "{\"file_id\":\"" + stored.id() + "\"}")))
                        .build())));
                }
                return new ChatResponse(List.of(new Generation(new AssistantMessage("看到了图片"))));
            }
        };
        ToolCallingManager tm = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> false).build();
        List<ToolCallbackProvider> providers = List.of(ToolCallbackProvider.from(ToolCallbacks.from(readTool)));
        SessionRepository repository = InMemorySessionRepository.builder().build();
        repository.save(Session.builder().id("1").metadata(Map.of("agent", "true")).build());
        SessionService sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        ChatClientFactory factory = new ChatClientFactory(model, null, sessions, tm, providers);
        SessionManager sm = TestSessionManagers.create(sessions, turns, factory, null, null, repository, files);
        List<StreamEvent> events = sm.send("1", SessionManager.SendCommand.direct("看下附件", List.of())).collectList().block();
        assertNotNull(events);
        assertTrue(prompts.size() >= 2);
        boolean injected = prompts.get(prompts.size() - 1).getInstructions().stream()
            .filter(UserMessage.class::isInstance).map(UserMessage.class::cast)
            .anyMatch(u -> !u.getMedia().isEmpty());
        StringBuilder dbg = new StringBuilder();
        for (Message m : prompts.get(prompts.size() - 1).getInstructions()) {
            dbg.append(m.getMessageType()).append(":").append(m.getText() == null ? "" : m.getText().substring(0, Math.min(150, m.getText().length())));
            if (m instanceof ToolResponseMessage trm) for (var r : trm.getResponses()) dbg.append(" [toolData=").append(r.responseData() == null ? "null" : r.responseData().substring(0, Math.min(200, r.responseData().length()))).append("]");
            dbg.append("\n");
        }
        assertTrue(injected, "补读附件后下一轮模型应收到图片媒体\n" + dbg);
    }

    @Test
    @DisplayName("单次请求图像数超出上限时保留最新图片并省略旧图")
    void capsAccumulatedImagesPerRequest() throws Exception {
        JpaRepository<MediaFile, String> repo = inMemoryFileRepo();
        MediaFileService files = new MediaFileService(repo, 50_000_000L, TestMediaQueryGateways.fromRepository(repo));
        MediaHydrationAdvisor advisor = new MediaHydrationAdvisor(files, Set.of("text", "image"));
        List<Message> history = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            var stored = files.store("p" + i + ".png", "image/png", solidPng(8 + i, 8));
            history.add(UserMessage.builder().text("第" + i + "张")
                .metadata(Map.of(MediaFileService.FILE_IDS_METADATA, List.of(stored.id())))
                .build());
        }
        var request = org.springframework.ai.chat.client.ChatClientRequest.builder()
            .prompt(new Prompt(history)).context(Map.of()).build();
        var processed = advisor.before(request, null);
        long totalImages = processed.prompt().getInstructions().stream()
            .filter(UserMessage.class::isInstance).map(UserMessage.class::cast)
            .flatMap(u -> u.getMedia().stream()).count();
        assertEquals(10, totalImages);
    }

    @Test
    @DisplayName("OpenAI wire 请求以 image_url 内容块发送归一后的图片")
    void openAiWireIncludesImageUrl() throws Exception {
        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] resp = ("data: {\"id\":\"x\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"ok\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"x\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.start();
        try {
            JpaRepository<MediaFile, String> repo = inMemoryFileRepo();
            MediaFileService files = new MediaFileService(repo, 50_000_000L, TestMediaQueryGateways.fromRepository(repo));
            var stored = files.store("real.png", "image/png", solidPng(40, 30));

            OpenAiChatModel model = OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder()
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                    .apiKey("test").model("m").build())
                .build();
            SessionRepository repository = InMemorySessionRepository.builder().build();
            repository.save(Session.builder().id("1").metadata(Map.of("agent", "true")).build());
            SessionService sessions = DefaultSessionService.builder().sessionRepository(repository).build();
            ToolCallingManager tm = ToolCallingManager.builder()
                .toolCallConfirmationPolicy((call, meta) -> false).build();
            ChatClientFactory factory = new ChatClientFactory(model, null, sessions, tm, List.of());
            SessionManager sm = TestSessionManagers.create(sessions, new TurnService(sessions), factory, null, null, repository, files);

            sm.send("1", SessionManager.SendCommand.direct("看图", List.of(stored.id()))).collectList().block();
            assertFalse(bodies.isEmpty());
            JsonNode root = new JsonMapper().readTree(bodies.get(0));
            boolean hasImageUrl = false;
            for (JsonNode msg : root.path("messages")) {
                if (!"user".equals(msg.path("role").asString()) || !msg.path("content").isArray()) continue;
                for (JsonNode part : msg.path("content")) {
                    if ("image_url".equals(part.path("type").asString())) {
                        String url = part.path("image_url").path("url").asString();
                        assertTrue(url.startsWith("data:image/png;base64,"));
                        hasImageUrl = true;
                    }
                }
            }
            assertTrue(hasImageUrl, "OpenAI 请求 JSON 中应包含 image_url 内容块");
        } finally {
            server.stop(0);
        }
    }

    private static byte[] solidPng(int w, int h) throws java.io.IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static BufferedImage noiseImage(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(42L);
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) row[x] = random.nextInt();
            img.setRGB(0, y, w, 1, row, 0, w);
        }
        return img;
    }

    private static JpaRepository<MediaFile, String> inMemoryFileRepo() {
        JpaRepository<MediaFile, String> repo = mock(JpaRepository.class);
        Map<String, MediaFile> store = new HashMap<>();
        when(repo.save(any(MediaFile.class))).thenAnswer(inv -> {
            MediaFile f = inv.getArgument(0);
            store.put(f.getId(), f);
            return f;
        });
        when(repo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(repo.findAllById(any())).thenAnswer(inv -> {
            List<MediaFile> found = new ArrayList<>();
            for (Object id : (Iterable<?>) inv.getArgument(0)) {
                if (store.containsKey(id.toString())) found.add(store.get(id.toString()));
            }
            return found;
        });
        return repo;
    }
}
