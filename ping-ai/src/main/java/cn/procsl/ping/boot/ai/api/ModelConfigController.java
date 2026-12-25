package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.ModelConfigService;
import cn.procsl.ping.boot.ai.core.ProviderModelService;
import cn.procsl.ping.boot.ai.core.ServiceException;
import cn.procsl.ping.boot.ai.domain.ModelConfig;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 模型配置接口。 */
@RestController
@RequestMapping("/v1/ai/model-configs")
public class ModelConfigController {

    private final ModelConfigService models;
    private final ProviderModelService providerModels;

    public ModelConfigController(ModelConfigService models,
                                 ProviderModelService providerModels) {
        this.models = models;
        this.providerModels = providerModels;
    }

    @GetMapping
    public List<ModelConfigView> list() {
        return models.findAll().stream().map(ModelConfigController::view).toList();
    }

    @GetMapping("/{id}")
    public ModelConfigView get(@PathVariable Long id) {
        return view(models.find(id));
    }

    @GetMapping("/{id}/models")
    public List<ProviderModelView> providerModels(@PathVariable Long id) {
        return toProviderModelViews(providerModels.listForConfig(id));
    }

    @PostMapping("/models")
    public List<ProviderModelView> providerModels(
        @RequestBody(required = false) ProviderModelService.ProviderModelQuery body) {
        return toProviderModelViews(providerModels.listForDraft(body));
    }

    @GetMapping("/catalog")
    public List<ProviderCatalogGroupView> catalog(@RequestParam(defaultValue = "false") boolean refresh) {
        return providerModels.catalog(refresh).stream()
            .map(group -> new ProviderCatalogGroupView(
                group.configId(), group.providerName(), group.baseUrl(),
                group.defaultModel(), group.error(), toProviderModelViews(group.models())))
            .toList();
    }

    @PostMapping
    public ResponseEntity<ModelConfigView> create(
        @RequestBody(required = false) ModelConfigService.ModelCommand body) {
        ModelConfig created = models.create(body);
        return ResponseEntity.status(HttpStatus.CREATED).body(view(created));
    }

    @PutMapping("/{id}")
    public ModelConfigView update(@PathVariable Long id,
                                  @RequestBody(required = false) ModelConfigService.ModelCommand body) {
        return view(models.update(id, body));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        models.delete(id);
    }

    private static ModelConfigView view(ModelConfig config) {
        return new ModelConfigView(
            config.getId(),
            config.getName(),
            config.getBaseUrl(),
            config.getModel(),
            config.getTemperature(),
            mask(config.getApiKey()),
            config.getApiKey() != null && !config.getApiKey().isBlank(),
            config.getCreatedAt(),
            config.getUpdatedAt());
    }

    private static List<ProviderModelView> toProviderModelViews(
        List<ProviderModelService.ProviderModel> models) {
        return models.stream()
            .map(item -> new ProviderModelView(
                item.id(), item.name(), item.ownedBy(), item.contextWindow(),
                item.inputModalities(), item.reasoning(), item.reasoningEfforts(),
                item.toolCall(), item.free(), item.hasCapabilityMetadata()))
            .toList();
    }

    private static String mask(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return "";
        }
        if (apiKey.length() <= 4) {
            return "****";
        }
        return "****" + apiKey.substring(apiKey.length() - 4);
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

    public record ModelConfigView(Long id, String name, String baseUrl, String model,
                                  Double temperature, String apiKeyMasked,
                                  boolean hasApiKey, Instant createdAt, Instant updatedAt) {
    }

    public record ProviderModelView(String id, String name, String ownedBy,
                                    Long contextWindow, List<String> inputModalities,
                                    Boolean reasoning, List<String> reasoningEfforts,
                                    Boolean toolCall, Boolean free,
                                    boolean hasCapabilityMetadata) {
    }

    public record ProviderCatalogGroupView(Long configId, String providerName, String baseUrl,
                                           String defaultModel, String error,
                                           List<ProviderModelView> models) {
    }
}
