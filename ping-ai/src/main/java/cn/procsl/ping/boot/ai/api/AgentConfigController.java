package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.AgentConfigService;
import cn.procsl.ping.boot.ai.core.ServiceException;
import cn.procsl.ping.boot.ai.domain.AgentConfig;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Agent 配置接口。 */
@RestController
@RequestMapping("/v1/ai/agent-configs")
public class AgentConfigController {

    private final AgentConfigService agents;

    public AgentConfigController(AgentConfigService agents) {
        this.agents = agents;
    }

    @GetMapping
    public List<AgentConfigView> listAgentConfigs() {
        return agents.findAll().stream().map(AgentConfigController::view).toList();
    }

    @GetMapping("/{id}")
    public AgentConfigView getAgentConfig(@PathVariable Long id) {
        return view(agents.find(id));
    }

    @PostMapping
    public ResponseEntity<AgentConfigView> createAgentConfig(
        @RequestBody(required = false) AgentConfigService.AgentCommand body) {
        AgentConfig created = agents.create(body);
        return ResponseEntity.status(HttpStatus.CREATED).body(view(created));
    }

    @PutMapping("/{id}")
    public AgentConfigView updateAgentConfig(@PathVariable Long id,
                                  @RequestBody(required = false) AgentConfigService.AgentCommand body) {
        return view(agents.update(id, body));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAgentConfig(@PathVariable Long id) {
        agents.delete(id);
    }

    private static AgentConfigView view(AgentConfig config) {
        return new AgentConfigView(
            config.getId(),
            config.getName(),
            config.getAvatar(),
            config.getSystemPrompt(),
            config.getModelId(),
            config.isDefaultAgent(),
            config.getCreatedAt(),
            config.getUpdatedAt());
    }

    public record AgentConfigView(Long id, String name, String avatar, String systemPrompt,
                                  Long modelId, boolean defaultAgent,
                                  Instant createdAt, Instant updatedAt) {
    }
}
