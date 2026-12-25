package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.ServiceException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.LinkedHashMap;
import java.util.Map;

/** 统一处理 ping-ai REST 接口的业务与参数异常。 */
@RestControllerAdvice(basePackages = "cn.procsl.ping.boot.ai.api")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AiApiExceptionHandler {

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<Map<String, Object>> handleServiceException(ServiceException error) {
        return ResponseEntity.status(error.getStatusCode())
            .body(errorBody(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException error) {
        return ResponseEntity.badRequest()
            .body(errorBody("INVALID_ARGUMENT", error.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleMaxUploadSize() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
            .body(errorBody("FILE_TOO_LARGE", "文件超过大小限制"));
    }

    private static Map<String, Object> errorBody(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", code);
        body.put("error_message", message == null ? "请求失败" : message);
        return body;
    }
}
