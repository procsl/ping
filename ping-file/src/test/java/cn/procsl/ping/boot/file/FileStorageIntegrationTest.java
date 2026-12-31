package cn.procsl.ping.boot.file;

import cn.procsl.ping.boot.common.utils.Base62;
import cn.procsl.ping.boot.file.domain.FileException;
import cn.procsl.ping.boot.file.domain.FileMetadata;
import cn.procsl.ping.boot.file.domain.FilePathCodec;
import cn.procsl.ping.boot.file.repository.FileMetadataRepository;
import cn.procsl.ping.boot.file.service.FileStorage;
import cn.procsl.ping.boot.file.service.TempFileCleaner;
import cn.procsl.ping.boot.file.testapp.FileTestApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    classes = FileTestApplication.class,
    properties = {
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false",
        "spring.jackson.property-naming-strategy=SNAKE_CASE",
        "ping.file.max-size=32KB",
        "spring.servlet.multipart.max-file-size=1MB",
        "spring.servlet.multipart.max-request-size=2MB"
    }
)
class FileStorageIntegrationTest {

    private static final Path TEMP_ROOT = createTempRoot();

    private MockMvc mvc;

    @Autowired
    private FileStorage fileStorage;

    @Autowired
    private FilePathCodec codec;

    @Autowired
    private FileMetadataRepository repository;

    @Autowired
    private TempFileCleaner cleaner;

    @Autowired
    private JsonMapper json;

    @Autowired
    void setUpMockMvc(WebApplicationContext context) {
        this.mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @DynamicPropertySource
    static void registerStoragePaths(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:ping-file-test;DB_CLOSE_DELAY=-1");
        registry.add("ping.file.storages.local-temp.root-dir", () -> TEMP_ROOT.resolve("temp").toString());
        registry.add("ping.file.storages.local-default.root-dir", () -> TEMP_ROOT.resolve("files").toString());
    }

    @Test
    void uploadMetadataDownloadRangeAndErrorContracts() throws Exception {
        byte[] data = "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile part = new MockMultipartFile("file", "dir/a.jpg", "image/jpg", data);

        MvcResult result = this.mvc.perform(multipart("/v1/ai/files").file(part))
            .andExpect(status().isCreated())
            .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.startsWith("/v1/ai/files?path=")))
            .andExpect(jsonPath("$.name").value("a.jpg"))
            .andExpect(jsonPath("$.content_type").value("image/jpeg"))
            .andExpect(jsonPath("$.size").value(data.length))
            .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.startsWith("/v1/ai/files?path=")))
            .andExpect(jsonPath("$.metadata_url").value(org.hamcrest.Matchers.startsWith("/v1/ai/files/metadata?path=")))
            .andExpect(jsonPath("$.expires_at").exists())
            .andReturn();

        String filePath = this.json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .get("path").asString();
        String encoded = this.codec.encode(filePath);
        assertTrue(encoded.matches("^[0-9A-Za-z]+$"));

        this.mvc.perform(get("/v1/ai/files").param("path", encoded))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
            .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, data.length))
            .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
            .andExpect(content -> assertArrayEquals(data, content.getResponse().getContentAsByteArray()));

        this.mvc.perform(get("/v1/ai/files").param("path", encoded).header(HttpHeaders.RANGE, "bytes=3-7"))
            .andExpect(status().isPartialContent())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 3-7/" + data.length))
            .andExpect(content -> assertArrayEquals("34567".getBytes(StandardCharsets.UTF_8),
                content.getResponse().getContentAsByteArray()));

        this.mvc.perform(get("/v1/ai/files").param("path", encoded).header(HttpHeaders.RANGE, "bytes=999999-"))
            .andExpect(status().isRequestedRangeNotSatisfiable())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */" + data.length));

        this.mvc.perform(get("/v1/ai/files/metadata").param("path", encoded))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("a.jpg"))
            .andExpect(jsonPath("$.path").value(filePath))
            .andExpect(jsonPath("$.sha256").isNotEmpty());

        this.mvc.perform(get("/v1/ai/files").param("path", "bad$path"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error_code").value("INVALID_PATH"));

        String traversal = Base62.createInstance().encodeToString(
            "/temp/../secret.txt".getBytes(StandardCharsets.UTF_8));
        this.mvc.perform(get("/v1/ai/files").param("path", traversal))
            .andExpect(status().isBadRequest());

        String missing = this.codec.encode("/temp/2026/01/01/none/none.txt");
        this.mvc.perform(get("/v1/ai/files").param("path", missing))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error_code").value("FILE_NOT_FOUND"));

        this.mvc.perform(delete("/v1/ai/files").param("path", encoded))
            .andExpect(status().isNoContent());
        this.mvc.perform(get("/v1/ai/files/metadata").param("path", encoded))
            .andExpect(status().isNotFound());
    }

    @Test
    void writeStreamCreatesTempFileAndMovePromotesToPermanent() throws IOException {
        byte[] data = "avatar-content".getBytes(StandardCharsets.UTF_8);
        String sourcePath = "/temp/direct/avatar.png";
        try (OutputStream out = this.fileStorage.create(sourcePath, "image/png")) {
            out.write(data);
        }
        FileMetadata tempMeta = this.fileStorage.stat(sourcePath);
        assertNotNull(tempMeta.getExpiresAt());
        assertEquals(data.length, tempMeta.getSize());
        assertTrue(this.fileStorage.exists(sourcePath));

        String targetPath = "/avatar/2026/12/31/" + UUID.randomUUID().toString().replace("-", "") + "/avatar.png";
        this.fileStorage.move(sourcePath, targetPath);

        FileMetadata targetMeta = this.fileStorage.stat(targetPath);
        assertNull(targetMeta.getExpiresAt());
        assertEquals("avatar.png", targetMeta.getFileName());
        assertFalse(this.fileStorage.exists(sourcePath));

        String tempEncoded = this.codec.encode(sourcePath);
        String longEncoded = this.codec.encode(targetPath);
        this.mvcPerform(get("/v1/ai/files").param("path", longEncoded), 200);
        this.mvcPerform(get("/v1/ai/files").param("path", tempEncoded), 404);
        this.mvcPerform(delete("/v1/ai/files").param("path", tempEncoded), 204);
        this.mvcPerform(delete("/v1/ai/files").param("path", longEncoded), 403);
        assertTrue(this.fileStorage.exists(targetPath));

        this.fileStorage.delete(targetPath);
        assertFalse(this.fileStorage.exists(targetPath));
    }

    @Test
    void emptyWriteStreamRejectedWithoutMetadataRow() {
        long before = this.repository.count();
        String path = "/temp/empty-zero.bin";
        assertThrows(FileException.class, () -> {
            try (OutputStream ignored = this.fileStorage.create(path)) {
            }
        });
        assertFalse(this.fileStorage.exists(path));
        assertEquals(before, this.repository.count());
    }

    @Test
    void expiredTempBlockedAndCleanerRemovesIt() {
        String first = writeTemp("expired-1.txt", "old");
        expireNow(first);
        String encodedFirst = this.codec.encode(first);
        this.mvcPerform(get("/v1/ai/files").param("path", encodedFirst), 404);
        this.mvcPerform(get("/v1/ai/files/metadata").param("path", encodedFirst), 404);

        String second = writeTemp("expired-2.txt", "old2");
        expireNow(second);
        this.cleaner.cleanExpired();
        assertNull(this.repository.findById(second).orElse(null));
        assertFalse(this.fileStorage.exists(second));
    }

    @Test
    void oversizeUploadAndStreamGuardReject413WithoutMetadata() {
        long before = this.repository.count();
        this.mvcPerform(multipart("/v1/ai/files")
            .file(new MockMultipartFile("file", "big.bin", "application/octet-stream", new byte[64 * 1024])), 413);

        String streamPath = "/temp/stream-limit.bin";
        FileException streamLimitError = assertThrows(FileException.class, () -> {
            try (OutputStream out = this.fileStorage.create(streamPath)) {
                out.write(new byte[64 * 1024]);
            }
        });
        assertEquals(413, streamLimitError.getStatusCode());
        assertFalse(this.fileStorage.exists(streamPath));
        assertEquals(before, this.repository.count());
    }

    private void expireNow(String path) {
        FileMetadata row = this.repository.findById(path).orElseThrow();
        row.rescheduleExpiry(Instant.now().minusSeconds(1), Instant.now());
        this.repository.saveAndFlush(row);
    }

    private String writeTemp(String name, String content) {
        String path = "/temp/test-" + UUID.randomUUID().toString().substring(0, 8) + "/" + name;
        try (OutputStream out = this.fileStorage.create(path, "text/plain")) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
        return path;
    }

    private void mvcPerform(RequestBuilder request, int expectedStatus) {
        try {
            this.mvc.perform(request).andExpect(status().is(expectedStatus));
        } catch (Exception error) {
            throw new AssertionError("HTTP 状态断言失败，预期 " + expectedStatus, error);
        }
    }

    private static Path createTempRoot() {
        try {
            return Files.createTempDirectory("ping-file-it-");
        } catch (java.io.IOException error) {
            throw new IllegalStateException(error);
        }
    }
}
