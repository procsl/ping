package cn.procsl.ping.boot.file.api;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "文件元数据")
public record FileMetadataView(
    @Schema(description = "文件空间路径") String path,
    @Schema(description = "文件访问 URL") String url,
    @Schema(description = "元数据查询 URL") String metadataUrl,
    @Schema(description = "原始文件名") String name,
    @Schema(description = "规范化 MIME 类型") String contentType,
    @Schema(description = "文件大小（字节）") long size,
    @Schema(description = "SHA-256 摘要") String sha256,
    @Schema(description = "创建时间") Instant createdAt,
    @Schema(description = "过期时间；长期文件为空") Instant expiresAt
) {
}
