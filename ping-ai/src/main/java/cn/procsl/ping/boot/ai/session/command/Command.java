package cn.procsl.ping.boot.ai.session.command;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.Objects;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type", defaultImpl = Configure.class)
@JsonSubTypes({
    @JsonSubTypes.Type(value = Message.class, name = "message"),
    @JsonSubTypes.Type(value = Approval.class, name = "approval"),
    @JsonSubTypes.Type(value = Cancel.class, name = "cancel"),
    @JsonSubTypes.Type(value = Configure.class, name = "configure")
})
public sealed interface Command
    permits Message, Approval, Cancel, Configure {

    String commandId();

    static Command message(Message command) {
        return Objects.requireNonNull(command, "command 不能为空");
    }

    static Command approval(Approval command) {
        return Objects.requireNonNull(command, "command 不能为空");
    }

    static Command cancel(Cancel command) {
        return Objects.requireNonNull(command, "command 不能为空");
    }

    static Command configure(Configure command) {
        return Objects.requireNonNull(command, "command 不能为空");
    }
}
