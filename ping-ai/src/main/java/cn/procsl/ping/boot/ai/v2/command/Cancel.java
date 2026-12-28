package cn.procsl.ping.boot.ai.v2.command;

public record Cancel(String reason, String targetItemId, String commandId) implements Command {

    public Cancel(String reason) {
        this(reason, null, null);
    }
}
