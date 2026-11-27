package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.service.ConfigService;
import cn.procsl.ping.boot.ai.service.ConfigService.ConfigView;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 配置 REST（2026-11-27）：读/改可设置项——当前模型、默认系统提示词；
 * 模型列表由模型供应商 /v1/models 加载后一并返回，供前端下拉选择。
 * JSON SNAKE_CASE 由全局策略处理（system_prompt）。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/v1/ai/config")
public class ConfigController {

    final ConfigService configService;

    /**
     * 完整配置视图：model + system_prompt + models
     */
    @GetMapping
    public ConfigView get() {
        return configService.view();
    }

    /**
     * 修改设置（字段可选，非空才更新）；成功返回更新后的完整视图
     */
    @PutMapping
    @ResponseStatus(HttpStatus.OK)
    public ConfigView update(@RequestBody ConfigUpdate body) {
        return configService.update(body.model(), body.systemPrompt());
    }

    /**
     * 更新请求体（JSON SNAKE_CASE：system_prompt）
     */
    public record ConfigUpdate(String model, String systemPrompt) {
    }
}
