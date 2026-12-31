package cn.procsl.ping.boot.web.cipher.link.filter;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LinkParamStrategies {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]+)}");

    private static final LinkParamOverrideStrategy PATH_LOCKED =
        builder().requestOverrideQuery(true).build();
    private static final LinkParamOverrideStrategy LINK_PRIORITY = builder().build();
    private static final LinkParamOverrideStrategy REQUEST_PRIORITY =
        builder().requestOverridePath(true).requestOverrideQuery(true).build();
    private static final LinkParamOverrideStrategy REJECT_CONFLICT =
        builder().rejectAllConflicts(true).build();

    private LinkParamStrategies() {
    }

    public static LinkParamOverrideStrategy pathLocked() {
        return PATH_LOCKED;
    }

    public static LinkParamOverrideStrategy linkPriority() {
        return LINK_PRIORITY;
    }

    public static LinkParamOverrideStrategy requestPriority() {
        return REQUEST_PRIORITY;
    }

    public static LinkParamOverrideStrategy rejectConflict() {
        return REJECT_CONFLICT;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {

        private boolean requestOverridesPathByDefault;
        private boolean requestOverridesQueryByDefault;
        private boolean rejectAllConflicts;
        private boolean allowExtraParams = true;
        private final Set<String> pathOverridable = new LinkedHashSet<>();
        private final Set<String> pathLocked = new LinkedHashSet<>();
        private final Set<String> queryOverridable = new LinkedHashSet<>();
        private final Set<String> queryLocked = new LinkedHashSet<>();
        private final Set<String> conflictRejected = new LinkedHashSet<>();

        private Builder() {
        }

        public Builder requestOverridePath(boolean enabled) {
            this.requestOverridesPathByDefault = enabled;
            return this;
        }

        public Builder requestOverridePath(String name) {
            this.pathOverridable.add(name);
            this.pathLocked.remove(name);
            return this;
        }

        public Builder lockPathParam(String name) {
            this.pathLocked.add(name);
            this.pathOverridable.remove(name);
            return this;
        }

        public Builder requestOverrideQuery(boolean enabled) {
            this.requestOverridesQueryByDefault = enabled;
            return this;
        }

        public Builder allowRequestOverride(String name) {
            this.queryOverridable.add(name);
            this.queryLocked.remove(name);
            return this;
        }

        public Builder lockQueryParam(String name) {
            this.queryLocked.add(name);
            this.queryOverridable.remove(name);
            return this;
        }

        public Builder rejectOnConflict(String name) {
            this.conflictRejected.add(name);
            return this;
        }

        public Builder rejectAllConflicts(boolean enabled) {
            this.rejectAllConflicts = enabled;
            return this;
        }

        public Builder allowExtraParams(boolean enabled) {
            this.allowExtraParams = enabled;
            return this;
        }

        public LinkParamOverrideStrategy build() {
            return new ConfigurableStrategy(
                requestOverridesPathByDefault,
                requestOverridesQueryByDefault,
                rejectAllConflicts,
                allowExtraParams,
                Set.copyOf(pathOverridable),
                Set.copyOf(pathLocked),
                Set.copyOf(queryOverridable),
                Set.copyOf(queryLocked),
                Set.copyOf(conflictRejected)
            );
        }
    }

    private static final class ConfigurableStrategy implements LinkParamOverrideStrategy {

        private final boolean requestOverridesPathByDefault;
        private final boolean requestOverridesQueryByDefault;
        private final boolean rejectAllConflicts;
        private final boolean allowExtraParams;
        private final Set<String> pathOverridable;
        private final Set<String> pathLocked;
        private final Set<String> queryOverridable;
        private final Set<String> queryLocked;
        private final Set<String> conflictRejected;

        private ConfigurableStrategy(boolean requestOverridesPathByDefault,
                                     boolean requestOverridesQueryByDefault,
                                     boolean rejectAllConflicts,
                                     boolean allowExtraParams,
                                     Set<String> pathOverridable,
                                     Set<String> pathLocked,
                                     Set<String> queryOverridable,
                                     Set<String> queryLocked,
                                     Set<String> conflictRejected) {
            this.requestOverridesPathByDefault = requestOverridesPathByDefault;
            this.requestOverridesQueryByDefault = requestOverridesQueryByDefault;
            this.rejectAllConflicts = rejectAllConflicts;
            this.allowExtraParams = allowExtraParams;
            this.pathOverridable = pathOverridable;
            this.pathLocked = pathLocked;
            this.queryOverridable = queryOverridable;
            this.queryLocked = queryLocked;
            this.conflictRejected = conflictRejected;
        }

        @Override
        public ResolvedLinkRequest resolve(LinkResolutionContext context) {
            if (context.pathTemplate() == null || !context.pathTemplate().startsWith("/")) {
                throw new IllegalArgumentException("加密链接 path 非法");
            }
            Map<String, List<String>> linkQuery = new LinkedHashMap<>();
            context.linkParams().forEach((key, values) -> linkQuery.put(key, List.copyOf(values)));
            Map<String, String> finalPathParams = new LinkedHashMap<>();
            String resolvedPath = resolvePath(context, linkQuery, finalPathParams);
            Map<String, List<String>> finalQuery = resolveQuery(context, linkQuery, finalPathParams);
            Map<String, List<String>> parameters = buildParameters(finalPathParams, finalQuery);
            String queryString = buildQueryString(finalQuery);
            String path = resolvedPath + (context.suffix() == null ? "" : context.suffix());
            EncryptedLinkFormat.validatePath(path);
            return new ResolvedLinkRequest(path, finalPathParams, finalQuery,
                queryString.isEmpty() ? null : queryString, parameters);
        }

        private String resolvePath(LinkResolutionContext context,
                                   Map<String, List<String>> linkQuery,
                                   Map<String, String> finalPathParams) {
            Matcher matcher = PLACEHOLDER.matcher(context.pathTemplate());
            StringBuilder resolved = new StringBuilder();
            while (matcher.find()) {
                String name = matcher.group(1);
                String linkValue = context.pathParams().get(name);
                if (linkValue == null) {
                    List<String> linkValues = linkQuery.get(name);
                    if (linkValues != null && !linkValues.isEmpty()) {
                        linkValue = linkValues.get(0);
                    }
                }
                String requestValue = firstValue(context.requestParams().get(name));
                boolean requestWins = pathOverridable.contains(name)
                    || (requestOverridesPathByDefault && !pathLocked.contains(name));
                String value = requestWins && requestValue != null ? requestValue : linkValue;
                if (value == null) {
                    value = requestValue;
                }
                if (value == null || value.isEmpty()) {
                    throw new IllegalArgumentException("缺少路径参数: " + name);
                }
                finalPathParams.put(name, value);
                matcher.appendReplacement(resolved, Matcher.quoteReplacement(value));
            }
            matcher.appendTail(resolved);
            return resolved.toString();
        }

        private Map<String, List<String>> resolveQuery(LinkResolutionContext context,
                                                       Map<String, List<String>> linkQuery,
                                                       Map<String, String> finalPathParams) {
            Set<String> keys = new LinkedHashSet<>();
            keys.addAll(linkQuery.keySet());
            keys.addAll(context.requestParams().keySet());
            Map<String, List<String>> finalQuery = new LinkedHashMap<>();
            for (String key : keys) {
                if (finalPathParams.containsKey(key)) {
                    continue;
                }
                List<String> linkValues = linkQuery.get(key);
                List<String> requestValues = context.requestParams().get(key);
                boolean reject = rejectAllConflicts || conflictRejected.contains(key);
                if (reject && linkValues != null && requestValues != null
                    && !linkValues.equals(requestValues)) {
                    throw new LinkParamConflictException("加密链接参数冲突: " + key);
                }
                boolean requestWins = queryOverridable.contains(key)
                    || (requestOverridesQueryByDefault && !queryLocked.contains(key));
                List<String> values;
                if (requestWins) {
                    values = requestValues != null ? requestValues : linkValues;
                } else {
                    values = linkValues != null ? linkValues : requestValues;
                }
                if (values == null || values.isEmpty()) {
                    continue;
                }
                if (linkValues == null && !allowExtraParams && !queryOverridable.contains(key)) {
                    continue;
                }
                finalQuery.put(key, List.copyOf(values));
            }
            return finalQuery;
        }

        private static Map<String, List<String>> buildParameters(Map<String, String> pathParams,
                                                                 Map<String, List<String>> queryParams) {
            Map<String, List<String>> parameters = new LinkedHashMap<>();
            pathParams.forEach((key, value) -> parameters.put(key, List.of(value)));
            queryParams.forEach(parameters::putIfAbsent);
            return parameters;
        }

        private static String buildQueryString(Map<String, List<String>> queryParams) {
            List<String> pairs = new ArrayList<>();
            queryParams.forEach((key, values) -> {
                String encodedKey = URLEncoder.encode(key, StandardCharsets.UTF_8);
                for (String value : values) {
                    pairs.add(encodedKey + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8));
                }
            });
            return String.join("&", pairs);
        }

        private static String firstValue(List<String> values) {
            return values == null || values.isEmpty() ? null : values.get(0);
        }
    }
}
