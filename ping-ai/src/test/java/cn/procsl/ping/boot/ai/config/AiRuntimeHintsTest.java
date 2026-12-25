package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.core.ReadTool;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class AiRuntimeHintsTest {

    @Test
    void registersToolAndChannelHints() {
        RuntimeHints hints = new RuntimeHints();
        new AiAotConfiguration.AiRuntimeHints().registerHints(hints, getClass().getClassLoader());
        assertNotNull(hints.reflection().getTypeHint(ReadTool.class));
    }
}
