package cn.procsl.ping.boot.setting;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.Locale;

final class SettingValueCodec {

    private final JsonMapper json;

    SettingValueCodec(JsonMapper json) {
        this.json = json;
    }

    NormalizedValue normalize(SettingDefinition definition, Object value) {
        return normalize(Settings.ValueType.parse(definition.getValueType()), value);
    }

    NormalizedValue normalize(Settings.ValueType type, Object raw) {
        if (raw == null) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值不能为空，请使用 clear 清除覆盖");
        }
        Object normalized = switch (type) {
            case STRING -> {
                if (!(raw instanceof String text)) {
                    throw Settings.invalid("SETTING_INVALID_VALUE", "设置值必须是字符串");
                }
                yield text;
            }
            case INTEGER -> normalizeInteger(raw);
            case LONG -> normalizeLong(raw);
            case DECIMAL -> normalizeDecimal(raw);
            case BOOLEAN -> {
                if (!(raw instanceof Boolean bool)) {
                    throw Settings.invalid("SETTING_INVALID_VALUE", "设置值必须是布尔值");
                }
                yield bool;
            }
            case JSON -> normalizeJson(raw);
        };
        try {
            return new NormalizedValue(normalized, json.writeValueAsString(normalized));
        } catch (RuntimeException error) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值无法序列化: " + error.getMessage());
        }
    }

    Object decodeDefault(SettingDefinition definition) {
        if (definition.getDefaultValue() == null) {
            return null;
        }
        return decode(definition, definition.getDefaultValue());
    }

    Object decode(SettingDefinition definition, String jsonText) {
        return decodeValue(Settings.ValueType.parse(definition.getValueType()), jsonText);
    }

    Object decodeValue(Settings.ValueType type, String jsonText) {
        try {
            JsonNode node = json.readTree(jsonText);
            return switch (type) {
                case STRING -> {
                    if (node == null || !node.isString()) {
                        throw Settings.invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望字符串");
                    }
                    yield node.asString();
                }
                case INTEGER -> {
                    if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
                        throw Settings.invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望整数");
                    }
                    yield node.asInt();
                }
                case LONG -> {
                    if (node == null || !node.isIntegralNumber() || !node.canConvertToLong()) {
                        throw Settings.invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望长整数");
                    }
                    yield node.asLong();
                }
                case DECIMAL -> {
                    if (node == null || !node.isNumber()) {
                        throw Settings.invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望数字");
                    }
                    yield node.decimalValue();
                }
                case BOOLEAN -> {
                    if (node == null || !node.isBoolean()) {
                        throw Settings.invalid("SETTING_INVALID_VALUE", "设置值解析失败: 期望布尔值");
                    }
                    yield node.asBoolean();
                }
                case JSON -> json.readValue(jsonText, Object.class);
            };
        } catch (RuntimeException error) {
            if (error instanceof Settings.SettingException settingError) {
                throw settingError;
            }
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值解析失败: " + error.getMessage());
        }
    }

    String encodeType(Settings.ValueType type) {
        return type.name().toLowerCase(Locale.ROOT);
    }

    private static Object normalizeInteger(Object raw) {
        if (!(raw instanceof Number number)) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值必须是整数");
        }
        BigDecimal decimal = toBigDecimal(number, "整数");
        try {
            return decimal.intValueExact();
        } catch (ArithmeticException error) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值超出整数范围或不是整数");
        }
    }

    private static Object normalizeLong(Object raw) {
        if (!(raw instanceof Number number)) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值必须是长整数");
        }
        BigDecimal decimal = toBigDecimal(number, "长整数");
        try {
            return decimal.longValueExact();
        } catch (ArithmeticException error) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值超出长整数范围或不是整数");
        }
    }

    private static Object normalizeDecimal(Object raw) {
        if (!(raw instanceof Number number)) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值必须是数字");
        }
        return toBigDecimal(number, "数字");
    }

    private static BigDecimal toBigDecimal(Number number, String label) {
        if (number instanceof Double doubleValue && !Double.isFinite(doubleValue)) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值必须是有限" + label);
        }
        if (number instanceof Float floatValue && !Float.isFinite(floatValue)) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值必须是有限" + label);
        }
        try {
            return number instanceof BigDecimal decimal ? decimal : new BigDecimal(number.toString());
        } catch (NumberFormatException error) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值不是合法" + label);
        }
    }

    private Object normalizeJson(Object raw) {
        try {
            return json.readValue(json.writeValueAsString(raw), Object.class);
        } catch (RuntimeException error) {
            throw Settings.invalid("SETTING_INVALID_VALUE", "设置值不是合法 JSON: " + error.getMessage());
        }
    }

    record NormalizedValue(Object value, String json) {
    }
}
