package cn.procsl.ping.boot.ai.agent;
import cn.procsl.ping.boot.ai.common.ServiceException;

import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.ai.domain.ModelConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Agent 配置的增删改查与校验。 */
@Service
@Transactional
public class AgentConfigService {

    private final JpaRepository<AgentConfig, Long> agents;
    private final JpaRepository<ModelConfig, Long> models;

    public AgentConfigService(JpaRepository<AgentConfig, Long> agents,
                              JpaRepository<ModelConfig, Long> models) {
        this.agents = Objects.requireNonNull(agents, "agentRepository 不能为空");
        this.models = Objects.requireNonNull(models, "modelRepository 不能为空");
    }

    @Transactional(readOnly = true)
    public List<AgentConfig> findAll() {
        return agents.findAll().stream()
            .sorted(Comparator.comparing(AgentConfig::getId))
            .toList();
    }

    @Transactional(readOnly = true)
    public AgentConfig findFirst() {
        return agents.findAll().stream()
            .min(Comparator.comparing(AgentConfig::getId))
            .orElse(null);
    }

    @Transactional(readOnly = true)
    public AgentConfig find(Long id) {
        AgentConfig config = findOrNull(id);
        if (config == null) {
            throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + id);
        }
        return config;
    }

    @Transactional(readOnly = true)
    public AgentConfig findOrNull(Long id) {
        return id == null ? null : agents.findById(id).orElse(null);
    }

    public AgentConfig create(AgentCommand command) {
        AgentCommand value = validate(command);
        Instant now = Instant.now();
        AgentConfig config = new AgentConfig();
        apply(config, value);
        config.setCreatedAt(now);
        config.setUpdatedAt(now);
        return agents.save(config);
    }

    public AgentConfig update(Long id, AgentCommand command) {
        AgentConfig config = find(id);
        AgentCommand value = validate(command);
        apply(config, value);
        config.setUpdatedAt(Instant.now());
        return agents.save(config);
    }

    public void delete(Long id) {
        AgentConfig config = find(id);
        agents.delete(config);
    }

    private static void apply(AgentConfig config, AgentCommand value) {
        config.setName(value.name());
        config.setAvatar(value.avatar());
        config.setSystemPrompt(value.systemPrompt());
        config.setModelId(value.modelId());
    }

    private AgentCommand validate(AgentCommand command) {
        if (command == null) {
            throw invalid("请求体不能为空");
        }
        String name = requireText(command.name(), "name");
        String avatar = value(command.avatar());
        if (name.length() > 100) {
            throw invalid("name 长度不能超过 100");
        }
        if (avatar.length() > 1024) {
            throw invalid("avatar 长度不能超过 1024");
        }
        String systemPrompt = value(command.systemPrompt());
        Long modelId = requireModel(command.modelId());
        return new AgentCommand(name, avatar, systemPrompt, modelId);
    }

    private Long requireModel(Long modelId) {
        if (modelId == null) {
            return null;
        }
        ModelConfig model = models.findById(modelId)
            .orElseThrow(() -> new ServiceException(404, "MODEL_NOT_FOUND",
                "模型配置不存在: " + modelId));
        return model.getId();
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw invalid(field + " 不能为空");
        }
        return value.trim();
    }

    private static String value(String value) {
        return value == null ? "" : value.trim();
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }

    public record AgentCommand(String name, String avatar, String systemPrompt,
                               Long modelId) {
    }
}
