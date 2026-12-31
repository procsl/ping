package cn.procsl.ping.boot.agent.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

final class CliSessionStore {

    private final Path file;

    CliSessionStore() {
        this(Path.of(System.getProperty("user.home"), ".ping-agent", "cli-session.properties"));
    }

    CliSessionStore(Path file) {
        this.file = file.toAbsolutePath().normalize();
    }

    Optional<String> latest(String workspaceKey) {
        Properties properties = this.load();
        String value = properties.getProperty(workspaceKey);
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
    }

    void remember(String workspaceKey, String sessionId) {
        Properties properties = this.load();
        if (sessionId.equals(properties.getProperty(workspaceKey))) {
            return;
        }
        properties.setProperty(workspaceKey, sessionId);
        try {
            Path parent = this.file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (OutputStream output = Files.newOutputStream(this.file)) {
                properties.store(output, null);
            }
        } catch (IOException error) {
            throw new CliException("保存 CLI 会话状态失败: " + error.getMessage(), error);
        }
    }

    private Properties load() {
        Properties properties = new Properties();
        if (!Files.exists(this.file)) {
            return properties;
        }
        try (InputStream input = Files.newInputStream(this.file)) {
            properties.load(input);
        } catch (IOException error) {
            throw new CliException("读取 CLI 会话状态失败: " + error.getMessage(), error);
        }
        return properties;
    }
}
