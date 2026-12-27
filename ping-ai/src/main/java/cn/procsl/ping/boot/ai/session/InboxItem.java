package cn.procsl.ping.boot.ai.session;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record InboxItem(String id, String text, List<String> fileIds, List<String> modelFileIds,
                        String delivery, String createdAt, String status) {

    public static final String DELIVERY_QUEUE = "queue";
    public static final String DELIVERY_STEER = "steer";
    public static final String STATUS_QUEUED = "queued";
    public static final String STATUS_DISPATCHING = "dispatching";
    public static final String STATUS_FAILED = "failed";

    public InboxItem {
        fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        modelFileIds = modelFileIds == null ? List.of() : List.copyOf(modelFileIds);
        status = status == null || status.isBlank() ? STATUS_QUEUED : status;
    }

    public InboxItem(String id, String text, List<String> fileIds, List<String> modelFileIds,
                     String delivery, String createdAt) {
        this(id, text, fileIds, modelFileIds, delivery, createdAt, STATUS_QUEUED);
    }

    public static InboxItem of(String text, List<String> fileIds, List<String> modelFileIds,
                               String delivery) {
        return new InboxItem(UUID.randomUUID().toString(), text == null ? "" : text,
            fileIds, modelFileIds, delivery, Instant.now().toString(), STATUS_QUEUED);
    }

    public InboxItem withDelivery(String nextDelivery) {
        return new InboxItem(id, text, fileIds, modelFileIds, nextDelivery, createdAt, status);
    }

    public InboxItem withStatus(String nextStatus) {
        return new InboxItem(id, text, fileIds, modelFileIds, delivery, createdAt, nextStatus);
    }
}
