package cn.procsl.ping.boot.ai.core;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingProperties;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.ai.tool.observation.ToolCallingObservationConvention;
import org.springframework.ai.tool.resolution.ToolCallbackResolver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.Objects;

/** 按确认策略创建与 Spring AI 自动配置参数一致的 ToolCallingManager。 */
@Component
public class ToolCallingManagerProvider {

    private static final int UNLIMITED = -1;

    private final ToolCallbackResolver resolver;
    private final ToolExecutionExceptionProcessor exceptionProcessor;
    private final ToolCallingProperties properties;
    private final ObjectProvider<ObservationRegistry> observationRegistry;
    private final ObjectProvider<ToolCallingObservationConvention> observationConvention;

    public ToolCallingManagerProvider(
        ToolCallbackResolver resolver,
        ToolExecutionExceptionProcessor exceptionProcessor,
        ToolCallingProperties properties,
        ObjectProvider<ObservationRegistry> observationRegistry,
        ObjectProvider<ToolCallingObservationConvention> observationConvention) {
        this.resolver = Objects.requireNonNull(resolver, "toolCallbackResolver 不能为空");
        this.exceptionProcessor = Objects.requireNonNull(exceptionProcessor,
            "toolExecutionExceptionProcessor 不能为空");
        this.properties = Objects.requireNonNull(properties, "toolCallingProperties 不能为空");
        this.observationRegistry = observationRegistry;
        this.observationConvention = observationConvention;
    }

    public ToolCallingManager create(ToolCallConfirmationPolicy policy) {
        DefaultToolCallingManager.Builder builder = ToolCallingManager.builder()
            .observationRegistry(observationRegistry.getIfUnique(() -> ObservationRegistry.NOOP))
            .toolCallbackResolver(resolver)
            .toolExecutionExceptionProcessor(exceptionProcessor)
            .resolutionFallbackEnabled(properties.getResolution().getFallback().isEnabled())
            .toolCallConfirmationPolicy(policy);
        applyLimits(builder, properties.getLimits());
        DefaultToolCallingManager manager = builder.build();
        observationConvention.ifAvailable(manager::setObservationConvention);
        return manager;
    }

    private static void applyLimits(DefaultToolCallingManager.Builder builder,
                                    ToolCallingProperties.Limits limits) {
        Integer maxCallsPerToolDefault = limits.getMaxCallsPerToolDefault();
        if (maxCallsPerToolDefault != null) {
            if (maxCallsPerToolDefault == UNLIMITED) {
                builder.unlimitedCallsPerTool();
            } else {
                builder.maxCallsPerTool(maxCallsPerToolDefault);
            }
        }
        limits.getMaxCallsPerTool().forEach((toolName, maxCalls) -> {
            if (maxCalls == null) {
                return;
            }
            if (maxCalls == UNLIMITED) {
                builder.excludeToolFromLimit(toolName);
            } else {
                builder.maxCallsPerTool(toolName, maxCalls);
            }
        });
        limits.getExcludedTools().forEach(builder::excludeToolFromLimit);
        Integer maxTotalToolCalls = limits.getMaxTotalToolCalls();
        if (maxTotalToolCalls != null) {
            if (maxTotalToolCalls == UNLIMITED) {
                builder.unlimitedTotalToolCalls();
            } else {
                builder.maxTotalToolCalls(maxTotalToolCalls);
            }
        }
        builder.onLimitExceeded(limits.getOnLimitExceeded());
    }
}
