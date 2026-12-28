package cn.procsl.ping.boot.ai.v2.command;

import java.util.Objects;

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
