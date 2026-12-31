package cn.procsl.ping.boot.file.api;

import cn.procsl.ping.boot.file.config.FileProperties;
import cn.procsl.ping.boot.file.domain.FileException;
import cn.procsl.ping.boot.file.domain.FileMetadata;
import cn.procsl.ping.boot.file.domain.FilePathCodec;
import cn.procsl.ping.boot.file.domain.FilePaths;
import cn.procsl.ping.boot.file.service.FileStorage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@Tag(name = "File", description = "文件上传、下载与元数据接口")
public class FileController {

    private final FileStorage fileStorage;
    private final FilePathCodec codec;
    private final String tempDir;

    public FileController(FileStorage fileStorage, FilePathCodec codec, FileProperties properties) {
        this.fileStorage = fileStorage;
        this.codec = codec;
        this.tempDir = FilePaths.normalizeDirectory(properties.getTempDir());
    }

    @Operation(operationId = "uploadFile", summary = "上传文件到临时目录")
    @PostMapping(path = "/v1/ai/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<FileMetadataView> upload(
        @Parameter(description = "上传文件", required = true) @RequestParam("file") MultipartFile file) {
        String targetPath = FilePaths.tempFilePath(this.tempDir, file.getOriginalFilename(),
            Instant.now(), UUID.randomUUID().toString().replace("-", ""));
        try (InputStream input = file.getInputStream();
             OutputStream output = this.fileStorage.create(targetPath, file.getContentType())) {
            input.transferTo(output);
        } catch (FileException error) {
            throw error;
        } catch (IOException error) {
            throw new FileException(500, "FILE_READ_ERROR", "读取上传文件失败", error);
        }
        FileMetadataView view = toView(this.fileStorage.stat(targetPath));
        return ResponseEntity.created(URI.create(view.url())).body(view);
    }

    @Operation(operationId = "downloadFile", summary = "下载文件内容（支持 Range）")
    @GetMapping(path = "/v1/ai/files")
    public ResponseEntity<Resource> download(
        @RequestParam("path") String pathParam,
        @RequestParam(value = "download", defaultValue = "false") boolean download,
        @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader) {
        String path = this.codec.decode(pathParam);
        FileMetadata row = this.fileStorage.stat(path);
        HttpHeaders headers = baseHeaders(row, download);
        long total = row.getSize();

        if (rangeHeader != null && !rangeHeader.isBlank()) {
            List<HttpRange> ranges;
            try {
                ranges = HttpRange.parseRanges(rangeHeader);
            } catch (IllegalArgumentException error) {
                return rangeNotSatisfiable(headers, total);
            }
            if (ranges.isEmpty()) {
                return rangeNotSatisfiable(headers, total);
            }
            if (ranges.size() == 1) {
                HttpRange range = ranges.getFirst();
                long start = range.getRangeStart(total);
                long end = Math.min(range.getRangeEnd(total), total - 1);
                if (start < 0 || start >= total || end < start) {
                    return rangeNotSatisfiable(headers, total);
                }
                long length = end - start + 1;
                InputStream input = this.fileStorage.open(path, start, length);
                headers.setContentLength(length);
                headers.set(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + total);
                return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT).headers(headers)
                    .body(new KnownLengthResource(input, length, row));
            }
        }

        InputStream input = this.fileStorage.open(path);
        headers.setContentLength(total);
        return ResponseEntity.ok().headers(headers).body(new KnownLengthResource(input, total, row));
    }

    @Operation(operationId = "getFileMetadata", summary = "查询文件元数据")
    @GetMapping(path = "/v1/ai/files/metadata")
    public FileMetadataView metadata(@RequestParam("path") String pathParam) {
        return toView(this.fileStorage.stat(this.codec.decode(pathParam)));
    }

    @Operation(operationId = "deleteTempFile", summary = "删除临时目录文件")
    @DeleteMapping(path = "/v1/ai/files")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestParam("path") String pathParam) {
        String path = this.codec.decode(pathParam);
        if (!FilePaths.isWithin(this.tempDir, path)) {
            throw new FileException(403, "FILE_DELETE_FORBIDDEN", "仅允许通过接口删除临时目录文件");
        }
        this.fileStorage.delete(path);
    }

    private FileMetadataView toView(FileMetadata row) {
        String encoded = this.codec.encode(row.getPath());
        String url = "/v1/ai/files?path=" + encoded;
        String metadataUrl = "/v1/ai/files/metadata?path=" + encoded;
        return new FileMetadataView(
            row.getPath(), url, metadataUrl, row.getFileName(), row.getContentType(),
            row.getSize(), row.getSha256(), row.getCreatedAt(), row.getExpiresAt());
    }

    private static HttpHeaders baseHeaders(FileMetadata row, boolean download) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(parseMediaType(row.getContentType()));
        headers.setContentDisposition((download ? ContentDisposition.attachment() : ContentDisposition.inline())
            .filename(row.getFileName(), StandardCharsets.UTF_8).build());
        headers.setCacheControl(CacheControl.noCache());
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        headers.set(HttpHeaders.ETAG, "\"" + row.getSha256() + "\"");
        return headers;
    }

    private static ResponseEntity<Resource> rangeNotSatisfiable(HttpHeaders headers, long total) {
        headers.set(HttpHeaders.CONTENT_RANGE, "bytes */" + total);
        headers.setContentLength(0);
        return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE).headers(headers).build();
    }

    private static MediaType parseMediaType(String contentType) {
        try {
            return MediaType.parseMediaType(contentType);
        } catch (RuntimeException error) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static final class KnownLengthResource extends InputStreamResource {

        private final long length;
        private final FileMetadata row;

        private KnownLengthResource(InputStream input, long length, FileMetadata row) {
            super(input);
            this.length = length;
            this.row = row;
        }

        @Override
        public long contentLength() {
            return this.length;
        }

        @Override
        public long lastModified() {
            return this.row.getUpdatedAt().toEpochMilli();
        }
    }
}
