package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.MediaFileService;
import cn.procsl.ping.boot.ai.core.ServiceException;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 文件资源 REST 接口：上传、元数据查询、下载（支持 Range）与删除。 */
@RestController
@RequestMapping("/v1/ai/files")
public class MediaFileController {

    private final MediaFileService files;

    public MediaFileController(MediaFileService files) {
        this.files = files;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<MediaFileService.FileInfo> upload(@RequestParam("file") MultipartFile file) {
        try {
            MediaFileService.FileInfo info = files.store(
                file.getOriginalFilename(), file.getContentType(), file.getBytes());
            return ResponseEntity.created(URI.create("/v1/ai/files/" + info.id()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(info);
        } catch (IOException error) {
            throw new ServiceException(500, "FILE_READ_ERROR", "读取上传文件失败");
        }
    }

    @GetMapping("/{fileId}/metadata")
    public MediaFileService.FileInfo metadata(@PathVariable String fileId) {
        return files.metadata(fileId);
    }

    @GetMapping("/{fileId}")
    public ResponseEntity<byte[]> download(
        @PathVariable String fileId,
        @RequestParam(defaultValue = "false") boolean download,
        @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader) {
        cn.procsl.ping.boot.ai.domain.AiFile entity = files.find(fileId);
        byte[] data = entity.getData();
        long total = data.length;

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(parseMediaType(entity.getContentType()));
        headers.setContentDisposition((download
            ? ContentDisposition.attachment() : ContentDisposition.inline())
            .filename(entity.getFileName(), StandardCharsets.UTF_8)
            .build());
        headers.setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable());
        headers.add(HttpHeaders.ACCEPT_RANGES, "bytes");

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
            HttpRange range = ranges.get(0);
            long start = range.getRangeStart(total);
            long end = range.getRangeEnd(total);
            if (start > end || start >= total) {
                return rangeNotSatisfiable(headers, total);
            }
            byte[] slice = Arrays.copyOfRange(data, (int) start, (int) end + 1);
            headers.setContentLength(slice.length);
            headers.set(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + total);
            return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT).headers(headers).body(slice);
        }

        headers.setContentLength(total);
        return ResponseEntity.ok().headers(headers).body(data);
    }

    @DeleteMapping("/{fileId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String fileId) {
        files.delete(fileId);
    }

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<Map<String, Object>> handleServiceException(ServiceException error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", error.getCode());
        body.put("error_message", error.getMessage());
        return ResponseEntity.status(error.getStatusCode()).body(body);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleMaxUploadSize() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", "FILE_TOO_LARGE");
        body.put("error_message", "文件超过大小限制");
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(body);
    }

    private static ResponseEntity<byte[]> rangeNotSatisfiable(HttpHeaders headers, long total) {
        headers.set(HttpHeaders.CONTENT_RANGE, "bytes */" + total);
        return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
            .headers(headers).build();
    }

    private static MediaType parseMediaType(String contentType) {
        try {
            return MediaType.parseMediaType(contentType);
        } catch (RuntimeException error) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }
}
