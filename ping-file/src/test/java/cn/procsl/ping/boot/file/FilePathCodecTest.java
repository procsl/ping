package cn.procsl.ping.boot.file;

import cn.procsl.ping.boot.common.utils.Base62;
import cn.procsl.ping.boot.file.domain.FileException;
import cn.procsl.ping.boot.file.domain.FilePathCodec;
import cn.procsl.ping.boot.file.domain.FilePaths;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilePathCodecTest {

    private final FilePathCodec codec = new FilePathCodec();

    @Test
    void chineseAndSpacePathRoundTripsToAlphanumericBase62() {
        String path = "/temp/2026/12/31/abc123/季度 报告（终稿）.pdf";
        String encoded = codec.encode(path);
        assertTrue(encoded.matches("^[0-9A-Za-z]+$"), encoded);
        assertEquals(path, codec.decode(encoded));
    }

    @Test
    void rejectsInvalidNonCanonicalAndTraversalEncodedPaths() {
        assertThrows(FileException.class, () -> codec.decode(""));
        assertThrows(FileException.class, () -> codec.decode("abc$def"));
        assertThrows(FileException.class, () -> codec.decode("中文编码"));
        assertThrows(FileException.class, () -> codec.decode("a".repeat(1025)));

        String encoded = codec.encode("/temp/2026/abc.txt");
        assertThrows(FileException.class, () -> codec.decode("0" + encoded));

        String traversal = Base62.createInstance().encodeToString(
            "/temp/../secret.txt".getBytes(StandardCharsets.UTF_8));
        FileException error = assertThrows(FileException.class, () -> codec.decode(traversal));
        assertEquals(400, error.getStatusCode());
    }

    @Test
    void tempPathKeepsExtensionAndStaysWithinByteLimit() {
        String longName = "长".repeat(300) + ".pdf";
        String path = FilePaths.tempFilePath(
            "/temp", longName, java.time.Instant.parse("2026-12-31T00:00:00Z"), "token123");
        assertTrue(path.endsWith(".pdf"));
        assertTrue(path.startsWith("/temp/2026/12/31/token123/"));
        assertTrue(path.getBytes(StandardCharsets.UTF_8).length <= 512);
    }
}
