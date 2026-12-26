package cn.procsl.ping.boot.ai.session;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 会话收件箱中的一条待发送提示：queue 排队等待空闲后逐条执行，steer 在下一模型调用边界引导当前回合。 */
public record InboxItem(String id, String text, List<String> fileIds, List<String> modelFileIds,
                        String delivery, String createdAt) {

    public static final String DELIVERY_QUEUE = "queue";
    public static final String DELIVERY_STEER = "steer";

    public InboxItem {
        fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        modelFileIds = modelFileIds == null ? List.of() : List.copyOf(modelFileIds);
    }

    public static InboxItem of(String text, List<String> fileIds, List<String> modelFileIds,
                               String delivery) {
        return new InboxItem(UUID.randomUUID().toString(), text == null ? "" : text,
            fileIds, modelFileIds, delivery, Instant.now().toString());
    }

    public InboxItem withDelivery(String nextDelivery) {
        return new InboxItem(id, text, fileIds, modelFileIds, nextDelivery, createdAt);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("text", text);
        map.put("file_ids", new ArrayList<>(fileIds));
        map.put("model_file_ids", new ArrayList<>(modelFileIds));
        map.put("delivery", delivery);
        map.put("created_at", createdAt);
        return map;
    }

    @SuppressWarnings("unchecked")
    public static InboxItem fromMap(Map<String, Object> map) {
        List<String> fileIds = map.get("file_ids") instanceof List<?> raw
            ? raw.stream().filter(java.util.Objects::nonNull).map(Object::toString).toList()
            : List.of();
        List<String> modelFileIds = map.get("model_file_ids") instanceof List<?> raw
            ? raw.stream().filter(java.util.Objects::nonNull).map(Object::toString).toList()
            : List.of();
        Object text = map.get("text");
        Object delivery = map.get("delivery");
        Object createdAt = map.get("created_at");
        return new InboxItem(
            String.valueOf(map.get("id")),
            text == null ? "" : text.toString(),
            fileIds,
            modelFileIds,
            DELIVERY_STEER.equals(delivery) ? DELIVERY_STEER : DELIVERY_QUEUE,
            createdAt == null ? "" : createdAt.toString());
    }
}
