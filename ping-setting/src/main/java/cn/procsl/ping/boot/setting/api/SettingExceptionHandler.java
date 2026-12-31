package cn.procsl.ping.boot.setting.api;

import cn.procsl.ping.boot.setting.service.Settings;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice(basePackages = "cn.procsl.ping.boot.setting.api")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SettingExceptionHandler {

    private final JsonMapper json;

    public SettingExceptionHandler(JsonMapper json) {
        this.json = json;
    }

    @ExceptionHandler(Settings.SettingException.class)
    public ResponseEntity<String> handleSettingException(Settings.SettingException error) {
        return ResponseEntity.status(error.getStatusCode())
            .contentType(MediaType.APPLICATION_JSON)
            .body(this.toJson(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<String> handleIllegalArgument(IllegalArgumentException error) {
        return ResponseEntity.badRequest()
            .contentType(MediaType.APPLICATION_JSON)
            .body(this.toJson("INVALID_ARGUMENT", error.getMessage()));
    }

    private String toJson(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", code);
        body.put("error_message", message == null ? "请求失败" : message);
        return this.json.writeValueAsString(body);
    }
}
