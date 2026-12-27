package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.tool.ReadTool;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class RuntimeHintsTest {

    @Test
    void registersToolAndChannelHints() {
        RuntimeHints hints = new RuntimeHints();
        new AotConfiguration.RuntimeHintsConfiguration().registerHints(hints, getClass().getClassLoader());
        assertNotNull(hints.reflection().getTypeHint(ReadTool.class));
        RuntimeHints sshHints = new RuntimeHints();
        new WorkspaceAotConfiguration.JSchHints().registerHints(sshHints, getClass().getClassLoader());
        assertNotNull(sshHints.reflection().getTypeHint(TypeReference.of("com.jcraft.jsch.DHG14")));
        assertNotNull(sshHints.reflection().getTypeHint(TypeReference.of("com.jcraft.jsch.UserAuthPublicKey")));
    }
}
