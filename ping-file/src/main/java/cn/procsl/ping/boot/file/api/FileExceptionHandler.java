package cn.procsl.ping.boot.file.api;

import cn.procsl.ping.boot.file.domain.FileException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice(basePackages = "cn.procsl.ping.boot.file.api")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class FileExceptionHandler {

    @ExceptionHandler(FileException.class)
    public ResponseEntity<Map<String, Object>> handleFileException(FileException error) {
        return ResponseEntity.status(error.getStatusCode())
            .contentType(MediaType.APPLICATION_JSON)
            .body(body(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException error) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
            .contentType(MediaType.APPLICATION_JSON)
            .body(body("INVALID_ARGUMENT", error.getMessage()));
    }

    static Map<String, Object> body(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", code);
        body.put("error_message", message == null ? "请求失败" : message);
        return body;
    }
}
