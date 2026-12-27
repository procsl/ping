package cn.procsl.ping.boot.ai.cli;

import java.util.List;

public record CliRunOptions(String server, String model, String agent, String sessionId,
                            boolean continueLast, boolean fork, List<String> files,
                            String format, boolean auto, boolean archived, String dir,
                            String title, List<String> permissions, boolean help,
                            String prompt, String transport) {

    public CliRunOptions {
        server = server == null || server.isBlank() ? "http://127.0.0.1:10001" : stripTrailingSlash(server.trim());
        files = files == null ? List.of() : List.copyOf(files);
        format = format == null ? "default" : format;
        permissions = permissions == null ? List.of() : List.copyOf(permissions);
        prompt = prompt == null ? "" : prompt;
        transport = transport == null || transport.isBlank() ? "auto" : transport;
    }

    public CliRunOptions(String server, String model, String agent, String sessionId,
                         boolean continueLast, boolean fork, List<String> files,
                         String format, boolean auto, boolean archived, String dir,
                         String title, List<String> permissions, boolean help, String prompt) {
        this(server, model, agent, sessionId, continueLast, fork, files, format, auto, archived,
            dir, title, permissions, help, prompt, "auto");
    }

    private static String stripTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/") && result.length() > 1) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
