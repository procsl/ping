package cn.procsl.ping.boot.web.cipher.link.filter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record LinkMetadata(
    String path,
    Map<String, String> pathParams,
    Map<String, List<String>> params
) {

    public static final String PATH = "path";
    public static final String PATH_PARAMS = "path_params";
    public static final String PARAMS = "params";

    public LinkMetadata {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("加密链接缺少 path");
        }
        pathParams = copyPathParams(pathParams);
        params = copyParams(params);
    }

    public static LinkMetadata from(Map<String, Object> metadata) {
        if (metadata == null) {
            throw new IllegalArgumentException("加密链接缺少元数据");
        }
        Object path = metadata.get(PATH);
        if (!(path instanceof String pathValue) || pathValue.isBlank()) {
            throw new IllegalArgumentException("加密链接缺少 path");
        }
        return new LinkMetadata(pathValue,
            parsePathParams(metadata.get(PATH_PARAMS)),
            parseParams(metadata.get(PARAMS)));
    }

    public Map<String, Object> toMap() {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(PATH, path);
        metadata.put(PATH_PARAMS, new LinkedHashMap<>(pathParams));
        Map<String, List<String>> copiedParams = new LinkedHashMap<>();
        params.forEach((key, values) -> copiedParams.put(key, List.copyOf(values)));
        metadata.put(PARAMS, copiedParams);
        return metadata;
    }

    private static Map<String, String> parsePathParams(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object raw = entry.getValue();
            if (raw instanceof Iterable<?> iterable) {
                for (Object item : iterable) {
                    if (item != null) {
                        result.put(key, String.valueOf(item));
                        break;
                    }
                }
            } else if (raw != null) {
                result.put(key, String.valueOf(raw));
            }
        }
        return result;
    }

    private static Map<String, List<String>> parseParams(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            List<String> values = new ArrayList<>();
            Object raw = entry.getValue();
            if (raw instanceof Iterable<?> iterable) {
                for (Object item : iterable) {
                    if (item != null) {
                        values.add(String.valueOf(item));
                    }
                }
            } else if (raw != null) {
                values.add(String.valueOf(raw));
            }
            if (!values.isEmpty()) {
                result.put(key, values);
            }
        }
        return result;
    }

    private static Map<String, String> copyPathParams(Map<String, String> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(input));
    }

    private static Map<String, List<String>> copyParams(Map<String, List<String>> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> copy = new LinkedHashMap<>();
        input.forEach((key, values) -> {
            List<String> copied = values == null ? List.of() : List.copyOf(values);
            if (!copied.isEmpty()) {
                copy.put(key, copied);
            }
        });
        return Collections.unmodifiableMap(copy);
    }

    public Set<String> paramNames() {
        return new LinkedHashSet<>(params.keySet());
    }
}
