package cn.procsl.ping.boot.ai.stream;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 在工具循环的下一模型调用前把待发送的引导提示注入到提示词尾部（不打断正在执行的工具）。 */
public final class SteerInjectionAdvisor implements BaseAdvisor {

    private final Supplier<List<Message>> steers;
    private final AtomicInteger invocations = new AtomicInteger();

    public SteerInjectionAdvisor(Supplier<List<Message>> steers) {
        this.steers = steers;
    }

    @Override
    public int getOrder() {
        return SessionMemoryAdvisor.DEFAULT_ORDER + 50;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        if (invocations.getAndIncrement() == 0) {
            return request;
        }
        List<Message> pending = steers.get();
        if (pending == null || pending.isEmpty()) {
            return request;
        }
        List<Message> merged = new ArrayList<>(request.prompt().getInstructions());
        merged.addAll(pending);
        return request.mutate()
            .prompt(request.prompt().mutate().messages(merged).build())
            .build();
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }
}
