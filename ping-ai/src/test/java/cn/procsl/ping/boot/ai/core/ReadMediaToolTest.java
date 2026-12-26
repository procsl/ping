package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.tool.builtin.ReadTool;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.media.MediaHydrationAdvisor;
import cn.procsl.ping.boot.ai.tool.ToolWorkspace;

import cn.procsl.ping.boot.ai.domain.MediaFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.data.jpa.repository.JpaRepository;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("read 工具目录与媒体读取及工具结果媒体注水")
class ReadMediaToolTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("read 支持 path 参数与目录非递归列表")
    void readsDirectoryListing() throws Exception {
        Files.createDirectories(tempDir.resolve("sub"));
        Files.writeString(tempDir.resolve("b.txt"), "b");
        Files.writeString(tempDir.resolve("a.txt"), "a");
        ReadTool tool = new ReadTool(new ToolWorkspace(tempDir));

        String result = tool.read(tempDir.toString(), null, null, null);
        assertTrue(result.startsWith("<dir>\n"));
        assertTrue(result.indexOf("sub/") < result.indexOf("a.txt"));
        assertTrue(result.contains("(3 entries)"));
    }

    @Test
    @DisplayName("read 读取图片返回 media 标签，advisor 清理标签并把图像媒体放到 tool 块之后的 UserMessage")
    void hydratesToolMediaAfterToolBlock() throws Exception {
        BufferedImage image = new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        byte[] png = out.toByteArray();
        Files.write(tempDir.resolve("pic.png"), png);

        MediaFileService files = mediaFiles();
        ReadTool tool = new ReadTool(new ToolWorkspace(tempDir), files);
        String readResult = tool.read(tempDir.resolve("pic.png").toString(), null, null, null);
        assertTrue(readResult.contains("<media file_id=\""));
        assertTrue(readResult.contains("已读取图片 pic.png（32×24）"));

        String id = extractFileId(readResult);
        ToolResponseMessage toolMessage = ToolResponseMessage.builder()
            .responses(List.of(new ToolResponseMessage.ToolResponse("call-1", "read", readResult)))
            .build();
        ChatClientRequest request = new ChatClientRequest(
            new Prompt(List.of(toolMessage)), Map.of());

        MediaHydrationAdvisor advisor = new MediaHydrationAdvisor(files, Set.of("text", "image"));
        ChatClientRequest hydrated = advisor.before(request, null);
        List<Message> messages = hydrated.prompt().getInstructions();

        assertEquals(2, messages.size());
        assertTrue(messages.get(0) instanceof ToolResponseMessage);
        ToolResponseMessage cleanedTool = (ToolResponseMessage) messages.get(0);
        String cleanedText = cleanedTool.getResponses().get(0).responseData();
        assertFalse(cleanedText.contains("<media"));
        assertTrue(cleanedText.contains("已读取图片"));

        assertTrue(messages.get(1) instanceof UserMessage);
        UserMessage mediaUser = (UserMessage) messages.get(1);
        assertEquals(1, mediaUser.getMedia().size());
        assertEquals("image/png", mediaUser.getMedia().get(0).getMimeType().toString());
        assertEquals(id, files.find(mediaUser.getMedia().get(0).getId()).getId());
    }

    @Test
    @DisplayName("模型能力过滤：不支持音频/PDF时转为说明文本，支持时注入对应媒体；文本附件作为文本块")
    void filtersByModelModalities() throws Exception {
        MediaFileService files = mediaFiles();
        var wav = files.store("tone.wav", "audio/wav", new byte[]{82, 73, 70, 70, 0, 0});
        var pdf = files.store("doc.pdf", "application/pdf", "%PDF-1.4\n".getBytes(StandardCharsets.UTF_8));
        var txt = files.store("note.txt", "text/plain", "第一行\n第二行".getBytes(StandardCharsets.UTF_8));

        var textOnly = files.toModelPayload(List.of(wav.id(), pdf.id(), txt.id()), Set.of("text"));
        assertTrue(textOnly.media().isEmpty());
        assertTrue(textOnly.notes().stream().anyMatch(n -> n.contains("当前模型不支持音频输入")));
        assertTrue(textOnly.notes().stream().anyMatch(n -> n.contains("<attachment name=\"note.txt\">")));

        var full = files.toModelPayload(List.of(wav.id(), pdf.id()), Set.of("audio", "pdf"));
        assertEquals(2, full.media().size());
    }

    @Test
    @DisplayName("媒体标签文件名中的大于号会被转义")
    void escapesGreaterThanInMediaTag() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", out);
        Files.write(tempDir.resolve("a>b.png"), out.toByteArray());
        MediaFileService files = mediaFiles();
        ReadTool tool = new ReadTool(new ToolWorkspace(tempDir), files);
        String result = tool.read(tempDir.resolve("a>b.png").toString(), null, null, null);
        assertFalse(result.contains("name=\"a>b.png\""));
        assertTrue(result.contains("a&gt;b.png"));
    }

    @Test
    @DisplayName("仅携带 model_file_ids 的用户消息也会注水媒体，非 read 工具标签不触发媒体注水")
    void hydratesModelFileIdsOnlyAndIgnoresNonReadToolTags() {
        MediaFileService files = mediaFiles();
        var png = files.store("pixel.png", "image/png", new byte[]{0x50, 0x4e, 0x47, 1});
        UserMessage onlyModelIds = UserMessage.builder()
            .text("看图")
            .metadata(Map.of(MediaFileService.MODEL_FILE_IDS_METADATA, List.of(png.id())))
            .build();
        MediaHydrationAdvisor advisor = new MediaHydrationAdvisor(files, Set.of("image"));
        ChatClientRequest userRequest = new ChatClientRequest(
            new Prompt(List.of(onlyModelIds)), Map.of());
        List<Message> hydratedUsers = advisor.before(userRequest, null).prompt().getInstructions();
        UserMessage hydratedUser = (UserMessage) hydratedUsers.get(0);
        assertEquals(1, hydratedUser.getMedia().size());

        String tag = "<media file_id=\"" + png.id() + "\" name=\"a>b.png\" content_type=\"image/png\" url=\"/v1/ai/files/x\"/>";
        ToolResponseMessage otherTool = ToolResponseMessage.builder()
            .responses(List.of(new ToolResponseMessage.ToolResponse("c1", "shell", tag)))
            .build();
        ChatClientRequest toolRequest = new ChatClientRequest(
            new Prompt(List.of(otherTool)), Map.of());
        assertEquals(1, advisor.before(toolRequest, null).prompt().getInstructions().size());
    }

    private static MediaFileService mediaFiles() {
        JpaRepository<MediaFile, String> repo = inMemoryRepo();
        return new MediaFileService(repo, 10_000_000L, TestMediaQueryGateways.fromRepository(repo));
    }

    private static String extractFileId(String text) {
        int start = text.indexOf("<media file_id=\"") + "<media file_id=\"".length();
        int end = text.indexOf('"', start);
        return text.substring(start, end);
    }

    @SuppressWarnings("unchecked")
    private static JpaRepository<MediaFile, String> inMemoryRepo() {
        JpaRepository<MediaFile, String> repo = mock(JpaRepository.class);
        Map<String, MediaFile> store = new HashMap<>();
        when(repo.save(any(MediaFile.class))).thenAnswer(inv -> {
            MediaFile file = inv.getArgument(0);
            store.put(file.getId(), file);
            return file;
        });
        when(repo.findById(anyString())).thenAnswer(inv ->
            Optional.ofNullable(store.get(inv.getArgument(0, String.class))));
        when(repo.findAllById(any())).thenAnswer(inv -> {
            List<MediaFile> list = new ArrayList<>();
            for (String id : (Iterable<String>) inv.getArgument(0)) {
                if (store.containsKey(id)) {
                    list.add(store.get(id));
                }
            }
            return list;
        });
        return repo;
    }
}
