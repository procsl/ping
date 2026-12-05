package cn.procsl.ping.boot.ai.agent;

import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Agent run 的运行线程和工具确认策略。 */
@Configuration
public class RunConfig {

    @Bean(destroyMethod = "close")
    public ExecutorService runExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    @ConditionalOnMissingBean(ToolCallingManager.class)
    public ToolCallingManager toolCallingManager() {
        return ToolCallingManager.builder()
            .toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata())
            .build();
    }
}
