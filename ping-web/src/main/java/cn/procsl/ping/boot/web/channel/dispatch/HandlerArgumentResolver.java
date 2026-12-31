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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class HandlerArgumentResolver {

    private final JsonMapper json;

    HandlerArgumentResolver(JsonMapper json) {
        this.json = json;
    }

    Object[] resolve(Method method, Exchange exchange, String path) {
        Parameter[] declared = method.getParameters();
        Object[] args = new Object[declared.length];
        Map<String, List<String>> queryParameters = null;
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
            args[index] = resolvePayload(parameter, exchange);
        }
        return args;
    }

    private Object resolveQuery(Parameter parameter, QueryParam queryParam,
                                Map<String, List<String>> queryParameters) {
        List<String> values = queryParameters.get(queryParam.value());
        if (missing(values)) {
            String defaultValue = queryParam.defaultValue();
            if (defaultValue == null || defaultValue.isEmpty()) {
                return defaultValue(parameter.getType());
            }
            values = List.of(defaultValue);
        }
        Class<?> type = parameter.getType();
        if (type == String.class) {
            return values.get(0);
        }
        if (Iterable.class.isAssignableFrom(type) || type.isArray()) {
            return convert(values, parameter);
        }
        return convert(values.get(0), parameter);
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
        return convert(value, parameter);
    }

    private Object resolvePayload(Parameter parameter, Exchange exchange) {
        Class<?> type = parameter.getType();
        if (type == Exchange.Parameters.class) {
            return exchange.parameters();
        }
        if (type == Requester.class) {
            return exchange.requester();
        }
        if (type == JsonNode.class) {
            return exchange.parameters().body();
        }
        JsonNode body = exchange.parameters().body();
        if (body == null || body.isNull()) {
            return null;
        }
        return json.convertValue(body, json.constructType(parameter.getParameterizedType()));
    }

    private Object convert(Object value, Parameter parameter) {
        return json.convertValue(value, json.constructType(parameter.getParameterizedType()));
    }

    private static boolean missing(List<String> values) {
        return values == null || values.isEmpty()
            || (values.size() == 1 && values.get(0).isEmpty());
    }

    private static Object defaultValue(Class<?> type) {
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == boolean.class) return false;
        if (type == double.class) return 0d;
        if (type == float.class) return 0f;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return null;
    }

    private static Map<String, List<String>> parseQuery(String path) {
        int queryIndex = path.indexOf('?');
        if (queryIndex < 0 || queryIndex == path.length() - 1) {
            return Map.of();
        }
        Map<String, List<String>> values = new LinkedHashMap<>();
        for (String pair : path.substring(queryIndex + 1).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            values.computeIfAbsent(URLDecoder.decode(key, StandardCharsets.UTF_8),
                ignored -> new ArrayList<>())
                .add(URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return values;
    }
}
