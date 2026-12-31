package cn.procsl.ping.boot.agent.cli;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

final class CliStdin {

    private static final long READY_POLL_MILLIS = 20;
    private static final long READY_GRACE_MILLIS = 200;

    private CliStdin() {
    }

    static String resolve(InputStream input, boolean terminal, String message) {
        if (terminal) {
            if (hasText(message)) {
                return message;
            }
            throw new CliException("必须提供消息或通过 stdin 输入");
        }
        if (!hasText(message)) {
            String piped = readAll(input);
            if (!hasText(piped)) {
                throw new CliException("必须提供消息或通过 stdin 输入");
            }
            return piped;
        }
        if (awaitReady(input, Duration.ofMillis(READY_GRACE_MILLIS))) {
            String piped = readAll(input);
            if (hasText(piped)) {
                return message + "\n" + piped;
            }
        }
        return message;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static boolean awaitReady(InputStream input, Duration grace) {
        long deadline = System.nanoTime() + grace.toNanos();
        while (true) {
            try {
                if (input.available() > 0) {
                    return true;
                }
            } catch (IOException error) {
                return false;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(READY_POLL_MILLIS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private static String readAll(InputStream input) {
        try {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new CliException("读取 stdin 失败: " + error.getMessage(), error);
        }
    }
}
