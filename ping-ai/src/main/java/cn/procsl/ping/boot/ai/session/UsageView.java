package cn.procsl.ping.boot.ai.session;

public record UsageView(Integer promptTokens, Integer completionTokens,
                        Integer totalTokens) {
}
