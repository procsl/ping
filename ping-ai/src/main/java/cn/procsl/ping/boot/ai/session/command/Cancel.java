package cn.procsl.ping.boot.ai.session.command;

public record Cancel(String reason, String targetItemId, String commandId) implements Command {

    public Cancel(String reason) {
        this(reason, null, null);
    }
}
