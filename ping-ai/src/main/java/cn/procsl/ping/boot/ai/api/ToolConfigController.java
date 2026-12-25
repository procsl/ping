package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.ServiceException;
import cn.procsl.ping.boot.ai.core.ToolSettingService;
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
    public List<ToolSettingService.ToolConfig> listToolConfigs() {
        return tools.listGlobal();
    }

    @PutMapping
    public List<ToolSettingService.ToolConfig> updateToolConfigs(
        @RequestBody(required = false) ToolConfigUpdate body) {
        return tools.updateGlobal(body == null ? null : body.tools());
    }

    public record ToolConfigUpdate(Map<String, Boolean> tools) {
    }
}
