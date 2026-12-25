package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** 在会话历史合并与消息落库之后、调用模型之前，把 file_ids 引用还原为模型可用的媒体字节。 */
final class MediaHydrationAdvisor implements BaseAdvisor {

    private final Function<List<String>, List<Media>> loader;

    MediaHydrationAdvisor(Function<List<String>, List<Media>> loader) {
        this.loader = Objects.requireNonNull(loader, "loader 不能为空");
    }

    @Override
    public int getOrder() {
        return SessionMemoryAdvisor.DEFAULT_ORDER + 100;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        List<Message> instructions = request.prompt().getInstructions();
        boolean hasFiles = instructions.stream()
            .anyMatch(message -> message instanceof UserMessage
                && !MediaFileService.fileIdsOf(message.getMetadata()).isEmpty());
        if (!hasFiles) {
            return request;
        }

        Map<List<String>, List<Media>> cache = new HashMap<>();
        List<Message> hydrated = new ArrayList<>(instructions.size());
        for (Message message : instructions) {
            if (message instanceof UserMessage userMessage) {
                List<String> fileIds = MediaFileService.fileIdsOf(userMessage.getMetadata());
                if (!fileIds.isEmpty()) {
                    List<Media> media = cache.computeIfAbsent(fileIds, loader);
                    hydrated.add(userMessage.mutate().media(media).build());
                    continue;
                }
            }
            hydrated.add(message);
        }
        return request.mutate()
            .prompt(request.prompt().mutate().messages(hydrated).build())
            .build();
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }
}
