package cn.procsl.ping.boot.ai.v2.input;

import java.util.List;
import java.util.Map;

public record ConfigureInput(String title, Boolean archived, Map<String, Object> values,
                             List<String> clear, String inputId) {

    public ConfigureInput(String title, Boolean archived, Map<String, Object> values, List<String> clear) {
        this(title, archived, values, clear, null);
    }

    public ConfigureInput {
        values = values == null ? Map.of() : Map.copyOf(values);
        clear = clear == null ? List.of() : List.copyOf(clear);
    }

    public static ConfigureInput values(Map<String, Object> values) {
        return new ConfigureInput(null, null, values, List.of(), null);
    }
}
