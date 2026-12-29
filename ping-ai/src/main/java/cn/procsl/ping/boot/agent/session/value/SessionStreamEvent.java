package cn.procsl.ping.boot.agent.session.value;

import com.fasterxml.jackson.annotation.JsonProperty;

public sealed interface SessionStreamEvent {

    @JsonProperty("type")
    String type();

    record Message(String messageId, String role, String text) implements SessionStreamEvent {
        public static Message of(String messageId, String role, String text) {
            return new Message(messageId, role, text);
        }

        @Override
        public String type() {
            return "session.message";
        }
    }

    record TextDelta(String text) implements SessionStreamEvent {
        public static TextDelta of(String text) {
            return new TextDelta(text);
        }

        @Override
        public String type() {
            return "llm.text.delta";
        }
    }

    record Ack(String commandId) implements SessionStreamEvent {
        public static Ack of(String commandId) {
            return new Ack(commandId);
        }

        @Override
        public String type() {
            return "session.ack";
        }
    }

    record Echo(String text) implements SessionStreamEvent {
        public static Echo of(String text) {
            return new Echo(text);
        }

        @Override
        public String type() {
            return "session.echo";
        }
    }

    record Error(String code, String message) implements SessionStreamEvent {
        public static Error of(String code, String message) {
            return new Error(code, message);
        }

        @Override
        public String type() {
            return "session.error";
        }
    }
}
