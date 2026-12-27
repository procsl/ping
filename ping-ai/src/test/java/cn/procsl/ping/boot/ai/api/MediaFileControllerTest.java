package cn.procsl.ping.boot.ai.api;
import cn.procsl.ping.boot.ai.common.ServiceException;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.session.SessionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:media-file-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ping.ai.file.max-size=1MB"
    }
)
@DisplayName("文件上传下载 REST 接口")
class MediaFileControllerTest {

    @LocalServerPort
    private int port;

    @Autowired
    private SessionManager sessionManager;

    @Autowired
    private SessionService sessions;

    private RestClient rest;

    @BeforeEach
    void setUp() {
        rest = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build();
    }

    @Test
    @DisplayName("上传返回 201 与 Location，下载支持 inline、attachment 与 Range 206/416")
    void uploadDownloadRangeAndDelete() {
        byte[] bytes = {1, 2, 3, 4, 5, 6, 7, 8};
        ResponseEntity<Map<String, Object>> created = upload("a.png", "image/png", bytes);
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        String id = String.valueOf(created.getBody().get("id"));
        assertNotNull(created.getHeaders().getLocation());
        assertEquals("/v1/ai/files/" + id, created.getHeaders().getLocation().getPath());
        assertEquals("image/png", created.getBody().get("content_type"));
        assertEquals(8, ((Number) created.getBody().get("size")).intValue());

        byte[] downloaded = rest.get().uri("/v1/ai/files/{id}", id)
            .retrieve().body(byte[].class);
        assertArrayEquals(bytes, downloaded);

        ResponseEntity<byte[]> attachment = rest.get()
            .uri("/v1/ai/files/{id}?download=true", id)
            .retrieve().toEntity(byte[].class);
        assertTrue(attachment.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)
            .startsWith("attachment"));

        ResponseEntity<byte[]> partial = rest.get().uri("/v1/ai/files/{id}", id)
            .header(HttpHeaders.RANGE, "bytes=2-5")
            .retrieve().toEntity(byte[].class);
        assertEquals(HttpStatus.PARTIAL_CONTENT, partial.getStatusCode());
        assertEquals("bytes 2-5/8", partial.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE));
        assertArrayEquals(new byte[]{3, 4, 5, 6}, partial.getBody());

        ResponseEntity<byte[]> suffix = rest.get().uri("/v1/ai/files/{id}", id)
            .header(HttpHeaders.RANGE, "bytes=-3")
            .retrieve().toEntity(byte[].class);
        assertEquals(HttpStatus.PARTIAL_CONTENT, suffix.getStatusCode());
        assertArrayEquals(new byte[]{6, 7, 8}, suffix.getBody());

        RestClientResponseException unsatisfiable = assertThrows(
            RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/files/{id}", id)
                .header(HttpHeaders.RANGE, "bytes=99-100")
                .retrieve().toBodilessEntity());
        assertEquals(416, unsatisfiable.getStatusCode().value());

        Map<String, Object> meta = rest.get().uri("/v1/ai/files/{id}/metadata", id)
            .retrieve().body(new ParameterizedTypeReference<>() {
            });
        assertNotNull(meta);
        assertEquals("a.png", meta.get("name"));

        rest.delete().uri("/v1/ai/files/{id}", id).retrieve().toBodilessEntity();
        assertEquals(404, assertThrows(RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/files/{id}/metadata", id)
                .retrieve().toBodilessEntity()).getStatusCode().value());
    }

    @Test
    @DisplayName("文件名去路径穿越、超大文件拒绝、不支持媒体类型与历史附件展示")
    void securityAndSessionIntegration() {
        var session = sessionManager.create(SessionManager.CreateCommand.of("看图会话"));
        ResponseEntity<Map<String, Object>> created = upload(
            "../escape.png", "image/png", new byte[]{10, 20, 30});
        String fileId = String.valueOf(created.getBody().get("id"));
        assertEquals("escape.png", created.getBody().get("name"));

        sessions.appendEvent(SessionEvent.builder()
            .sessionId(session.id())
            .message(UserMessage.builder()
                .text("这张图里有什么")
                .metadata(Map.of(MediaFileService.FILE_IDS_METADATA, List.of(fileId)))
                .build())
            .build());

        List<Map<String, Object>> messages = rest.get()
            .uri("/v1/ai/sessions/{id}/messages", session.id())
            .retrieve().body(new ParameterizedTypeReference<>() {
            });
        assertNotNull(messages);
        List<Map<String, Object>> attachments = (List<Map<String, Object>>)
            messages.get(0).get("attachments");
        assertEquals(1, attachments.size());
        assertEquals(fileId, attachments.get(0).get("id"));
        assertEquals("escape.png", attachments.get(0).get("name"));

        RestClientResponseException conflict = assertThrows(
            RestClientResponseException.class,
            () -> rest.delete().uri("/v1/ai/files/{id}", fileId).retrieve().toBodilessEntity());
        assertEquals(409, conflict.getStatusCode().value());
        assertTrue(conflict.getResponseBodyAsString(StandardCharsets.UTF_8).contains("FILE_IN_USE"));

        String zipId = String.valueOf(upload("a.zip", "application/zip", new byte[]{80, 75, 3, 4}).getBody().get("id"));
        cn.procsl.ping.boot.ai.common.ServiceException unsupported = assertThrows(
            cn.procsl.ping.boot.ai.common.ServiceException.class,
            () -> sessionManager.send(session.id(), SessionManager.SendCommand.direct("读一下", List.of(zipId))));
        assertEquals(415, unsupported.getStatusCode());

        byte[] tooBig = new byte[1024 * 1024 + 16];
        RestClientResponseException tooLarge = assertThrows(
            RestClientResponseException.class, () -> upload("big.png", "image/png", tooBig));
        assertEquals(413, tooLarge.getStatusCode().value());
    }

    private ResponseEntity<Map<String, Object>> upload(String filename, String contentType, byte[] bytes) {
        ByteArrayResource resource = new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        builder.part("file", resource).contentType(MediaType.parseMediaType(contentType));
        var body = builder.build();
        return rest.post().uri("/v1/ai/files")
            .contentType(MediaType.MULTIPART_FORM_DATA)
            .body(body)
            .retrieve()
            .toEntity(new ParameterizedTypeReference<>() {
            });
    }
}
