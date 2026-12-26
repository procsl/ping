package cn.procsl.ping.boot.ai.session;

public record Usage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
}
