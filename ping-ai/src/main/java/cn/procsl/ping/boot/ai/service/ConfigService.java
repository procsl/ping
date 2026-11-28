package cn.procsl.ping.boot.ai.service;

import cn.procsl.ping.boot.ai.domain.AiConfig;
import cn.procsl.ping.boot.ai.domain.repository.AiConfigRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 配置（config REST：当前可改 model 与默认系统提示词；
 * 模型列表从模型供应商 /v1/models 实时加载，供前端下拉选择）。
 *
 * <p>约定：表里无行即用 properties 缺省值（Q5 配置只用 properties），
 * 修改才落库；提示词读写归 PromptService，本服务只做编排。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConfigService {

    /**
     * ai_config 唯一键：当前模型
     */
    static final String KEY_MODEL = "model";

    /**
     * 模型列表缓存 TTL（供应商本地可达，60s 足够；失败期间返回上次结果）
     */
    static final long MODELS_CACHE_TTL_MS = 60_000;

    final AiConfigRepository configRepository;
    final PromptService promptService;
    final ObjectMapper objectMapper;

    @Value("${spring.ai.openai.base-url:http://127.0.0.1:8888}")
    String baseUrl;

    @Value("${spring.ai.openai.api-key:}")
    String apiKey;

    /**
     * 缺省模型（properties 配置，表里无 model 行时生效）
     */
    @Value("${spring.ai.openai.chat.options.model:}")
    String defaultModel;

    /**
     * 模型列表缓存（volatile：读多写少，无锁够用）
     */
    volatile List<ModelItem> modelsCache;
    volatile long modelsCacheAt;

    /**
     * 当前生效模型（properties 缺省 → ai_config 覆盖）
     */
    @Transactional(readOnly = true)
    public String currentModel() {
        return configRepository.findAll().stream()
            .filter(c -> KEY_MODEL.equals(c.getConfigKey()))
            .map(AiConfig::getConfigValue)
            .filter(v -> v != null && !v.isBlank())
            .findFirst()
            .orElse(defaultModel);
    }

    /**
     * 完整配置视图：模型 + 默认系统提示词 + 供应商模型列表
     */
    @Transactional(readOnly = true)
    public ConfigView view() {
        return new ConfigView(currentModel(), promptService.defaultPrompt("chat"), listModels());
    }

    /**
     * 修改设置（字段可选，非空才更新；模型下轮对话生效，提示词下次取历史即生效）
     */
    @Transactional
    public ConfigView update(String model, String systemPrompt) {
        if (model == null && systemPrompt == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "model 与 system_prompt 至少提供一个");
        }
        if (model != null) {
            saveModel(model.trim());
        }
        if (systemPrompt != null) {
            promptService.updateDefaultPrompt(systemPrompt);
        }
        return view();
    }

    void saveModel(String model) {
        if (model.isEmpty() || model.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "model 长度须在 1~200 之间");
        }
        LocalDateTime now = LocalDateTime.now();
        AiConfig row = configRepository.findAll().stream()
            .filter(c -> KEY_MODEL.equals(c.getConfigKey()))
            .findFirst()
            .orElseGet(() -> {
                AiConfig created = new AiConfig();
                created.setConfigKey(KEY_MODEL);
                created.setCreateDate(now);
                return created;
            });
        row.setConfigValue(model);
        row.setUpdateDate(now);
        configRepository.save(row);
    }

    /**
     * 供应商模型列表（60s 缓存；供应商不可达时返回上次成功结果，绝不让 config 接口失败）
     */
    public List<ModelItem> listModels() {
        long now = System.currentTimeMillis();
        List<ModelItem> cached = modelsCache;
        if (cached != null && now - modelsCacheAt < MODELS_CACHE_TTL_MS) {
            return cached;
        }
        try {
            List<ModelItem> items = fetchModels();
            modelsCache = items;
            modelsCacheAt = System.currentTimeMillis();
            return items;
        } catch (Exception e) {
            log.warn("模型列表加载失败，沿用缓存: {}", e.getMessage());
            return cached != null ? cached : List.of();
        }
    }

    List<ModelItem> fetchModels() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(5));
        RestClient client = RestClient.builder()
            .baseUrl(baseUrl)
            .requestFactory(factory)
            .defaultHeader("Authorization", "Bearer " + apiKey)
            .build();
        String body = client.get().uri("/v1/models").retrieve().body(String.class);
        JsonNode data = objectMapper.readTree(body).path("data");
        List<ModelItem> items = new ArrayList<>();
        for (JsonNode item : data) {
            String id = item.path("id").asText("");
            if (id.isEmpty()) {
                continue;
            }
            // 供应商带 display_name（如 MiMo-V2.6-Flash），无则回退 id
            String name = item.path("display_name").asText("");
            items.add(new ModelItem(id, name.isEmpty() ? id : name));
        }
        return items;
    }

    /**
     * config 视图（JSON SNAKE_CASE：system_prompt）
     */
    public record ConfigView(String model, String systemPrompt, List<ModelItem> models) {
    }

    /**
     * 一个可选模型
     */
    public record ModelItem(String id, String name) {
    }
}
