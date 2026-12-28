package cn.procsl.ping.boot.ai.session.command;

import java.util.List;
import java.util.Map;

public record Configure(String title, Boolean archived, Map<String, Object> values,
                               List<String> clear, String commandId) implements Command {

    public Configure(String title, Boolean archived, Map<String, Object> values, List<String> clear) {
        this(title, archived, values, clear, null);
    }

    public Configure {
        values = values == null ? Map.of() : Map.copyOf(values);
        clear = clear == null ? List.of() : List.copyOf(clear);
    }
}
