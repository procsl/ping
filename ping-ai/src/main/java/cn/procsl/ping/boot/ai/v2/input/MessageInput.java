package cn.procsl.ping.boot.ai.v2.input;

import cn.procsl.ping.boot.ai.permission.PermissionRule;

import java.util.List;

public record MessageInput(String text, List<String> fileIds, String delivery,
                           String inputId, List<PermissionRule> permissionRules) {

    public static final String AUTO = "AUTO";
    public static final String IMMEDIATE = "IMMEDIATE";
    public static final String QUEUE = "QUEUE";
    public static final String STEER = "STEER";

    public MessageInput {
        fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        permissionRules = permissionRules == null ? List.of() : List.copyOf(permissionRules);
        delivery = delivery == null || delivery.isBlank() ? AUTO : delivery.trim().toUpperCase(java.util.Locale.ROOT);
        if (!List.of(AUTO, IMMEDIATE, QUEUE, STEER).contains(delivery)) {
            throw new IllegalArgumentException("不支持的 delivery: " + delivery);
        }
    }

    public static MessageInput of(String text) {
        return new MessageInput(text, List.of(), AUTO, null, List.of());
    }

    public MessageInput withInputId(String value) {
        return new MessageInput(text, fileIds, delivery, value, permissionRules);
    }

    public MessageInput withDelivery(String value) {
        return new MessageInput(text, fileIds, value, inputId, permissionRules);
    }
}
