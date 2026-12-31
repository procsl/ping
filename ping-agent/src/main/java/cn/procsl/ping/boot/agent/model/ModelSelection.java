package cn.procsl.ping.boot.agent.model;

import org.springframework.util.StringUtils;

public record ModelSelection(String provider, String model, String reasoningEffort) {

    public ModelSelection {
        provider = normalize(provider);
        model = normalize(model);
        reasoningEffort = normalize(reasoningEffort);
    }

    public static ModelSelection empty() {
        return new ModelSelection(null, null, null);
    }

    private static String normalize(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
