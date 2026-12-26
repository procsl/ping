package cn.procsl.ping.boot.ai.model;
import cn.procsl.ping.boot.ai.common.ServiceException;

import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.ai.domain.ModelConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 模型配置的增删改查与校验。 */
@Service
@Transactional
public class ModelConfigService {

    private final JpaRepository<ModelConfig, Long> models;
    private final JpaRepository<AgentConfig, Long> agents;

    public ModelConfigService(JpaRepository<ModelConfig, Long> models,
                              JpaRepository<AgentConfig, Long> agents) {
        this.models = Objects.requireNonNull(models, "modelRepository 不能为空");
        this.agents = Objects.requireNonNull(agents, "agentRepository 不能为空");
    }

    @Transactional(readOnly = true)
    public List<ModelConfig> findAll() {
        return models.findAll().stream()
            .sorted(Comparator.comparing(ModelConfig::getId))
            .toList();
    }

    @Transactional(readOnly = true)
    public ModelConfig find(Long id) {
        ModelConfig config = findOrNull(id);
        if (config == null) {
            throw new ServiceException(404, "MODEL_NOT_FOUND", "模型配置不存在: " + id);
        }
        return config;
    }

    @Transactional(readOnly = true)
    public ModelConfig findOrNull(Long id) {
        return id == null ? null : models.findById(id).orElse(null);
    }

    public ModelConfig create(ModelCommand command) {
        ModelCommand value = validate(command);
        Instant now = Instant.now();
        ModelConfig config = new ModelConfig();
        apply(config, value);
        config.setApiKey(value.apiKey() == null ? "" : value.apiKey());
        config.setCreatedAt(now);
        config.setUpdatedAt(now);
        return models.save(config);
    }

    public ModelConfig update(Long id, ModelCommand command) {
        ModelConfig config = find(id);
        ModelCommand value = validate(command);
        apply(config, value);
        if (value.apiKey() != null && !value.apiKey().isBlank()) {
            config.setApiKey(value.apiKey());
        }
        config.setUpdatedAt(Instant.now());
        return models.save(config);
    }

    public void delete(Long id) {
        ModelConfig config = find(id);
        List<String> usingAgents = agents.findAll().stream()
            .filter(agent -> Objects.equals(agent.getModelId(), id))
            .map(AgentConfig::getName)
            .toList();
        if (!usingAgents.isEmpty()) {
            throw new ServiceException(409, "MODEL_IN_USE",
                "模型配置正在被 Agent 使用: " + String.join(", ", usingAgents));
        }
        models.delete(config);
    }

    private static void apply(ModelConfig config, ModelCommand value) {
        config.setName(value.name());
        config.setBaseUrl(value.baseUrl());
        config.setModel(value.model());
        config.setTemperature(value.temperature());
    }

    private static ModelCommand validate(ModelCommand command) {
        if (command == null) {
            throw invalid("请求体不能为空");
        }
        String name = requireText(command.name(), "name");
        String baseUrl = normalizeBaseUrl(command.baseUrl());
        String model = requireText(command.model(), "model");
        String apiKey = command.apiKey() == null ? null : command.apiKey().trim();
        requireLength(name, "name", 100);
        requireLength(baseUrl, "base_url", 500);
        requireLength(apiKey, "api_key", 500);
        requireLength(model, "model", 200);
        Double temperature = command.temperature();
        if (temperature != null && (temperature.isNaN() || temperature < 0 || temperature > 2)) {
            throw invalid("temperature 必须在 0 到 2 之间");
        }
        return new ModelCommand(name, baseUrl, apiKey, model, temperature);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw invalid(field + " 不能为空");
        }
        return value.trim();
    }

    private static void requireLength(String value, String field, int maxLength) {
        if (value != null && value.length() > maxLength) {
            throw invalid(field + " 长度不能超过 " + maxLength);
        }
    }

    static String normalizeBaseUrl(String value) {
        String baseUrl = requireText(value, "base_url");
        try {
            URI uri = URI.create(baseUrl);
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))
                || uri.getHost() == null || uri.getHost().isBlank()) {
                throw invalid("base_url 必须是合法的 http/https 地址");
            }
            return baseUrl;
        } catch (IllegalArgumentException error) {
            throw invalid("base_url 必须是合法的 http/https 地址");
        }
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }

    public record ModelCommand(String name, String baseUrl, String apiKey,
                               String model, Double temperature) {
    }
}
