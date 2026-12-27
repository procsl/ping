package cn.procsl.ping.boot.ai.cli;

import cn.procsl.ping.boot.ai.run.AgentRunService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** ping-ai 非交互命令行入口（attach 到常驻服务，不启动 Spring 容器）。 */
public final class PingAiCli {

    public static final String SUBCOMMAND = "run";

    public static final String USAGE = """
        用法: java -jar ping-ai.jar run [选项] <提示词...>

        非交互式向运行中的 ping-ai 服务提交一次任务并退出。

        选项:
          --server, --attach <url>   服务端地址（默认 http://127.0.0.1:10001）
          -m, --model <名称或ID>      指定模型（模型名 / 配置名称 / 数字 ID）
              --agent <名称或ID>      指定 Agent 配置（名称或数字 ID）
          -s, --session <id>         继续指定会话
          -c, --continue             继续最近一次非归档会话（不存在则新建）
              --fork                 从目标会话分叉（需配合 --session 或 --continue）
          -f, --file <路径>          上传并附加文件（可多次指定，支持代码/文本/图片/PDF/音视频）
              --format <default|json> 输出格式：default 输出助手文本，json 原样输出 NDJSON 事件流
              --transport <auto|ws|rest> 通道模式：auto 优先 WS 失败后回退 REST，ws 仅 WS，rest 优先 REST 失败后回退 WS
              --auto                 自动批准非 deny 的待确认工具调用（默认拒绝需确认项）
              --archived             将会话创建为归档状态（不干扰日常会话列表与 -c 查找）
              --permission <规则>     追加权限规则 tool:resource:effect（可多次指定，如 "shell:git *:allow"）
              --dir <路径>            解析 --file 相对路径时使用的本地工作目录
              --title <标题>          新会话标题
          -h, --help                 显示帮助

        退出码: 0 成功完成；1 模型/工具执行失败或审批被拒；2 参数错误（含 HTTP 400）。
        输出约定: stdout 只输出结果或 NDJSON 事件；会话 ID、进度与错误信息写到 stderr。
        """;

    private final JsonMapper json = JsonMapper.builder().build();
    private final Duration requestTimeout;

    public PingAiCli() {
        this(Duration.ofMinutes(35));
    }

    public PingAiCli(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    public static boolean supports(String[] args) {
        return args != null && args.length > 0 && SUBCOMMAND.equals(args[0]);
    }

    public static Integer entry(String[] args, PrintStream out, PrintStream err) {
        if (!supports(args)) {
            return null;
        }
        String[] runArgs = new String[args.length - 1];
        System.arraycopy(args, 1, runArgs, 0, runArgs.length);
        return new PingAiCli().execute(runArgs, out, err);
    }

    public int execute(String[] runArgs, PrintStream out, PrintStream err) {
        CliRunOptions options;
        try {
            options = CliArgsParser.parse(runArgs);
        } catch (CliUsageException error) {
            err.println("参数错误: " + error.getMessage());
            err.print(USAGE);
            return 2;
        }
        if (options.help()) {
            out.print(USAGE);
            return 0;
        }

        PingAiHttpClient client = new PingAiHttpClient(options.server(), requestTimeout);
        try {
            Long agentId = resolveAgentId(client, options.agent());
            ModelSelection model = resolveModel(client, options.model());
            List<String> fileIds = uploadFiles(client, options);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("text", options.prompt());
            if (options.sessionId() != null) {
                body.put("session_id", options.sessionId());
            }
            if (options.continueLast()) {
                body.put("continue_session", true);
            }
            if (options.fork()) {
                body.put("fork", true);
            }
            if (!fileIds.isEmpty()) {
                body.put("file_ids", fileIds);
            }
            if (agentId != null) {
                body.put("agent_id", agentId);
            }
            if (model.modelId() != null) {
                body.put("model_id", model.modelId());
            }
            if (model.modelName() != null) {
                body.put("model_name", model.modelName());
            }
            if (options.title() != null && !options.title().isBlank()) {
                body.put("title", options.title());
            }
            if (options.archived()) {
                body.put("archived", true);
            }
            if (options.auto()) {
                body.put("auto", true);
            }
            if (!options.permissions().isEmpty()) {
                List<Map<String, String>> rules = new ArrayList<>();
                for (String spec : options.permissions()) {
                    PermissionRule rule = PermissionRule.parseSpec(spec);
                    rules.add(Map.of(
                        "tool", rule.tool(),
                        "resource", rule.resource(),
                        "effect", rule.effect().value()));
                }
                body.put("permissions", rules);
            }

            RunSummary summary = new RunSummary();
            boolean jsonFormat = "json".equals(options.format());
            streamRun(options, client, body, line -> {
                if (jsonFormat) {
                    out.println(line);
                    out.flush();
                }
                handleEventLine(line, options.format(), out, err, summary);
            });

            if (!summary.finishedSeen) {
                err.println("运行异常结束: 响应流中缺少 run.finished 事件");
                return 1;
            }
            if (AgentRunService.STATUS_COMPLETED.equals(summary.status)) {
                if (!jsonFormat && summary.sawText && !summary.endsWithNewline) {
                    out.println();
                }
                return 0;
            }
            String detail = summary.errorMessage != null && !summary.errorMessage.isBlank()
                ? summary.errorMessage : statusMessage(summary.status);
            err.println("运行未成功 (" + summary.status + "): " + detail);
            if (summary.sessionId != null && !jsonFormat && !summary.sessionAnnounced) {
                err.println("会话 ID: " + summary.sessionId);
            }
            return 1;
        } catch (UnknownOptionException error) {
            err.println("参数错误: " + error.getMessage());
            return 2;
        } catch (PingAiHttpClient.HttpFailure error) {
            String message = client.errorMessageOf(error.body());
            err.println("请求失败 (HTTP " + error.status() + "): " + message);
            return error.status() == 400 ? 2 : 1;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            err.println("运行已中断");
            return 1;
        } catch (Exception error) {
            err.println("运行失败: " + rootMessage(error));
            return 1;
        }
    }

    private void streamRun(CliRunOptions options, PingAiHttpClient httpClient,
                           Map<String, Object> body, Consumer<String> consumer)
            throws Exception {
        PingAiWebSocketClient wsClient = new PingAiWebSocketClient(options.server(), requestTimeout);
        List<RunStreamCall> candidates = switch (options.transport()) {
            case "ws" -> List.of(wsClient::streamRun);
            case "rest" -> List.of(httpClient::streamRun, wsClient::streamRun);
            default -> List.of(wsClient::streamRun, httpClient::streamRun);
        };

        for (int index = 0; index < candidates.size(); index++) {
            RunStreamCall candidate = candidates.get(index);
            boolean hasNext = index + 1 < candidates.size();
            boolean[] emitted = {false};
            try {
                candidate.run(body, line -> {
                    emitted[0] = true;
                    consumer.accept(line);
                });
                return;
            } catch (PingAiHttpClient.HttpFailure error) {
                if (hasNext && !emitted[0]
                        && unsupportedTransportStatus(error.status(), error.body())) {
                    continue;
                }
                throw error;
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw error;
            } catch (Exception error) {
                if (hasNext && !emitted[0]) {
                    continue;
                }
                throw error;
            }
        }
    }

    private static boolean unsupportedTransportStatus(int status, String body) {
        if (status == 405 || status == 501 || status == 502 || status == 503 || status == 504) {
            return true;
        }
        if (status != 404) {
            return false;
        }
        try {
            tools.jackson.databind.JsonNode node = JsonMapper.builder().build().readTree(body);
            tools.jackson.databind.JsonNode code = node == null ? null : node.get("error_code");
            return code == null || code.isNull() || "NOT_FOUND".equals(code.asString());
        } catch (RuntimeException error) {
            return true;
        }
    }

    @FunctionalInterface
    private interface RunStreamCall {
        void run(Map<String, Object> body, Consumer<String> consumer) throws Exception;
    }

    private void handleEventLine(String line, String format, PrintStream out, PrintStream err,
                                 RunSummary summary) {
        JsonNode root;
        try {
            root = json.readTree(line);
        } catch (RuntimeException error) {
            err.println("收到非 JSON 事件行，已忽略: " + abbreviate(line));
            return;
        }
        if (root == null || !root.isObject()) {
            return;
        }
        String type = text(root.get("type"));
        JsonNode payload = root.get("payload");
        if (AgentRunService.EVENT_STARTED.equals(type)) {
            String sid = payload == null ? null : text(payload.get("session_id"));
            summary.sessionId = sid;
            if (!"json".equals(format) && sid != null) {
                err.println("会话 ID: " + sid);
                summary.sessionAnnounced = true;
            }
        } else if ("llm.text.delta".equals(type)) {
            String delta = payload == null ? null : text(payload.get("text"));
            if (delta != null && !delta.isEmpty()) {
                summary.sawText = true;
                summary.endsWithNewline = delta.endsWith("\n");
                if (!"json".equals(format)) {
                    out.print(delta);
                    out.flush();
                }
            }
        } else if (AgentRunService.EVENT_FINISHED.equals(type)) {
            summary.finishedSeen = true;
            summary.status = payload == null ? null : text(payload.get("status"));
            String sid = payload == null ? null : text(payload.get("session_id"));
            if (sid != null) {
                summary.sessionId = sid;
            }
            summary.errorMessage = payload == null ? null : text(payload.get("error_message"));
        }
    }

    private static Long resolveAgentId(PingAiHttpClient client, String agentOption)
            throws Exception {
        if (agentOption == null || agentOption.isBlank()) {
            return null;
        }
        List<JsonNode> configs = client.getList("/v1/ai/agent-configs");
        for (JsonNode node : configs) {
            Long id = numberValue(node.get("id"));
            String name = text(node.get("name"));
            if (agentOption.equals(name) || (id != null && agentOption.equals(String.valueOf(id)))) {
                return id;
            }
        }
        throw new UnknownOptionException("找不到 Agent 配置: " + agentOption);
    }

    private static ModelSelection resolveModel(PingAiHttpClient client, String modelOption)
            throws Exception {
        if (modelOption == null || modelOption.isBlank()) {
            return new ModelSelection(null, null);
        }
        List<JsonNode> configs = client.getList("/v1/ai/model-configs");
        for (JsonNode node : configs) {
            Long id = numberValue(node.get("id"));
            String name = text(node.get("name"));
            String model = text(node.get("model"));
            if ((id != null && modelOption.equals(String.valueOf(id)))
                    || modelOption.equals(name) || modelOption.equals(model)) {
                return new ModelSelection(id, null);
            }
        }
        return new ModelSelection(null, modelOption.trim());
    }

    private static List<String> uploadFiles(PingAiHttpClient client, CliRunOptions options)
            throws Exception {
        List<String> ids = new ArrayList<>();
        Path base = options.dir() != null && !options.dir().isBlank()
            ? Path.of(options.dir()) : Path.of("");
        for (String rawFile : options.files()) {
            Path candidate = Path.of(rawFile);
            Path file = (candidate.isAbsolute() ? candidate : base.resolve(candidate)).normalize();
            if (!Files.isRegularFile(file)) {
                throw new UnknownOptionException("文件不存在或不是普通文件: " + file);
            }
            ids.add(client.uploadFile(file));
        }
        return ids;
    }

    private static String statusMessage(String status) {
        if (AgentRunService.STATUS_APPROVAL_DENIED.equals(status)) {
            return "需要确认的工具调用被拒绝（可在受控环境使用 --auto 自动批准非 deny 项）";
        }
        return "未知状态";
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    private static Long numberValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            return Long.valueOf(node.asString().trim());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static String abbreviate(String value) {
        return value.length() <= 120 ? value : value.substring(0, 120) + "...";
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current.getCause() != null && current.getCause() != current && depth < 10) {
            current = current.getCause();
            depth++;
        }
        return current.getMessage() != null ? current.getMessage() : current.getClass().getSimpleName();
    }

    private record ModelSelection(Long modelId, String modelName) {
    }

    private static final class UnknownOptionException extends Exception {
        UnknownOptionException(String message) {
            super(message);
        }
    }

    private static final class RunSummary {
        private String sessionId;
        private String status;
        private String errorMessage;
        private boolean finishedSeen;
        private boolean sessionAnnounced;
        private boolean sawText;
        private boolean endsWithNewline;
    }
}
