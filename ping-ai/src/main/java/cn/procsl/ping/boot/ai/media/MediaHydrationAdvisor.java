package cn.procsl.ping.boot.ai.media;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.content.Media;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 在会话历史合并与消息落库之后、调用模型之前，把 file_ids 引用和 read 工具媒体引用还原为模型可用媒体。 */
public final class MediaHydrationAdvisor implements BaseAdvisor {

    private static final String HYDRATED_FLAG = "ping.ai.media_hydrated";
    private static final int MAX_REQUEST_IMAGES = 10;
    private static final Pattern MEDIA_TAG_PATTERN = Pattern.compile(
        "<media\\s+[^>]*?file_id=\"([^\"]+)\"[^>]*?/>");

    private final MediaFileService mediaFiles;
    private final Set<String> modalities;

    public MediaHydrationAdvisor(MediaFileService mediaFiles, Set<String> modalities) {
        this.mediaFiles = mediaFiles;
        this.modalities = modalities;
    }

    @Override
    public int getOrder() {
        return SessionMemoryAdvisor.DEFAULT_ORDER + 100;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        List<Message> instructions = request.prompt().getInstructions();
        List<Message> hydrated = new ArrayList<>(instructions.size());
        boolean changed = false;
        int index = 0;
        while (index < instructions.size()) {
            Message message = instructions.get(index);
            if (message instanceof UserMessage userMessage) {
                Message next = hydrateUserMessage(userMessage);
                changed |= next != userMessage;
                hydrated.add(next);
                index += 1;
                continue;
            }
            if (message instanceof ToolResponseMessage) {
                int end = index;
                List<ToolResponseMessage> group = new ArrayList<>();
                while (end < instructions.size()
                    && instructions.get(end) instanceof ToolResponseMessage toolMessage) {
                    group.add(toolMessage);
                    end += 1;
                }
                List<Media> toolMedia = new ArrayList<>();
                List<Message> processedGroup = new ArrayList<>(group.size());
                for (ToolResponseMessage toolMessage : group) {
                    Message cleaned = hydrateToolMessage(toolMessage, toolMedia);
                    changed |= cleaned != toolMessage;
                    processedGroup.add(cleaned);
                }
                hydrated.addAll(processedGroup);
                if (!toolMedia.isEmpty()) {
                    changed = true;
                    hydrated.add(UserMessage.builder()
                        .text("以下是 read 工具读取到的媒体文件内容，请查看并分析：")
                        .media(dedupeMedia(toolMedia))
                        .metadata(Map.of(HYDRATED_FLAG, true))
                        .build());
                }
                index = end;
                continue;
            }
            hydrated.add(message);
            index += 1;
        }
        List<Message> capped = capHistoricalImages(hydrated);
        if (!changed && capped == hydrated) {
            return request;
        }
        return request.mutate()
            .prompt(request.prompt().mutate().messages(capped).build())
            .build();
    }

    private static List<Message> capHistoricalImages(List<Message> messages) {
        int remaining = MAX_REQUEST_IMAGES;
        Map<Integer, Integer> drops = new LinkedHashMap<>();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (!(messages.get(i) instanceof UserMessage user) || user.getMedia().isEmpty()) {
                continue;
            }
            int imageCount = 0;
            for (Media item : user.getMedia()) {
                if (isImage(item)) imageCount += 1;
            }
            if (imageCount > remaining) {
                drops.put(i, imageCount - remaining);
                remaining = 0;
            } else {
                remaining -= imageCount;
            }
        }
        if (drops.isEmpty()) {
            return messages;
        }
        List<Message> result = new ArrayList<>(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            Integer dropCount = drops.get(i);
            if (dropCount == null || !(messages.get(i) instanceof UserMessage user)) {
                result.add(messages.get(i));
                continue;
            }
            List<Media> kept = new ArrayList<>();
            int imageIndex = 0;
            for (Media item : user.getMedia()) {
                if (isImage(item)) {
                    imageIndex += 1;
                    if (imageIndex <= dropCount) {
                        continue;
                    }
                }
                kept.add(item);
            }
            String baseText = user.getText() == null ? "" : user.getText();
            String note = "（为控制单次请求图像数量，省略了 " + dropCount
                + " 张较早的图片；如需查看可用 read 工具按 file_id 读取。）";
            result.add(user.mutate().media(kept)
                .text(baseText.isBlank() ? note : baseText + "\n\n" + note)
                .build());
        }
        return result;
    }

    private static boolean isImage(Media item) {
        return item.getMimeType() != null
            && item.getMimeType().toString().toLowerCase(Locale.ROOT).startsWith("image/");
    }

    private Message hydrateUserMessage(UserMessage userMessage) {
        Map<String, Object> metadata = userMessage.getMetadata();
        List<String> fileIds = MediaFileService.fileIdsOf(metadata);
        List<String> modelIds = MediaFileService.modelFileIdsOf(metadata);
        if (modelIds.isEmpty() || Boolean.TRUE.equals(metadata.get(HYDRATED_FLAG))) {
            return userMessage;
        }
        List<String> displayIds = fileIds.isEmpty() ? modelIds : fileIds;
        MediaFileService.ModelPayload payload = mediaFiles.toModelPayload(displayIds, modelIds, modalities);
        Map<String, Object> updatedMetadata = new LinkedHashMap<>(metadata);
        updatedMetadata.put(HYDRATED_FLAG, true);
        UserMessage.Builder builder = userMessage.mutate().metadata(updatedMetadata);
        if (!payload.notes().isEmpty()) {
            String baseText = userMessage.getText() == null ? "" : userMessage.getText();
            String joined = String.join("\n\n", payload.notes());
            builder.text(baseText.isBlank() ? joined : baseText + "\n\n" + joined);
        }
        List<Media> merged = new ArrayList<>(userMessage.getMedia());
        merged.addAll(payload.media());
        builder.media(dedupeMedia(merged));
        return builder.build();
    }

    private Message hydrateToolMessage(ToolResponseMessage toolMessage, List<Media> sink) {
        List<ToolResponseMessage.ToolResponse> original = toolMessage.getResponses();
        List<ToolResponseMessage.ToolResponse> updated = new ArrayList<>(original.size());
        boolean changed = false;
        for (ToolResponseMessage.ToolResponse response : original) {
            String data = response.responseData();
            if (!"read".equals(response.name()) || data == null || !data.contains("<media ")) {
                updated.add(response);
                continue;
            }
            Matcher matcher = MEDIA_TAG_PATTERN.matcher(data);
            List<String> ids = new ArrayList<>();
            while (matcher.find()) {
                ids.add(matcher.group(1));
            }
            if (ids.isEmpty()) {
                updated.add(response);
                continue;
            }
            String cleanedText = matcher.replaceAll("").replaceAll("\\n{3,}", "\n\n").trim();
            MediaFileService.ModelPayload payload = mediaFiles.toModelPayload(ids, ids, modalities);
            if (!payload.notes().isEmpty()) {
                cleanedText = cleanedText + "\n\n" + String.join("\n\n", payload.notes());
            }
            sink.addAll(payload.media());
            updated.add(new ToolResponseMessage.ToolResponse(response.id(), response.name(), cleanedText));
            changed = true;
        }
        if (!changed) {
            return toolMessage;
        }
        return ToolResponseMessage.builder()
            .metadata(Map.copyOf(toolMessage.getMetadata()))
            .responses(updated)
            .build();
    }

    private static List<Media> dedupeMedia(List<Media> media) {
        Set<String> seenIds = new LinkedHashSet<>();
        List<Media> result = new ArrayList<>(media.size());
        for (Media item : media) {
            String id = item.getId();
            if (id != null && !seenIds.add(id)) {
                continue;
            }
            result.add(item);
        }
        return List.copyOf(result);
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }
}
