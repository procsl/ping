package cn.procsl.ping.boot.ai.session.command;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Locale;

public enum Delivery {
    AUTO, IMMEDIATE, QUEUE, STEER;

    @JsonCreator
    public static Delivery parse(String value) {
        if (value == null || value.isBlank()) {
            return AUTO;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        for (Delivery delivery : values()) {
            if (delivery.name().equals(normalized)) {
                return delivery;
            }
        }
        throw new IllegalArgumentException("不支持的 delivery: " + value);
    }
}
