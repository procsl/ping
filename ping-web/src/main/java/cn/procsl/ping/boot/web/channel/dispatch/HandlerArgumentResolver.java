package cn.procsl.ping.boot.web.channel.dispatch;

import cn.procsl.ping.boot.web.channel.annotation.PathVariable;
import cn.procsl.ping.boot.web.channel.annotation.QueryParam;
import cn.procsl.ping.boot.web.channel.outbound.Requester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

final class HandlerArgumentResolver {

    private final JsonMapper json;

    HandlerArgumentResolver(JsonMapper json) {
        this.json = json;
    }

    Object[] resolve(Method method, Exchange exchange, String path) {
        Parameter[] declared = method.getParameters();
        Object[] args = new Object[declared.length];
        Map<String, String> queryParameters = null;
        for (int index = 0; index < declared.length; index++) {
            Parameter parameter = declared[index];
            QueryParam queryParam = parameter.getAnnotation(QueryParam.class);
            if (queryParam != null) {
                if (queryParameters == null) {
                    queryParameters = parseQuery(path);
                }
                args[index] = resolveQuery(parameter, queryParam, queryParameters);
                continue;
            }
            PathVariable pathVariable = parameter.getAnnotation(PathVariable.class);
            if (pathVariable != null) {
                args[index] = resolvePath(parameter, pathVariable, exchange);
                continue;
            }
            args[index] = resolvePayload(parameter.getType(), exchange);
        }
        return args;
    }

    private Object resolveQuery(Parameter parameter, QueryParam queryParam,
                                Map<String, String> queryParameters) {
        String value = queryParameters.get(queryParam.value());
        if (value == null || value.isEmpty()) {
            value = queryParam.defaultValue();
        }
        if (value == null || value.isEmpty()) {
            Class<?> type = parameter.getType();
            if (type == int.class) return 0;
            if (type == long.class) return 0L;
            if (type == boolean.class) return false;
            return null;
        }
        if (parameter.getType() == String.class) {
            return value;
        }
        return json.convertValue(value, parameter.getType());
    }

    private Object resolvePath(Parameter parameter, PathVariable pathVariable,
                               Exchange exchange) {
        String value = exchange.parameters().pathVariables().get(pathVariable.value());
        if (value == null) {
            throw new IllegalArgumentException("缺少路径参数: " + pathVariable.value());
        }
        if (parameter.getType() == String.class) {
            return value;
        }
        return json.convertValue(value, parameter.getType());
    }

    private Object resolvePayload(Class<?> type, Exchange exchange) {
        if (type == Exchange.Parameters.class) {
            return exchange.parameters();
        }
        if (type == Requester.class) {
            return exchange.requester();
        }
        if (type == JsonNode.class) {
            return exchange.parameters().body();
        }
        return convertBody(type, exchange);
    }

    private Object convertBody(Class<?> type, Exchange exchange) {
        JsonNode body = exchange.parameters().body();
        if (body == null || body.isNull()) {
            return null;
        }
        return json.convertValue(body, type);
    }

    private static Map<String, String> parseQuery(String path) {
        int queryIndex = path.indexOf('?');
        if (queryIndex < 0 || queryIndex == path.length() - 1) {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (String pair : path.substring(queryIndex + 1).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            values.putIfAbsent(URLDecoder.decode(key, StandardCharsets.UTF_8),
                URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return values;
    }
}
