package cn.procsl.ping.boot.agent.cli;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CliParser {

    static final String USAGE = """
        用法:
          ping-agent run [选项] [消息...]

        选项:
          -c, --continue                继续当前工作区最近的会话
          -s, --session <id>            指定或创建会话 ID
          -w, --workspace <id>          使用工作区 ID
          --dir <path>                  直接使用本地目录作为工作区
          --provider <id>               指定模型 Provider，如 openai、anthropic、ollama
          -m, --model <model>           覆盖模型名称
          --reasoning-effort <level>    设置推理强度
          --title <text>                设置新会话标题
          --format <default|json>       输出格式，json 输出 JSONL 事件流
          --auto                        自动批准非交互模式下的工具调用
          --timeout <duration>          运行超时，如 30s、10m、1h
          -h, --help                    显示帮助
        """;

    private static final Pattern DURATION = Pattern.compile("^(\\d+)(ms|s|m|h)?$");

    private CliParser() {
    }

    static CliInvocation parse(String[] args) {
        if (args == null || args.length == 0) {
            throw new CliException("缺少命令，使用 run 或 --help");
        }
        String command = args[0];
        if (isHelp(command)) {
            return new CliInvocation.Help();
        }
        if (!"run".equals(command)) {
            throw new CliException("未知命令: " + command);
        }
        return parseRun(args);
    }

    private static CliInvocation parseRun(String[] args) {
        boolean continueSession = false;
        String sessionId = null;
        String workspaceId = null;
        String directory = null;
        String provider = null;
        String model = null;
        String reasoningEffort = null;
        String title = null;
        CliOutputFormat format = CliOutputFormat.DEFAULT;
        boolean autoApprove = false;
        Duration timeout = null;
        List<String> message = new ArrayList<>();
        boolean positionalOnly = false;

        for (int i = 1; i < args.length; i++) {
            String token = args[i];
            if (positionalOnly) {
                message.add(token);
                continue;
            }
            if ("--".equals(token)) {
                positionalOnly = true;
                continue;
            }
            if (!token.startsWith("-") || "-".equals(token)) {
                message.add(token);
                continue;
            }
            String name = token;
            String inlineValue = null;
            int equals = token.indexOf('=');
            if (equals > 0) {
                name = token.substring(0, equals);
                inlineValue = token.substring(equals + 1);
            }
            switch (name) {
                case "-h", "--help" -> {
                    rejectInlineValue(name, inlineValue);
                    return new CliInvocation.Help();
                }
                case "-c", "--continue" -> {
                    rejectInlineValue(name, inlineValue);
                    continueSession = true;
                }
                case "-s", "--session" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    sessionId = entry.value();
                    i = entry.nextIndex();
                }
                case "-w", "--workspace" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    workspaceId = entry.value();
                    i = entry.nextIndex();
                }
                case "--dir" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    directory = entry.value();
                    i = entry.nextIndex();
                }
                case "--provider" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    provider = entry.value();
                    i = entry.nextIndex();
                }
                case "-m", "--model" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    model = entry.value();
                    i = entry.nextIndex();
                }
                case "--reasoning-effort" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    reasoningEffort = entry.value();
                    i = entry.nextIndex();
                }
                case "--title" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    title = entry.value();
                    i = entry.nextIndex();
                }
                case "--format" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    format = CliOutputFormat.parse(entry.value());
                    i = entry.nextIndex();
                }
                case "--auto" -> {
                    rejectInlineValue(name, inlineValue);
                    autoApprove = true;
                }
                case "--timeout" -> {
                    ValueEntry entry = value(args, i, name, inlineValue);
                    timeout = parseDuration(entry.value());
                    i = entry.nextIndex();
                }
                default -> throw new CliException("未知选项: " + name);
            }
        }

        if (continueSession && sessionId != null) {
            throw new CliException("--continue 与 --session 不能同时使用");
        }
        if (directory != null && workspaceId != null) {
            throw new CliException("--dir 与 --workspace 不能同时使用");
        }
        String text = message.isEmpty() ? null : String.join(" ", message);
        return new CliInvocation.Run(new CliRunOptions(text, continueSession, sessionId, workspaceId, directory,
            provider, model, reasoningEffort, title, format, autoApprove, timeout));
    }

    private static boolean isHelp(String token) {
        return "help".equals(token) || "-h".equals(token) || "--help".equals(token);
    }

    private static void rejectInlineValue(String name, String inlineValue) {
        if (inlineValue != null) {
            throw new CliException(name + " 不接受参数值");
        }
    }

    private static ValueEntry value(String[] args, int index, String name, String inlineValue) {
        if (inlineValue != null) {
            if (inlineValue.isEmpty()) {
                throw new CliException(name + " 需要参数值");
            }
            return new ValueEntry(inlineValue, index);
        }
        if (index + 1 >= args.length) {
            throw new CliException(name + " 需要参数值");
        }
        return new ValueEntry(args[index + 1], index + 1);
    }

    private static Duration parseDuration(String raw) {
        Matcher matcher = DURATION.matcher(raw);
        if (!matcher.matches()) {
            throw new CliException("非法超时时间: " + raw);
        }
        long amount = Long.parseLong(matcher.group(1));
        if (amount <= 0) {
            throw new CliException("超时时间必须大于 0: " + raw);
        }
        String unit = matcher.group(2) == null ? "s" : matcher.group(2);
        return switch (unit) {
            case "ms" -> Duration.ofMillis(amount);
            case "s" -> Duration.ofSeconds(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            default -> throw new CliException("非法超时时间: " + raw);
        };
    }

    private record ValueEntry(String value, int nextIndex) {
    }
}
