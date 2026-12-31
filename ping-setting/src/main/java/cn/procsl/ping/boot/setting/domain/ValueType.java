package cn.procsl.ping.boot.setting.domain;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public enum ValueType {
    STRING, INTEGER, LONG, DECIMAL, BOOLEAN, JSON;

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    public static ValueType parse(String value) {
        if (value == null || value.isBlank()) {
            throw new SettingException("SETTING_INVALID_TYPE", "设置项类型不能为空");
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new SettingException("SETTING_INVALID_TYPE",
                "不支持的设置项类型: " + value + "（可选 string/integer/long/decimal/boolean/json）");
        }
    }

    public String code() {
        return this.name().toLowerCase(Locale.ROOT);
    }

    public Object normalize(Object raw) {
        Object normalized = switch (this) {
            case STRING -> {
                if (!(raw instanceof String text)) throw invalid("设置值必须是字符串");
                yield text;
            }
            case INTEGER -> normalizeExactInt(raw);
            case LONG -> normalizeExactLong(raw);
            case DECIMAL -> normalizeDecimal(raw);
            case BOOLEAN -> {
                if (!(raw instanceof Boolean bool)) throw invalid("设置值必须是布尔值");
                yield bool;
            }
            case JSON -> roundTripJson(raw);
        };
        this.write(normalized);
        return normalized;
    }

    public String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (RuntimeException error) {
            throw invalid("设置值无法序列化: " + error.getMessage());
        }
    }

    public Object decode(String jsonText) {
        try {
            JsonNode node = MAPPER.readTree(jsonText);
            Object value = switch (this) {
                case STRING -> node != null && node.isString() ? node.asString() : null;
                case INTEGER -> node != null && node.isIntegralNumber() && node.canConvertToInt()
                    ? node.asInt() : null;
                case LONG -> node != null && node.isIntegralNumber() && node.canConvertToLong()
                    ? node.asLong() : null;
                case DECIMAL -> node != null && node.isNumber() ? node.decimalValue() : null;
                case BOOLEAN -> node != null && node.isBoolean() ? node.asBoolean() : null;
                case JSON -> MAPPER.readValue(jsonText, Object.class);
            };
            if (value == null && this != JSON) {
                throw invalid("设置值解析失败: 类型不匹配（期望 " + this.code() + "）");
            }
            return value;
        } catch (SettingException error) {
            throw error;
        } catch (RuntimeException error) {
            throw invalid("设置值解析失败: " + error.getMessage());
        }
    }

    public boolean isSameJsonValue(String existingJson, Object normalizedIncoming) {
        if (existingJson == null) {
            return normalizedIncoming == null;
        }
        if (normalizedIncoming == null && this != JSON) {
            return false;
        }
        try {
            return valuesEqual(this.decode(existingJson), normalizedIncoming);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private static Object normalizeExactInt(Object raw) {
        if (!(raw instanceof Number number)) throw invalid("设置值必须是整数");
        try {
            return toBigDecimal(number, "整数").intValueExact();
        } catch (ArithmeticException error) {
            throw invalid("设置值超出整数范围或不是整数");
        }
    }

    private static Object normalizeExactLong(Object raw) {
        if (!(raw instanceof Number number)) throw invalid("设置值必须是长整数");
        try {
            return toBigDecimal(number, "长整数").longValueExact();
        } catch (ArithmeticException error) {
            throw invalid("设置值超出长整数范围或不是整数");
        }
    }

    private static Object normalizeDecimal(Object raw) {
        if (!(raw instanceof Number number)) throw invalid("设置值必须是数字");
        return toBigDecimal(number, "数字");
    }

    private static BigDecimal toBigDecimal(Number number, String label) {
        if (number instanceof Double d && !Double.isFinite(d)) {
            throw invalid("设置值必须是有限" + label);
        }
        if (number instanceof Float f && !Float.isFinite(f)) {
            throw invalid("设置值必须是有限" + label);
        }
        try {
            return number instanceof BigDecimal decimal ? decimal : new BigDecimal(number.toString());
        } catch (NumberFormatException error) {
            throw invalid("设置值不是合法" + label);
        }
    }

    private static Object roundTripJson(Object raw) {
        try {
            return MAPPER.readValue(MAPPER.writeValueAsString(raw), Object.class);
        } catch (RuntimeException error) {
            throw invalid("设置值不是合法 JSON: " + error.getMessage());
        }
    }

    private static boolean valuesEqual(Object left, Object right) {
        if (left == right) return true;
        if (left == null || right == null) return false;
        if (left instanceof Number ln && right instanceof Number rn) {
            return toBigDecimal(ln, "数字").compareTo(toBigDecimal(rn, "数字")) == 0;
        }
        if (left instanceof Map<?, ?> lm && right instanceof Map<?, ?> rm) {
            if (lm.size() != rm.size()) return false;
            for (Map.Entry<?, ?> entry : lm.entrySet()) {
                if (!rm.containsKey(entry.getKey())
                    || !valuesEqual(entry.getValue(), rm.get(entry.getKey()))) return false;
            }
            return true;
        }
        if (left instanceof List<?> ll && right instanceof List<?> rl) {
            if (ll.size() != rl.size()) return false;
            for (int i = 0; i < ll.size(); i++) {
                if (!valuesEqual(ll.get(i), rl.get(i))) return false;
            }
            return true;
        }
        return left.equals(right);
    }

    private static SettingException invalid(String message) {
        return new SettingException("SETTING_INVALID_VALUE", message);
    }
}
