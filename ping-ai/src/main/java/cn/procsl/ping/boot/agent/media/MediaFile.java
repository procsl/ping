package cn.procsl.ping.boot.agent.media;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** 上传文件实体：元数据与二进制统一落专门文件表。 */
@Getter
@Setter
@Entity
@Table(name = "ai_file")
@NoArgsConstructor
@RepositoryCreator
public class MediaFile {

    @Id
    @Column(name = "id", length = 64, nullable = false)
    private String id;

    @Column(name = "file_name", length = 255, nullable = false)
    private String fileName;

    @Column(name = "content_type", length = 128, nullable = false)
    private String contentType;

    @Column(name = "file_size", nullable = false)
    private long size;

    @Column(name = "sha256", length = 64, nullable = false)
    private String sha256;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Lob
    @Column(name = "file_data", nullable = false)
    private byte[] data;

    public static MediaFile of(String fileName, String contentType, byte[] data, String sha256) {
        MediaFile file = new MediaFile();
        file.id = UUID.randomUUID().toString();
        file.fileName = fileName;
        file.contentType = contentType;
        file.size = data.length;
        file.sha256 = sha256;
        file.createdAt = Instant.now();
        file.data = data;
        return file;
    }

    public MediaFileService.FileInfo toInfo() {
        return new MediaFileService.FileInfo(this.id, this.fileName, this.contentType,
            this.size, this.sha256, this.createdAt);
    }
}
