package cn.procsl.ping.boot.file;

import cn.procsl.ping.boot.file.domain.FileException;
import cn.procsl.ping.boot.file.domain.FileMetadata;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileMetadataDomainTest {

    private static final String TEMP_DIR = "/temp";
    private static final Duration TTL = Duration.ofHours(24);
    private static final String SHA = "a".repeat(64);

    @Test
    void mimeNormalizationIsOwnedByMetadataDomain() {
        assertEquals("image/jpeg", FileMetadata.normalizeContentType("image/jpg", "a.png"));
        assertEquals("text/markdown", FileMetadata.normalizeContentType("application/octet-stream", "README.md"));
        assertEquals("audio/wav", FileMetadata.normalizeContentType("audio/x-wav", "a.wav"));
        assertEquals("application/octet-stream", FileMetadata.normalizeContentType(null, "unknown.bin"));
    }

    @Test
    void tempLifecycleAndPromotionRulesAreOwnedByMetadataDomain() {
        Instant created = Instant.parse("2026-12-31T08:00:00Z");
        FileMetadata row = FileMetadata.uploaded("/temp/2026/12/31/u1/报告.jpg", "dir/报告.jpg",
            "image/jpg", 128, SHA, TEMP_DIR, TTL, created);

        assertEquals("报告.jpg", row.getFileName());
        assertEquals("image/jpeg", row.getContentType());
        assertEquals(created.plus(TTL), row.getExpiresAt());
        assertFalse(row.isExpired(created.plus(TTL).minusMillis(1)));
        assertTrue(row.isExpired(created.plus(TTL)));

        Instant later = created.plus(Duration.ofHours(3));
        FileMetadata withinTemp = row.movedTo("/temp/sub/another.jpg", TEMP_DIR, TTL, later);
        assertEquals(row.getExpiresAt(), withinTemp.getExpiresAt(), "临时区内移动不得延长 24 小时有效期");
        assertEquals(created, withinTemp.getCreatedAt());

        Instant promotedAt = created.plus(Duration.ofHours(5));
        FileMetadata permanent = row.movedTo("/avatar/u1/avatar.jpg", TEMP_DIR, TTL, promotedAt);
        assertNull(permanent.getExpiresAt(), "移出临时区即转为永久文件");
        assertEquals(created, permanent.getCreatedAt(), "移动保留首次上传时间");
        assertEquals(128, permanent.getSize());
        assertEquals(SHA, permanent.getSha256());

        FileMetadata copied = row.copiedTo("/avatar/u2/copy.jpg", TEMP_DIR, TTL, promotedAt);
        assertNull(copied.getExpiresAt());
        assertEquals(promotedAt, copied.getCreatedAt());

        permanent.rescheduleExpiry(promotedAt.plusSeconds(1), promotedAt);
        assertEquals(promotedAt.plusSeconds(1), permanent.getExpiresAt());
    }

    @Test
    void overwritePreservesCreatedAtAndChecksCopyIntegrity() {
        Instant created = Instant.parse("2026-12-31T08:00:00Z");
        FileMetadata row = FileMetadata.uploaded("/avatar/a.txt", "a.txt", "text/plain", 3, SHA,
            TEMP_DIR, TTL, created);
        Instant updated = created.plusSeconds(60);
        row.withNewContent("text/plain", 5, "b".repeat(64), TEMP_DIR, TTL, updated);
        assertEquals(created, row.getCreatedAt());
        assertEquals(updated, row.getUpdatedAt());
        assertEquals(5, row.getSize());
        assertNull(row.getExpiresAt());

        assertThrows(FileException.class, () -> row.verifyContent(99, row.getSha256()));
    }
}
