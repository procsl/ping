package cn.procsl.ping.boot.setting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

public final class Settings {

    private static final Logger log = LoggerFactory.getLogger(Settings.class);
    private static final Pattern SYSTEM_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]*$");
    private static final Pattern SCOPE_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]*$");
    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$");
    private static final int MAX_SYSTEM_LENGTH = 64;
    private static final int MAX_SCOPE_LENGTH = 64;
    private static final int MAX_SCOPE_ID_LENGTH = 255;
    private static final int MAX_KEY_LENGTH = 200;
    private static final int MAX_DESCRIPTION_LENGTH = 1000;
    private static final int MAX_SCOPE_DESCRIPTION_LENGTH = 500;

    private final String system;
    private final JpaRepository<SettingScope, Long> scopeRepository;
    private final JpaRepository<SettingDefinition, Long> definitionRepository;
    private final JpaRepository<SettingValue, Long> valueRepository;
    private final JsonMapper json;
    private final TransactionTemplate transactions;
    private final CopyOnWriteArrayList<ChangeListener> listeners = new CopyOnWriteArrayList<>();

    Settings(String system,
             JpaRepository<SettingScope, Long> scopeRepository,
             JpaRepository<SettingDefinition, Long> definitionRepository,
             JpaRepository<SettingValue, Long> valueRepository,
             JsonMapper json,
             TransactionTemplate transactions) {
        this.system = system;
        this.scopeRepository = scopeRepository;
        this.definitionRepository = definitionRepository;
        this.valueRepository = valueRepository;
        this.json = json;
        this.transactions = transactions;
    }

    public List<DefinitionView> schema() {
        return definitions().stream()
            .map(definition -> new DefinitionView(
                definition.getSettingKey(),
                definition.getValueType(),
                definition.getDescription(),
                decodeDefault(definition)))
            .toList();
    }

    public List<ScopeView> scopes() {
        return registeredScopes().stream()
            .map(scope -> new ScopeView(scope.getName(), scope.getSortOrder(),
                scope.getDescription()))
            .toList();
    }

    public View effective(List<ScopeRef> scopes) {
        List<ScopeRef> requested = normalizeScopeRefs(scopes);
        Map<String, SettingDefinition> definitions = definitionsByKey();
        Map<String, Object> effective = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        for (SettingDefinition definition : definitions.values()) {
            if (definition.getDefaultValue() != null) {
                effective.put(definition.getSettingKey(), decode(definition, definition.getDefaultValue()));
                sources.put(definition.getSettingKey(), "default");
            }
        }
        if (requested.isEmpty()) {
            return new View(effective, sources);
        }
        Map<String, Integer> order = scopeOrder();
        requested.sort(Comparator.comparingInt(ref -> order.getOrDefault(ref.name(), Integer.MAX_VALUE)));
        Set<String> targets = new HashSet<>();
        for (ScopeRef ref : requested) {
            targets.add(scopeTarget(ref.name(), ref.id()));
        }
        List<SettingValue> stored = valueRepository.findAll().stream()
            .filter(value -> system.equals(value.getSystem()))
            .filter(value -> targets.contains(scopeTarget(value.getScopeName(), value.getScopeId())))
            .sorted(Comparator.comparing(SettingValue::getSettingKey))
            .toList();
        for (ScopeRef ref : requested) {
            String target = scopeTarget(ref.name(), ref.id());
            for (SettingValue value : stored) {
                if (!target.equals(scopeTarget(value.getScopeName(), value.getScopeId()))) {
                    continue;
                }
                SettingDefinition definition = definitions.get(value.getSettingKey());
                if (definition == null) {
                    continue;
                }
                effective.put(value.getSettingKey(), decode(definition, value.getValueJson()));
                sources.put(value.getSettingKey(), ref.name());
            }
        }
        return new View(effective, sources);
    }

    public ValuesView values(ScopeRef scope) {
        ScopeRef normalized = requireScope(scope);
        requireRegisteredScope(normalized.name());
        Map<String, SettingDefinition> definitions = definitionsByKey();
        Map<String, Object> result = new LinkedHashMap<>();
        valueRepository.findAll().stream()
            .filter(value -> system.equals(value.getSystem()))
            .filter(value -> normalized.name().equals(value.getScopeName()))
            .filter(value -> normalized.id().equals(value.getScopeId()))
            .sorted(Comparator.comparing(SettingValue::getSettingKey))
            .forEach(value -> {
                SettingDefinition definition = definitions.get(value.getSettingKey());
                if (definition != null) {
                    result.put(value.getSettingKey(), decode(definition, value.getValueJson()));
                }
            });
        return new ValuesView(normalized, result);
    }

    public View write(Write write) {
        if (write == null) {
            throw invalid("SETTING_INVALID_ARGUMENT", "设置写入内容不能为空");
        }
        ScopeRef scope = requireScope(write.scope());
        requireRegisteredScope(scope.name());
        Map<String, Object> requestedValues = write.values() == null ? Map.of() : write.values();
        List<String> requestedClear = write.clear() == null ? List.of() : write.clear();
        Map<String, SettingDefinition> definitions = definitionsByKey();
        Map<String, NormalizedValue> normalizedValues = new LinkedHashMap<>();
        Set<String> clearKeys = new LinkedHashSet<>();
        for (Map.Entry<String, Object> entry : requestedValues.entrySet()) {
            String key = requireKey(entry.getKey());
            SettingDefinition definition = requireDefinition(definitions, key);
            normalizedValues.put(key, normalizeValue(definition, entry.getValue()));
        }
        for (String rawKey : requestedClear) {
            String key = requireKey(rawKey);
            requireDefinition(definitions, key);
            if (normalizedValues.containsKey(key)) {
                throw invalid("SETTING_INVALID_ARGUMENT", "设置项不能同时出现在 values 和 clear 中: " + key);
            }
            clearKeys.add(key);
        }
        Set<String> setKeys = new LinkedHashSet<>();
        Set<String> clearedKeys = new LinkedHashSet<>();
        transactions.executeWithoutResult(status -> {
            Map<String, SettingValue> existing = new LinkedHashMap<>();
            for (SettingValue value : valueRepository.findAll()) {
                if (system.equals(value.getSystem())
                    && scope.name().equals(value.getScopeName())
                    && scope.id().equals(value.getScopeId())) {
                    existing.put(value.getSettingKey(), value);
                }
            }
            Instant now = Instant.now();
            for (Map.Entry<String, NormalizedValue> entry : normalizedValues.entrySet()) {
                String key = entry.getKey();
                NormalizedValue normalized = entry.getValue();
                SettingValue value = existing.get(key);
                if (value == null) {
                    value = new SettingValue();
                    value.setSystem(system);
                    value.setScopeName(scope.name());
                    value.setScopeId(scope.id());
                    value.setSettingKey(key);
                    value.setValueJson(normalized.json());
                    value.setUpdatedAt(now);
                    valueRepository.save(value);
                    existing.put(key, value);
                    setKeys.add(key);
                } else if (!normalized.json().equals(value.getValueJson())) {
                    value.setValueJson(normalized.json());
                    value.setUpdatedAt(now);
                    valueRepository.save(value);
                    setKeys.add(key);
                }
            }
            for (String key : clearKeys) {
                SettingValue value = existing.remove(key);
                if (value != null) {
                    valueRepository.delete(value);
                    clearedKeys.add(key);
                }
            }
            if (!setKeys.isEmpty() || !clearedKeys.isEmpty()) {
                notifyAfterCommit(new Change(scope, Set.copyOf(setKeys), Set.copyOf(clearedKeys)));
            }
        });
        return effective(List.of(scope));
    }

    public void registerScopes(List<ScopeSeed> seeds) {
        if (seeds == null || seeds.isEmpty()) {
            return;
        }
        List<ScopeSeed> normalized = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (ScopeSeed seed : seeds) {
            if (seed == null) {
                throw invalid("SETTING_INVALID_ARGUMENT", "作用域定义不能为空");
            }
            String name = requireScopeName(seed.name());
            if (!names.add(name)) {
                throw invalid("SETTING_INVALID_ARGUMENT", "作用域重复: " + name);
            }
            String description = normalizeDescription(seed.description(), MAX_SCOPE_DESCRIPTION_LENGTH);
            normalized.add(new ScopeSeed(name, seed.sortOrder(), description));
        }
        transactions.executeWithoutResult(status -> {
            Map<String, SettingScope> existing = new LinkedHashMap<>();
            for (SettingScope scope : scopeRepository.findAll()) {
                if (system.equals(scope.getSystem())) {
                    existing.put(scope.getName(), scope);
                }
            }
            for (ScopeSeed seed : normalized) {
                SettingScope scope = existing.get(seed.name());
                if (scope == null) {
                    scope = new SettingScope();
                    scope.setSystem(system);
                    scope.setName(seed.name());
                    scope.setSortOrder(seed.sortOrder());
                    scope.setDescription(seed.description());
                    scopeRepository.save(scope);
                } else if (scope.getSortOrder() != seed.sortOrder()
                    || !Objects.equals(scope.getDescription(), seed.description())) {
                    scope.setSortOrder(seed.sortOrder());
                    scope.setDescription(seed.description());
                    scopeRepository.save(scope);
                }
            }
        });
    }

    public void registerDefinitions(List<DefinitionSeed> seeds) {
        if (seeds == null || seeds.isEmpty()) {
            return;
        }
        List<NormalizedDefinition> normalized = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (DefinitionSeed seed : seeds) {
            if (seed == null) {
                throw invalid("SETTING_INVALID_ARGUMENT", "设置项定义不能为空");
            }
            String key = requireKey(seed.key());
            if (!keys.add(key)) {
                throw invalid("SETTING_INVALID_ARGUMENT", "设置项定义重复: " + key);
            }
            ValueType type = ValueType.parse(seed.valueType());
            String description = normalizeDescription(seed.description(), MAX_DESCRIPTION_LENGTH);
            String defaultJson = seed.defaultValue() == null ? null
                : normalizeValue(type, seed.defaultValue()).json();
            normalized.add(new NormalizedDefinition(key, type, description, defaultJson));
        }
        transactions.executeWithoutResult(status -> {
            Map<String, SettingDefinition> existing = new LinkedHashMap<>();
            for (SettingDefinition definition : definitionRepository.findAll()) {
                if (system.equals(definition.getSystem())) {
                    existing.put(definition.getSettingKey(), definition);
                }
            }
            Instant now = Instant.now();
            for (NormalizedDefinition seed : normalized) {
                SettingDefinition definition = existing.get(seed.key());
                if (definition == null) {
                    definition = new SettingDefinition();
                    definition.setSystem(system);
                    definition.setSettingKey(seed.key());
                    definition.setValueType(seed.valueType().name().toLowerCase(Locale.ROOT));
                    definition.setDescription(seed.description());
                    definition.setDefaultValue(seed.defaultValue());
                    definition.setCreatedAt(now);
                    definition.setUpdatedAt(now);
                    definitionRepository.save(definition);
                    continue;
                }
                if (!seed.valueType().name().equalsIgnoreCase(definition.getValueType())) {
                    validateExistingValues(seed.key(), seed.valueType());
                }
                boolean changed = false;
                if (!seed.valueType().name().equalsIgnoreCase(definition.getValueType())) {
                    definition.setValueType(seed.valueType().name().toLowerCase(Locale.ROOT));
                    changed = true;
                }
                if (!Objects.equals(definition.getDescription(), seed.description())) {
                    definition.setDescription(seed.description());
                    changed = true;
                }
                if (!Objects.equals(definition.getDefaultValue(), seed.defaultValue())) {
                    definition.setDefaultValue(seed.defaultValue());
                    changed = true;
                }
                if (changed) {
                    definition.setUpdatedAt(now);
                    definitionRepository.save(definition);
                }
            }
        });
    }

    public Runnable subscribe(ChangeListener listener) {
        if (listener == null) {
            throw invalid("SETTING_INVALID_ARGUMENT", "变更监听器不能为空");
        }
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    static String requireSystem(String system) {
        if (system == null || system.isBlank()) {
            throw invalid("SETTING_INVALID_SYSTEM", "系统标识不能为空");
        }
        if (system.length() > MAX_SYSTEM_LENGTH || !SYSTEM_PATTERN.matcher(system).matches()) {
            throw invalid("SETTING_INVALID_SYSTEM",
                "系统标识只支持小写字母、数字、下划线、中划线，且以小写字母开头: " + system);
        }
        return system;
    }

    private static String requireScopeName(String name) {
        if (name == null || name.isBlank()) {
            throw invalid("SETTING_INVALID_SCOPE", "作用域名称不能为空");
        }
        if (name.length() > MAX_SCOPE_LENGTH || !SCOPE_PATTERN.matcher(name).matches()) {
            throw invalid("SETTING_INVALID_SCOPE",
                "作用域名称只支持小写字母、数字、下划线、中划线，且以小写字母开头: " + name);
        }
        return name;
    }

    private static String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw invalid("SETTING_INVALID_KEY", "设置项 key 不能为空");
        }
        if (key.length() > MAX_KEY_LENGTH || !KEY_PATTERN.matcher(key).matches()) {
            throw invalid("SETTING_INVALID_KEY",
                "设置项 key 必须是点分小写下划线格式: " + key);
        }
        return key;
    }

    private static String normalizeDescription(String description, int maxLength) {
        if (description == null || description.isBlank()) {
            throw invalid("SETTING_INVALID_ARGUMENT", "描述不能为空");
        }
        String value = description.trim();
        if (value.length() > maxLength) {
            throw invalid("SETTING_INVALID_ARGUMENT", "描述长度不能超过 " + maxLength);
        }
        return value;
    }

    private ScopeRef requireScope(ScopeRef scope) {
        if (scope == null) {
            throw invalid("SETTING_INVALID_SCOPE", "作用域不能为空");
        }
        String name = requireScopeName(scope.name());
        String id = scope.id() == null ? "" : scope.id();
        if (id.length() > MAX_SCOPE_ID_LENGTH) {
            throw invalid("SETTING_INVALID_SCOPE", "作用域 ID 长度不能超过 " + MAX_SCOPE_ID_LENGTH);
        }
        return new ScopeRef(name, id);
    }

    private List<ScopeRef> normalizeScopeRefs(List<ScopeRef> scopes) {
        if (scopes == null || scopes.isEmpty()) {
            return new ArrayList<>();
        }
        List<ScopeRef> result = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (ScopeRef scope : scopes) {
            ScopeRef normalized = requireScope(scope);
            requireRegisteredScope(normalized.name());
            if (!names.add(normalized.name())) {
                throw invalid("SETTING_SCOPE_DUPLICATE", "作用域重复: " + normalized.name());
            }
            result.add(normalized);
        }
        return result;
    }

    private List<SettingScope> registeredScopes() {
        return scopeRepository.findAll().stream()
            .filter(scope -> system.equals(scope.getSystem()))
            .sorted(Comparator.comparingInt(SettingScope::getSortOrder)
                .thenComparing(SettingScope::getName))
            .toList();
    }

    private Map<String, Integer> scopeOrder() {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (SettingScope scope : registeredScopes()) {
            result.put(scope.getName(), scope.getSortOrder());
        }
        return result;
    }

    private void requireRegisteredScope(String name) {
        boolean exists = scopeRepository.findAll().stream()
            .anyMatch(scope -> system.equals(scope.getSystem()) && name.equals(scope.getName()));
        if (!exists) {
            throw invalid("SETTING_SCOPE_UNKNOWN", "作用域未注册: " + name);
        }
    }

    private List<SettingDefinition> definitions() {
        return definitionRepository.findAll().stream()
            .filter(definition -> system.equals(definition.getSystem()))
            .sorted(Comparator.comparing(SettingDefinition::getSettingKey))
            .toList();
    }

    private Map<String, SettingDefinition> definitionsByKey() {
        Map<String, SettingDefinition> result = new LinkedHashMap<>();
        for (SettingDefinition definition : definitions()) {
            result.put(definition.getSettingKey(), definition);
        }
        return result;
    }

    private static SettingDefinition requireDefinition(Map<String, SettingDefinition> definitions,
                                                       String key) {
        SettingDefinition definition = definitions.get(key);
        if (definition == null) {
            throw invalid("SETTING_UNKNOWN", "设置项未注册: " + key);
        }
        return definition;
    }

    private void validateExistingValues(String key, ValueType newType) {
        for (SettingValue value : valueRepository.findAll()) {
            if (system.equals(value.getSystem()) && key.equals(value.getSettingKey())) {
                try {
                    decodeValue(newType, value.getValueJson());
                } catch (RuntimeException error) {
                    throw invalid("SETTING_INVALID_VALUE",
                        "设置项 " + key + " 的已有值不兼容新类型 " + newType.name().toLowerCase(Locale.ROOT));
                }
            }
        }
    }

    private NormalizedValue normalizeValue(SettingDefinition definition, Object value) {
        return normalizeValue(ValueType.parse(definition.getValueType()), value);
    }

    private NormalizedValue normalizeValue(ValueType type, Object raw) {
        if (raw == null) {
            throw invalid("SETTING_INVALID_VALUE", "设置值不能为空，请使用 clear 清除覆盖");
        }
        Object normalized = switch (type) {
            case STRING -> {
                if (!(raw instanceof String text)) {
                    throw invalid("SETTING_INVALID_VALUE", "设置值必须是字符串");
                }
                yield text;
            }
            case INTEGER -> normalizeInteger(raw);
            case LONG -> normalizeLong(raw);
            case DECIMAL -> normalizeDecimal(raw);
            case BOOLEAN -> {
                if (!(raw instanceof Boolean bool)) {
                    throw invalid("SETTING_INVALID_VALUE", "设置值必须是布尔值");
                }
                yield bool;
            }
            case JSON -> normalizeJson(raw);
        };
        try {
            return new NormalizedValue(normalized, json.writeValueAsString(normalized));
        } catch (RuntimeException error) {
            throw invalid("SETTING_INVALID_VALUE", "设置值无法序列化: " + error.getMessage());
        }
    }

    private static Object normalizeInteger(Object raw) {
        if (!(raw instanceof Number number)) {
            throw invalid("SETTING_INVALID_VALUE", "设置值必须是整数");
        }
        BigDecimal decimal = toBigDecimal(number, "整数");
        try {
            return decimal.intValueExact();
        } catch (ArithmeticException error) {
            throw invalid("SETTING_INVALID_VALUE", "设置值超出整数范围或不是整数");
        }
    }

    private static Object normalizeLong(Object raw) {
        if (!(raw instanceof Number number)) {
            throw invalid("SETTING_INVALID_VALUE", "设置值必须是长整数");
        }
        BigDecimal decimal = toBigDecimal(number, "长整数");
        try {
            return decimal.longValueExact();
        } catch (ArithmeticException error) {
            throw invalid("SETTING_INVALID_VALUE", "设置值超出长整数范围或不是整数");
        }
    }

    private static Object normalizeDecimal(Object raw) {
        if (!(raw instanceof Number number)) {
            throw invalid("SETTING_INVALID_VALUE", "设置值必须是数字");
        }
        return toBigDecimal(number, "数字");
    }

    private static BigDecimal toBigDecimal(Number number, String label) {
        if (number instanceof Double doubleValue) {
            if (!Double.isFinite(doubleValue)) {
                throw invalid("SETTING_INVALID_VALUE", "设置值必须是有限" + label);
            }
        }
        if (number instanceof Float floatValue) {
            if (!Float.isFinite(floatValue)) {
                throw invalid("SETTING_INVALID_VALUE", "设置值必须是有限" + label);
            }
        }
        try {
            return number instanceof BigDecimal decimal ? decimal : new BigDecimal(number.toString());
        } catch (NumberFormatException error) {
            throw invalid("SETTING_INVALID_VALUE", "设置值不是合法" + label);
        }
    }

    private Object normalizeJson(Object raw) {
        try {
            return json.readValue(json.writeValueAsString(raw), Object.class);
        } catch (RuntimeException error) {
            throw invalid("SETTING_INVALID_VALUE", "设置值不是合法 JSON: " + error.getMessage());
        }
    }

    private Object decodeDefault(SettingDefinition definition) {
        if (definition.getDefaultValue() == null) {
            return null;
        }
        return decode(definition, definition.getDefaultValue());
    }

    private Object decode(SettingDefinition definition, String jsonText) {
        return decodeValue(ValueType.parse(definition.getValueType()), jsonText);
    }

    private Object decodeValue(ValueType type, String jsonText) {
        try {
            JsonNode node = json.readTree(jsonText);
            return switch (type) {
                case STRING -> {
                    if (node == null || !node.isString()) {
                        throw invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望字符串");
                    }
                    yield node.asString();
                }
                case INTEGER -> {
                    if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
                        throw invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望整数");
                    }
                    yield node.asInt();
                }
                case LONG -> {
                    if (node == null || !node.isIntegralNumber() || !node.canConvertToLong()) {
                        throw invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望长整数");
                    }
                    yield node.asLong();
                }
                case DECIMAL -> {
                    if (node == null || !node.isNumber()) {
                        throw invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望数字");
                    }
                    yield node.decimalValue();
                }
                case BOOLEAN -> {
                    if (node == null || !node.isBoolean()) {
                        throw invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望布尔值");
                    }
                    yield node.asBoolean();
                }
                case JSON -> json.readValue(jsonText, Object.class);
            };
        } catch (RuntimeException error) {
            if (error instanceof SettingException settingError) {
                throw settingError;
            }
            throw invalid("SETTING_INVALID_VALUE", "设置值解析失败: " + error.getMessage());
        }
    }

    private static String scopeTarget(String name, String id) {
        return name + "\u0000" + id;
    }

    private void notifyAfterCommit(Change change) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch(change);
                }
            });
        } else {
            dispatch(change);
        }
    }

    private void dispatch(Change change) {
        for (ChangeListener listener : listeners) {
            try {
                listener.changed(change);
            } catch (RuntimeException error) {
                log.warn("设置变更监听器执行失败 system={} scope={}: {}",
                    system, change.scope(), error.getMessage());
            }
        }
    }

    private static SettingException invalid(String code, String message) {
        return new SettingException(code, message);
    }

    private record NormalizedValue(Object value, String json) {
    }

    private record NormalizedDefinition(String key, ValueType valueType,
                                        String description, String defaultValue) {
    }

    public record ScopeRef(String name, String id) {
    }

    public record Write(ScopeRef scope, Map<String, Object> values, List<String> clear) {
    }

    public record View(Map<String, Object> effective, Map<String, String> sources) {
    }

    public record ValuesView(ScopeRef scope, Map<String, Object> values) {
    }

    public record ScopeView(String name, int sortOrder, String description) {
    }

    public record DefinitionView(String key, String valueType, String description, Object defaultValue) {
    }

    public record ScopeSeed(String name, int sortOrder, String description) {
    }

    public record DefinitionSeed(String key, String valueType, String description, Object defaultValue) {
    }

    public record Change(ScopeRef scope, Set<String> setKeys, Set<String> clearedKeys) {
    }

    @FunctionalInterface
    public interface ChangeListener {
        void changed(Change change);
    }

    public enum ValueType {
        STRING, INTEGER, LONG, DECIMAL, BOOLEAN, JSON;

        static ValueType parse(String value) {
            if (value == null || value.isBlank()) {
                throw invalid("SETTING_INVALID_TYPE", "设置项类型不能为空");
            }
            try {
                return ValueType.valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw invalid("SETTING_INVALID_TYPE",
                    "不支持的设置项类型: " + value + "（可选 string/integer/long/decimal/boolean/json）");
            }
        }
    }

    public static class SettingException extends RuntimeException {

        private final String code;
        private final int statusCode;

        public SettingException(String code, String message) {
            super(message);
            this.code = code;
            this.statusCode = 400;
        }

        public String getCode() {
            return code;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }
}
