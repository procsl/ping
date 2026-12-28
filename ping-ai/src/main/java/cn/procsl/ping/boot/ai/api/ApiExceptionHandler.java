package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.session.SessionRuntimeException;
import cn.procsl.ping.boot.setting.Settings;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/** 统一处理 ping-ai REST 接口的业务与参数异常（兼容 NDJSON / SSE 请求的 Accept 头）。 */
@RestControllerAdvice(basePackages = {
    "cn.procsl.ping.boot.ai.api",
    "cn.procsl.ping.boot.setting.api"
})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiExceptionHandler {

    private final JsonMapper json;

    public ApiExceptionHandler(JsonMapper json) {
        this.json = json;
    }

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<String> handleServiceException(ServiceException error) {
        return ResponseEntity.status(error.getStatusCode())
            .contentType(MediaType.APPLICATION_JSON)
            .body(toJson(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(SessionRuntimeException.class)
    public ResponseEntity<String> handleSessionRuntimeException(SessionRuntimeException error) {
        HttpStatus status = "SESSION_NOT_FOUND".equals(error.code()) ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
            .body(toJson(error.code(), error.getMessage()));
    }

    @ExceptionHandler(Settings.SettingException.class)
    public ResponseEntity<String> handleSettingException(Settings.SettingException error) {
        return ResponseEntity.status(error.getStatusCode())
            .contentType(MediaType.APPLICATION_JSON)
            .body(toJson(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<String> handleIllegalArgument(IllegalArgumentException error) {
        return ResponseEntity.badRequest()
            .contentType(MediaType.APPLICATION_JSON)
            .body(toJson("INVALID_ARGUMENT", error.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<String> handleMaxUploadSize() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
            .contentType(MediaType.APPLICATION_JSON)
            .body(toJson("FILE_TOO_LARGE", "文件超过大小限制"));
    }

    private String toJson(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", code);
        body.put("error_message", message == null ? "请求失败" : message);
        return json.writeValueAsString(body);
    }
}
