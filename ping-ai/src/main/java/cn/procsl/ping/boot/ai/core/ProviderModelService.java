package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.domain.ModelConfig;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 从 OpenAI 兼容供应商的 /models 接口拉取可用模型列表。 */
@Service
public class ProviderModelService {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final ModelConfigService models;
    private final JsonMapper json;
    private final HttpClient httpClient;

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
        String apiKey = query.apiKey() == null || query.apiKey().isBlank()
            ? (existing == null ? "" : existing.getApiKey()) : query.apiKey();
        return fetch(ModelConfigService.normalizeBaseUrl(baseUrl), apiKey);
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
                    result.putIfAbsent(id, new ProviderModel(id, id));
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
            String name = firstNonBlank(text(item, "display_name"), text(item, "name"),
                text(item, "magpie_label"), id);
            result.putIfAbsent(id, new ProviderModel(id, name));
        }
        return List.copyOf(result.values());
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

    public record ProviderModelQuery(String baseUrl, String apiKey, Long configId) {
    }

    public record ProviderModel(String id, String name) {
    }
}
