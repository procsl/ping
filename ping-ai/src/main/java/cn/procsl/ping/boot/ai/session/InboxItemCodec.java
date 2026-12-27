package cn.procsl.ping.boot.ai.session;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class InboxItemCodec {

    public Map<String, Object> toMap(InboxItem item) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", item.id());
        map.put("text", item.text());
        map.put("file_ids", new ArrayList<>(item.fileIds()));
        map.put("model_file_ids", new ArrayList<>(item.modelFileIds()));
        map.put("delivery", item.delivery());
        map.put("created_at", item.createdAt());
        map.put("status", item.status());
        return map;
    }

    public InboxItem fromMap(Map<String, Object> map) {
        List<String> fileIds = map.get("file_ids") instanceof List<?> raw
            ? raw.stream().filter(java.util.Objects::nonNull).map(Object::toString).toList()
            : List.of();
        List<String> modelFileIds = map.get("model_file_ids") instanceof List<?> raw
            ? raw.stream().filter(java.util.Objects::nonNull).map(Object::toString).toList()
            : List.of();
        Object text = map.get("text");
        Object delivery = map.get("delivery");
        Object createdAt = map.get("created_at");
        Object rawStatus = map.get("status");
        String status = rawStatus != null && InboxItem.STATUS_FAILED.equals(rawStatus.toString())
            ? InboxItem.STATUS_FAILED : InboxItem.STATUS_QUEUED;
        return new InboxItem(
            String.valueOf(map.get("id")),
            text == null ? "" : text.toString(),
            fileIds,
            modelFileIds,
            InboxItem.DELIVERY_STEER.equals(delivery) ? InboxItem.DELIVERY_STEER : InboxItem.DELIVERY_QUEUE,
            createdAt == null ? "" : createdAt.toString(),
            status);
    }
}
