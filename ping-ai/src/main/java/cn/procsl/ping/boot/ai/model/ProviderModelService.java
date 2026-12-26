package cn.procsl.ping.boot.ai.model;
import cn.procsl.ping.boot.ai.common.ServiceException;

import cn.procsl.ping.boot.ai.domain.ModelConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 从 OpenAI 兼容供应商的 /models 接口拉取可用模型列表与可选能力元数据。 */
@Service
public class ProviderModelService {

    private static final Logger log = LoggerFactory.getLogger(ProviderModelService.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration CATALOG_TTL = Duration.ofSeconds(45);

    private final ModelConfigService models;
    private final JsonMapper json;
    private final HttpClient httpClient;
    private final Map<Long, CachedModels> catalogCache = new ConcurrentHashMap<>();

    public ProviderModelService(ModelConfigService models, JsonMapper json) {
        this.models = Objects.requireNonNull(models, "modelConfigService 不能为空");
        this.json = Objects.requireNonNull(json, "jsonMapper 不能为空");
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    }

    public List<ProviderModel> listForConfig(Long id) {
        ModelConfig config = models.find(id);
        return fetch(config.getBaseUrl(), config.getApiKey());
    }

    public List<ProviderModel> listForDraft(ProviderModelQuery query) {
        if (query == null) {
            throw invalid("请求体不能为空");
        }
        ModelConfig existing = query.configId() == null ? null : models.find(query.configId());
        String baseUrl = query.baseUrl() == null || query.baseUrl().isBlank()
            ? (existing == null ? null : existing.getBaseUrl()) : query.baseUrl();
        String normalizedBaseUrl = ModelConfigService.normalizeBaseUrl(baseUrl);
        String apiKey = query.apiKey();
        if (apiKey == null || apiKey.isBlank()) {
            boolean sameBaseUrl = existing != null && existing.getBaseUrl() != null
                && sameBaseUrl(normalizedBaseUrl, existing.getBaseUrl());
            apiKey = sameBaseUrl ? existing.getApiKey() : "";
        }
        return fetch(normalizedBaseUrl, apiKey);
    }

    public List<ProviderCatalogGroup> catalog(boolean refresh) {
        List<ModelConfig> configs = models.findAll();
        if (configs.isEmpty()) {
            return List.of();
        }
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<ProviderCatalogGroup>> futures = configs.stream()
                .map(config -> CompletableFuture.supplyAsync(
                    () -> catalogGroup(config, refresh), executor))
                .toList();
            return futures.stream().map(CompletableFuture::join).toList();
        }
    }

    private ProviderCatalogGroup catalogGroup(ModelConfig config, boolean refresh) {
        try {
            List<ProviderModel> fetched = refresh
                ? fetchAndCache(config)
                : fetchCached(config);
            List<ProviderModel> merged = ensureDefaultModel(fetched, config.getModel());
            return new ProviderCatalogGroup(config.getId(), config.getName(), config.getBaseUrl(),
                config.getModel(), null, merged);
        } catch (RuntimeException error) {
            log.warn("拉取供应商 {} 模型目录失败: {}", config.getName(), errorMessage(error));
            List<ProviderModel> fallback = config.getModel() == null || config.getModel().isBlank()
                ? List.of() : List.of(ProviderModel.basic(config.getModel()));
            return new ProviderCatalogGroup(config.getId(), config.getName(), config.getBaseUrl(),
                config.getModel(), errorMessage(error), fallback);
        }
    }

    private static List<ProviderModel> ensureDefaultModel(List<ProviderModel> fetched, String defaultModel) {
        if (defaultModel == null || defaultModel.isBlank()) {
            return fetched;
        }
        boolean exists = fetched.stream().anyMatch(item -> defaultModel.equals(item.id()));
        if (exists) {
            return fetched;
        }
        List<ProviderModel> merged = new ArrayList<>(fetched.size() + 1);
        merged.add(ProviderModel.basic(defaultModel));
        merged.addAll(fetched);
        return List.copyOf(merged);
    }

    public List<String> cachedInputModalities(Long configId, String modelName) {
        if (configId == null || modelName == null || modelName.isBlank()) {
            return null;
        }
        CachedModels cached = catalogCache.get(configId);
        if (cached == null || !cached.expiresAt().isAfter(Instant.now())) {
            return null;
        }
        ModelConfig config = models.findOrNull(configId);
        if (config == null || !Objects.equals(cached.updatedAt(), config.getUpdatedAt())) {
            return null;
        }
        return cached.models().stream()
            .filter(item -> modelName.equals(item.id()))
            .findFirst()
            .map(ProviderModel::inputModalities)
            .map(list -> list.stream().map(item -> item.toLowerCase(Locale.ROOT)).toList())
            .orElse(null);
    }

    private List<ProviderModel> fetchCached(ModelConfig config) {
        Instant now = Instant.now();
        CachedModels cached = catalogCache.get(config.getId());
        if (cached != null && cached.expiresAt().isAfter(now)
            && Objects.equals(cached.updatedAt(), config.getUpdatedAt())) {
            return cached.models();
        }
        return fetchAndCache(config);
    }

    private List<ProviderModel> fetchAndCache(ModelConfig config) {
        List<ProviderModel> fetched = fetch(config.getBaseUrl(), config.getApiKey());
        catalogCache.put(config.getId(), new CachedModels(config.getUpdatedAt(),
            Instant.now().plus(CATALOG_TTL), fetched));
        return fetched;
    }

    private static boolean sameBaseUrl(String left, String right) {
        return stripTrailingSlashes(left).equals(stripTrailingSlashes(right));
    }

    private static String stripTrailingSlashes(String value) {
        String result = value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private List<ProviderModel> fetch(String baseUrl, String apiKey) {
        String normalized = baseUrl == null ? "" : baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        List<String> errors = new ArrayList<>();
        for (String url : candidateUrls(normalized)) {
            try {
                HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Accept", "application/json")
                    .GET();
                if (apiKey != null && !apiKey.isBlank()) {
                    request.header("Authorization", "Bearer " + apiKey);
                }
                HttpResponse<String> response = httpClient.send(request.build(),
                    HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    return parse(response.body());
                }
                errors.add(url + " -> HTTP " + response.statusCode());
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new ServiceException(502, "PROVIDER_ERROR", "拉取供应商模型被中断");
            } catch (RuntimeException | java.io.IOException error) {
                errors.add(url + " -> " + errorMessage(error));
            }
        }
        throw new ServiceException(502, "PROVIDER_ERROR",
            "拉取供应商模型失败: " + String.join("; ", errors));
    }

    private static List<String> candidateUrls(String baseUrl) {
        if (baseUrl.endsWith("/models")) {
            return List.of(baseUrl);
        }
        if (baseUrl.endsWith("/v1")) {
            return List.of(baseUrl + "/models");
        }
        return List.of(baseUrl + "/models", baseUrl + "/v1/models");
    }

    private List<ProviderModel> parse(String body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (RuntimeException error) {
            throw new ServiceException(502, "PROVIDER_ERROR",
                "供应商模型列表响应不是合法 JSON: " + errorMessage(error));
        }
        JsonNode data = root.isArray() ? root : root.path("data");
        if (!data.isArray()) {
            throw new ServiceException(502, "PROVIDER_ERROR",
                "供应商模型列表响应缺少 data 数组");
        }
        Map<String, ProviderModel> result = new LinkedHashMap<>();
        for (JsonNode item : data) {
            if (item.isString()) {
                String id = item.asString();
                if (!id.isBlank()) {
                    result.putIfAbsent(id, ProviderModel.basic(id));
                }
                continue;
            }
            if (!item.isObject()) {
                continue;
            }
            String id = text(item, "id");
            if (id == null || id.isBlank()) {
                continue;
            }
            String name = firstNonBlank(text(item, "magpie_label"), text(item, "display_name"),
                text(item, "name"), id);
            List<String> supportedParameters = stringList(item.path("supported_parameters"));
            result.putIfAbsent(id, new ProviderModel(
                id, name,
                text(item, "owned_by"),
                contextWindow(item),
                inputModalities(item),
                reasoning(item, supportedParameters),
                reasoningEfforts(item),
                toolCall(item, supportedParameters),
                item.path("free").isBoolean() ? item.path("free").asBoolean() : null));
        }
        return List.copyOf(result.values());
    }

    private static Long contextWindow(JsonNode item) {
        Long direct = longValue(item.get("context_window"));
        if (direct == null) {
            direct = longValue(item.get("context_length"));
        }
        if (direct != null) {
            return direct;
        }
        return longValue(item.path("limit").get("context"));
    }

    private static Long longValue(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isNumber()) {
            long value = node.asLong();
            return value > 0 ? value : null;
        }
        if (node.isString()) {
            try {
                long value = Long.parseLong(node.asString().trim());
                return value > 0 ? value : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static List<String> inputModalities(JsonNode item) {
        JsonNode raw = item.path("modalities").get("input");
        if (raw == null || !raw.isArray()) {
            raw = item.path("architecture").get("input_modalities");
        }
        List<String> values = stringList(raw);
        if (values == null) {
            return null;
        }
        List<String> normalized = new ArrayList<>();
        for (String value : values) {
            String modality = normalizeModality(value);
            if (modality != null && !normalized.contains(modality)) {
                normalized.add(modality);
            }
        }
        return List.copyOf(normalized);
    }

    private static String normalizeModality(String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.equals("text") || v.equals("image") || v.equals("audio")
            || v.equals("video") || v.equals("pdf")) {
            return v;
        }
        if (v.startsWith("image/")) {
            return "image";
        }
        if (v.startsWith("audio/")) {
            return "audio";
        }
        if (v.startsWith("video/")) {
            return "video";
        }
        if (v.equals("application/pdf")) {
            return "pdf";
        }
        return null;
    }

    private static Boolean reasoning(JsonNode item, List<String> supportedParameters) {
        JsonNode value = item.get("reasoning");
        if (value != null && value.isBoolean()) {
            return value.asBoolean();
        }
        JsonNode capability = item.path("capabilities").get("reasoning");
        if (capability != null && capability.isBoolean()) {
            return capability.asBoolean();
        }
        if (capability != null && capability.isObject() && capability.get("supported") != null
            && capability.get("supported").isBoolean()) {
            return capability.get("supported").asBoolean();
        }
        if (supportedParameters != null) {
            return supportedParameters.contains("reasoning");
        }
        return null;
    }

    private static Boolean toolCall(JsonNode item, List<String> supportedParameters) {
        JsonNode value = item.get("tool_call");
        if (value != null && value.isBoolean()) {
            return value.asBoolean();
        }
        JsonNode capability = item.path("capabilities").get("tools");
        if (capability != null && capability.isBoolean()) {
            return capability.asBoolean();
        }
        if (capability != null && capability.isObject() && capability.get("supported") != null
            && capability.get("supported").isBoolean()) {
            return capability.get("supported").asBoolean();
        }
        if (supportedParameters != null) {
            return supportedParameters.contains("tools");
        }
        return null;
    }

    private static List<String> reasoningEfforts(JsonNode item) {
        JsonNode raw = item.get("reasoning_levels");
        if (raw == null || !raw.isArray()) {
            raw = item.get("supported_reasoning_levels");
        }
        if (raw == null || !raw.isArray()) {
            return null;
        }
        List<String> efforts = new ArrayList<>();
        for (JsonNode entry : raw) {
            String effort = null;
            if (entry.isString()) {
                effort = entry.asString();
            } else if (entry.isObject()) {
                effort = firstNonBlank(text(entry, "effort"), text(entry, "id"), "");
            }
            if (effort != null && !effort.isBlank()) {
                String normalized = effort.trim().toLowerCase(Locale.ROOT);
                if (!efforts.contains(normalized)) {
                    efforts.add(normalized);
                }
            }
        }
        return List.copyOf(efforts);
    }

    private static List<String> stringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return null;
        }
        List<String> values = new ArrayList<>();
        for (JsonNode entry : node) {
            if (entry.isString() && !entry.asString().isBlank()) {
                values.add(entry.asString());
            }
        }
        return List.copyOf(values);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }

    private static String errorMessage(Throwable error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }

    private record CachedModels(Instant updatedAt, Instant expiresAt, List<ProviderModel> models) {
    }

    public record ProviderModelQuery(String baseUrl, String apiKey, Long configId) {
    }

    public record ProviderCatalogGroup(Long configId, String providerName, String baseUrl,
                                       String defaultModel, String error,
                                       List<ProviderModel> models) {
    }

    public record ProviderModel(String id, String name, String ownedBy,
                                Long contextWindow, List<String> inputModalities,
                                Boolean reasoning, List<String> reasoningEfforts,
                                Boolean toolCall, Boolean free) {
        static ProviderModel basic(String id) {
            return new ProviderModel(id, id, null, null, null, null, null, null, null);
        }

        public boolean hasCapabilityMetadata() {
            return contextWindow != null || inputModalities != null
                || reasoning != null || toolCall != null
                || (reasoningEfforts != null && !reasoningEfforts.isEmpty());
        }
    }
}
