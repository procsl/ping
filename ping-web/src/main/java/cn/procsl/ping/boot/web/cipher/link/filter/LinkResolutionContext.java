package cn.procsl.ping.boot.web.cipher.link.filter;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record LinkResolutionContext(
    String pathTemplate,
    Map<String, String> pathParams,
    Map<String, List<String>> linkParams,
    Map<String, List<String>> requestParams,
    String suffix,
    HttpServletRequest request
) {

    public LinkResolutionContext {
        pathParams = pathParams == null
            ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(pathParams));
        linkParams = copyParams(linkParams);
        requestParams = copyParams(requestParams);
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
