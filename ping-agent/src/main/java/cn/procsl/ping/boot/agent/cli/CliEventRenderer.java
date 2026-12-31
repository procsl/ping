package cn.procsl.ping.boot.agent.cli;

import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import tools.jackson.databind.json.JsonMapper;

import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.Map;

final class CliEventRenderer {

    private final CliOutputFormat format;
    private final PrintStream out;
    private final PrintStream err;
    private final JsonMapper json;
    private final String sessionId;
    private boolean textStarted;
    private boolean lastCharNewline = true;

    CliEventRenderer(CliOutputFormat format, PrintStream out, PrintStream err,
                     JsonMapper json, String sessionId) {
        this.format = format;
        this.out = out;
        this.err = err;
        this.json = json;
        this.sessionId = sessionId;
    }

    void render(SessionStreamEvent event) {
        if (event == null) {
            return;
        }
        if (this.format == CliOutputFormat.JSON) {
            this.renderJson(event);
            return;
        }
        this.renderDefault(event);
    }

    private void renderDefault(SessionStreamEvent event) {
        if (event instanceof SessionStreamEvent.Delta delta) {
            String text = delta.message().getText();
            if (text != null && !text.isEmpty()) {
                this.out.print(text);
                this.out.flush();
                this.textStarted = true;
                this.lastCharNewline = text.endsWith("\n");
            }
            return;
        }
        if (event instanceof SessionStreamEvent.Approval approval) {
            String names = approval.toolCalls().stream()
                .map(SessionStreamEvent.Approval.Call::name)
                .reduce((a, b) -> a + ", " + b)
                .orElse("");
            this.err.println("等待工具审批: " + names);
            return;
        }
        if (event instanceof SessionStreamEvent.Error error) {
            this.err.println("Error: " + error.code() + ": " + error.message());
            this.err.flush();
            return;
        }
        if (event instanceof SessionStreamEvent.TurnEnd) {
            if (this.textStarted && !this.lastCharNewline) {
                this.out.println();
                this.out.flush();
                this.lastCharNewline = true;
            }
        }
    }

    private void renderJson(SessionStreamEvent event) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("session_id", this.sessionId);
        line.put("type", event.type());
        line.put("timestamp", System.currentTimeMillis());
        line.put("event", event);
        this.out.println(this.json.writeValueAsString(line));
        this.out.flush();
    }
}
