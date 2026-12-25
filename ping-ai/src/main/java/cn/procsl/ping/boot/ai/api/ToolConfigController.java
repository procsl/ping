package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.ServiceException;
import cn.procsl.ping.boot.ai.core.ToolSettingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 全局工具确认配置接口。 */
@RestController
@RequestMapping("/v1/ai/tool-configs")
public class ToolConfigController {

    private final ToolSettingService tools;

    public ToolConfigController(ToolSettingService tools) {
        this.tools = tools;
    }

    @GetMapping
    public List<ToolSettingService.ToolConfig> list() {
        return tools.listGlobal();
    }

    @PutMapping
    public List<ToolSettingService.ToolConfig> update(
        @RequestBody(required = false) ToolConfigUpdate body) {
        return tools.updateGlobal(body == null ? null : body.tools());
    }

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<Map<String, Object>> handleServiceException(ServiceException error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", error.getCode());
        body.put("error_message", error.getMessage());
        return ResponseEntity.status(error.getStatusCode()).body(body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(
        IllegalArgumentException error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", "INVALID_ARGUMENT");
        body.put("error_message", error.getMessage());
        return ResponseEntity.badRequest().body(body);
    }

    public record ToolConfigUpdate(Map<String, Boolean> tools) {
    }
}
