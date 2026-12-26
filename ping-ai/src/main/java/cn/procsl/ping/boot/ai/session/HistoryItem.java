package cn.procsl.ping.boot.ai.session;

import org.springframework.ai.chat.messages.Message;

import java.time.Instant;

public record HistoryItem(String id, Message message, String errorCode,
                          String errorMessage, Usage usage, Instant timestamp) {

    public boolean isError() {
        return message == null && usage == null;
    }

    public boolean isUsage() {
        return message == null && usage != null;
    }
}
