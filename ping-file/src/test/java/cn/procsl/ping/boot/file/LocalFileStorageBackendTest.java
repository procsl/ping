package cn.procsl.ping.boot.file;

import cn.procsl.ping.boot.file.domain.FileException;
import cn.procsl.ping.boot.file.storage.LocalFileStorageBackend;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalFileStorageBackendTest {

    @TempDir
    Path tempDir;

    @Test
    void writeCommitsAtomicallyOnCloseAndSupportsBoundedRead() throws IOException {
        LocalFileStorageBackend backend = new LocalFileStorageBackend(tempDir.resolve("backend"));
        String key = "2026/12/31/a.txt";
        byte[] data = "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);

        Path targetFile = tempDir.resolve("backend").resolve(key);
        try (OutputStream out = backend.create(key, "text/plain")) {
            out.write(data);
            assertFalse(Files.exists(targetFile), "close 前不应暴露正式目标文件");
        }
        assertTrue(Files.isRegularFile(targetFile));

        try (InputStream in = backend.open(key, 3, 5)) {
            assertEquals("34567", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }

        backend.delete(key);
        backend.delete(key);
        assertFalse(Files.exists(targetFile));
    }

    @Test
    void rejectsTraversalAndEmptyKeys() {
        LocalFileStorageBackend backend = new LocalFileStorageBackend(tempDir.resolve("backend"));
        assertThrows(FileException.class, () -> backend.create("../escape.txt", "text/plain"));
        assertThrows(FileException.class, () -> backend.open("a/../b", 0, -1));
        assertThrows(FileException.class, () -> backend.delete(""));
    }
}
