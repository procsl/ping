package cn.procsl.ping.boot.ai.cli;

import cn.procsl.ping.boot.ai.permission.PermissionRule;

import java.util.ArrayList;
import java.util.List;

/** run 子命令固定参数表解析器（无反射，兼容 GraalVM）。 */
public final class CliArgsParser {

    private CliArgsParser() {
    }

    public static CliRunOptions parse(String[] args) {
        String server = "http://127.0.0.1:10001";
        String model = null;
        String agent = null;
        String sessionId = null;
        boolean continueLast = false;
        boolean fork = false;
        List<String> files = new ArrayList<>();
        String format = "default";
        boolean auto = false;
        boolean archived = false;
        String dir = null;
        String title = null;
        String transport = "auto";
        List<String> permissions = new ArrayList<>();
        boolean help = false;
        List<String> promptParts = new ArrayList<>();
        boolean onlyPositional = false;

        List<String> tokens = args == null ? List.of() : List.of(args);
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (onlyPositional || !token.startsWith("-") || "-".equals(token)) {
                promptParts.add(token);
                continue;
            }
            if ("--".equals(token)) {
                onlyPositional = true;
                continue;
            }
            String name = token;
            String inlineValue = null;
            int eq = token.indexOf('=');
            if (token.startsWith("--")) {
                if (eq > 0) {
                    name = token.substring(0, eq);
                    inlineValue = token.substring(eq + 1);
                }
                switch (name) {
                    case "--help" -> {
                        rejectInlineValue(name, inlineValue);
                        help = true;
                        continue;
                    }
                    case "--continue" -> {
                        rejectInlineValue(name, inlineValue);
                        continueLast = true;
                        continue;
                    }
                    case "--fork" -> {
                        rejectInlineValue(name, inlineValue);
                        fork = true;
                        continue;
                    }
                    case "--auto" -> {
                        rejectInlineValue(name, inlineValue);
                        auto = true;
                        continue;
                    }
                    case "--archived" -> {
                        rejectInlineValue(name, inlineValue);
                        archived = true;
                        continue;
                    }
                    default -> {
                        // 其余为带值长参数
                    }
                }
            } else {
                char shortOpt = token.charAt(1);
                if (token.length() > 2) {
                    inlineValue = token.substring(2);
                    if (inlineValue.startsWith("=")) {
                        inlineValue = inlineValue.substring(1);
                    }
                }
                switch (shortOpt) {
                    case 'h' -> {
                        if (token.length() > 2) {
                            throw new CliUsageException("布尔参数不能带值: -h");
                        }
                        help = true;
                        continue;
                    }
                    case 'c' -> {
                        if (token.length() > 2) {
                            throw new CliUsageException("布尔参数不能带值: -c");
                        }
                        continueLast = true;
                        continue;
                    }
                    case 'm' -> name = "--model";
                    case 's' -> name = "--session";
                    case 'f' -> name = "--file";
                    default -> throw new CliUsageException("未知参数: " + token);
                }
            }

            String value = inlineValue;
            if (value == null) {
                if (i + 1 >= tokens.size()) {
                    throw new CliUsageException("参数缺少取值: " + name);
                }
                value = tokens.get(++i);
            }
            switch (name) {
                case "--server", "--attach" -> server = value;
                case "--model" -> model = value;
                case "--agent" -> agent = value;
                case "--session" -> sessionId = value;
                case "--file" -> files.add(value);
                case "--format" -> format = value;
                case "--dir" -> dir = value;
                case "--title" -> title = value;
                case "--permission" -> permissions.add(value);
                case "--transport" -> transport = value;
                default -> throw new CliUsageException("未知参数: " + token);
            }
        }

        for (String spec : permissions) {
            try {
                PermissionRule.parseSpec(spec);
            } catch (IllegalArgumentException error) {
                throw new CliUsageException(error.getMessage());
            }
        }
        if (!"default".equals(format) && !"json".equals(format)) {
            throw new CliUsageException("format 只能是 default 或 json: " + format);
        }
        transport = transport.trim().toLowerCase(java.util.Locale.ROOT);
        if ("http".equals(transport)) {
            transport = "rest";
        }
        if (!List.of("auto", "ws", "rest").contains(transport)) {
            throw new CliUsageException("transport 只能是 auto、ws 或 rest: " + transport);
        }
        if (sessionId != null && continueLast) {
            throw new CliUsageException("--session 与 --continue 不能同时使用");
        }
        if (fork && sessionId == null && !continueLast) {
            throw new CliUsageException("--fork 需配合 --session 或 --continue 使用");
        }
        String prompt = String.join(" ", promptParts).trim();
        if (!help && prompt.isEmpty() && files.isEmpty()) {
            throw new CliUsageException("缺少提示词内容，或使用 --file 指定要附加的文件");
        }
        return new CliRunOptions(server, model, agent, sessionId, continueLast, fork, files,
            format, auto, archived, dir, title, permissions, help, prompt, transport);
    }

    private static void rejectInlineValue(String name, String inlineValue) {
        if (inlineValue != null) {
            throw new CliUsageException("布尔参数不能带值: " + name);
        }
    }
}
