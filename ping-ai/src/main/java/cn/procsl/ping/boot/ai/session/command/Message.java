package cn.procsl.ping.boot.ai.session.command;

import cn.procsl.ping.boot.ai.permission.PermissionRule;

import java.util.List;

public record Message(String text, List<String> fileIds, Delivery delivery,
                             String commandId, List<PermissionRule> permissionRules) implements Command {

    public Message {
        fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        permissionRules = permissionRules == null ? List.of() : List.copyOf(permissionRules);
        delivery = delivery == null ? Delivery.AUTO : delivery;
    }

    public static Message of(String text) {
        return new Message(text, List.of(), Delivery.AUTO, null, List.of());
    }

    public Message withCommandId(String value) {
        return new Message(text, fileIds, delivery, value, permissionRules);
    }

    public Message withDelivery(Delivery value) {
        return new Message(text, fileIds, value, commandId, permissionRules);
    }

    public Message withFileIds(List<String> value) {
        return new Message(text, value, delivery, commandId, permissionRules);
    }
}
