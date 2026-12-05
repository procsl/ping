package cn.procsl.ping.boot.ai.agent;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试用的大模型录制/重放服务。
 *
 * <p>录制：请求路径的第一段是场景名，例如 /chat-basic/v1/chat/completions；
 * 服务把请求转发到真实模型，并把请求和响应按顺序写入 chat-basic.jsonl。</p>
 *
 * <p>重放：同一路径，按文件里的顺序返回下一条响应。</p>
 */
public final class LlmReplayServer implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final Path root;
    private final String targetBaseUrl;
    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<String, List<Exchange>> exchanges = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> cursors = new ConcurrentHashMap<>();
    private final Map<String, List<String>> requests = new ConcurrentHashMap<>();

    private LlmReplayServer(Path root, String targetBaseUrl) throws IOException {
        this.root = root;
        this.targetBaseUrl = targetBaseUrl;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", this::handle);
        this.server.start();
    }

    public static LlmReplayServer replay(Path root) throws IOException {
        return new LlmReplayServer(root, null);
    }

    public static LlmReplayServer record(Path root, String targetBaseUrl) throws IOException {
        return new LlmReplayServer(root, targetBaseUrl);
    }

    /** 给某个场景用的 base-url，例如 http://127.0.0.1:12345/chat-basic。 */
    public String baseUrl(String scenario) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/" + scenario;
    }

    /** 重放模式下收到的请求 body，按顺序排列。 */
    public List<String> receivedRequests(String scenario) {
        return List.copyOf(requests.getOrDefault(scenario, List.of()));
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String[] parts = path.split("/", 3);
            if (parts.length < 2 || parts[1].isBlank()) {
                send(exchange, 400, "text/plain", "missing scenario");
                return;
            }

            String scenario = safe(parts[1]);
            String rest = parts.length > 2 ? parts[2] : "";
            byte[] body = exchange.getRequestBody().readAllBytes();
            requests.computeIfAbsent(scenario, key -> new CopyOnWriteArrayList<>())
                .add(new String(body, StandardCharsets.UTF_8));

            if (targetBaseUrl == null) {
                replay(exchange, scenario);
            } else {
                record(exchange, scenario, rest,
                    exchange.getRequestURI().getRawQuery(), body);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            send(exchange, 500, "text/plain", "interrupted");
        } catch (RuntimeException ex) {
            send(exchange, 500, "text/plain", ex.getMessage());
        }
    }

    private void replay(HttpExchange exchange, String scenario) throws IOException {
        List<Exchange> list = exchanges.computeIfAbsent(scenario, this::load);
        int index = cursors.computeIfAbsent(scenario, key -> new AtomicInteger()).getAndIncrement();
        if (index >= list.size()) {
            send(exchange, 500, "text/plain",
                "no recorded response for " + scenario + " #" + index);
            return;
        }

        Response response = list.get(index).response();
        exchange.getResponseHeaders().set("Content-Type", response.contentType());
        exchange.sendResponseHeaders(response.status(), 0);
        try (OutputStream out = exchange.getResponseBody()) {
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            int start = 0;
            for (int i = 0; i < bytes.length; i++) {
                if (bytes[i] == '\n' && i + 1 < bytes.length && bytes[i + 1] == '\n') {
                    out.write(bytes, start, i + 2 - start);
                    out.flush();
                    start = i + 2;
                    i++;
                }
            }
            if (start < bytes.length) {
                out.write(bytes, start, bytes.length - start);
                out.flush();
            }
        }
    }

    private void record(HttpExchange exchange, String scenario, String rest,
                        String query, byte[] body) throws IOException, InterruptedException {
        String suffix = rest.isBlank() ? "" : "/" + rest;
        if (query != null && !query.isBlank()) {
            suffix += "?" + query;
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create(stripTrailingSlash(targetBaseUrl) + suffix))
            .method(exchange.getRequestMethod(), HttpRequest.BodyPublishers.ofByteArray(body));

        copyHeader(exchange, builder, "Content-Type");
        copyHeader(exchange, builder, "Authorization");
        copyHeader(exchange, builder, "Accept");
        copyHeader(exchange, builder, "OpenAI-Beta");

        HttpResponse<InputStream> upstream = http.send(
            builder.build(), HttpResponse.BodyHandlers.ofInputStream());

        String contentType = upstream.headers().firstValue("Content-Type")
            .orElse("application/json");
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(upstream.statusCode(), 0);

        ByteArrayOutputStream recorded = new ByteArrayOutputStream();
        try (InputStream in = upstream.body(); OutputStream out = exchange.getResponseBody()) {
            byte[] chunk = new byte[4096];
            int read;
            while ((read = in.read(chunk)) >= 0) {
                out.write(chunk, 0, read);
                out.flush();
                recorded.write(chunk, 0, read);
            }
        }

        Exchange value = new Exchange(
            new Request(exchange.getRequestMethod(), "/" + rest,
                new String(body, StandardCharsets.UTF_8)),
            new Response(upstream.statusCode(), contentType,
                recorded.toString(StandardCharsets.UTF_8)));
        append(scenario, value);
    }

    private List<Exchange> load(String scenario) {
        Path file = root.resolve(scenario + ".jsonl");
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            return Files.readAllLines(file).stream()
                .filter(line -> !line.isBlank())
                .map(line -> JSON.readValue(line, Exchange.class))
                .toList();
        } catch (IOException | RuntimeException ex) {
            throw new IllegalStateException("读取录制失败: " + file, ex);
        }
    }

    private synchronized void append(String scenario, Exchange exchange) {
        try {
            Files.createDirectories(root);
            Files.writeString(root.resolve(scenario + ".jsonl"),
                JSON.writeValueAsString(exchange) + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new IllegalStateException("写入录制失败: " + scenario, ex);
        }
    }

    private static void copyHeader(HttpExchange exchange, HttpRequest.Builder builder,
                                   String name) {
        String value = exchange.getRequestHeaders().getFirst(name);
        if (value != null && !value.isBlank()) {
            builder.header(name, value);
        }
    }

    private static void send(HttpExchange exchange, int status, String contentType,
                             String body) throws IOException {
        byte[] bytes = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String safe(String value) {
        return value.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    record Request(String method, String path, String body) {
    }

    record Response(int status, String contentType, String body) {
    }

    record Exchange(Request request, Response response) {
    }
}
