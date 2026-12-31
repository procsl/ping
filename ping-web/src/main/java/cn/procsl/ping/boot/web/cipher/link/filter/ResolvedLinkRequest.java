package cn.procsl.ping.boot.web.cipher.link.filter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record ResolvedLinkRequest(
    String path,
    Map<String, String> pathParams,
    Map<String, List<String>> queryParams,
    String queryString,
    Map<String, List<String>> parameters
) {

    public ResolvedLinkRequest {
        pathParams = pathParams == null
            ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(pathParams));
        queryParams = copyParams(queryParams);
        parameters = copyParams(parameters);
    }

    private static Map<String, List<String>> copyParams(Map<String, List<String>> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> copy = new LinkedHashMap<>();
        input.forEach((key, values) ->
            copy.put(key, values == null ? List.of() : List.copyOf(values)));
        return Collections.unmodifiableMap(copy);
    }
}
