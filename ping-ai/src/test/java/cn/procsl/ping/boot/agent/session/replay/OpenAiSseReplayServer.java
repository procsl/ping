package cn.procsl.ping.boot.agent.session.replay;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class OpenAiSseReplayServer implements AutoCloseable {

    private final HttpServer server;
    private final List<String[]> payloads;
    private final long frameDelayMillis;
    private final AtomicInteger cursor = new AtomicInteger();
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicInteger clientDisconnectCount = new AtomicInteger();
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();

    public OpenAiSseReplayServer(Path sseFile, Duration frameDelay) throws IOException {
        this(List.of(Files.readString(sseFile, StandardCharsets.UTF_8)), frameDelay, 0);
    }

    public OpenAiSseReplayServer(List<String> ssePayloads, Duration frameDelay, int port) throws IOException {
        Objects.requireNonNull(ssePayloads, "ssePayloads 不能为空");
        if (ssePayloads.isEmpty()) {
            throw new IllegalArgumentException("ssePayloads 不能为空列表");
        }
        Objects.requireNonNull(frameDelay, "frameDelay 不能为空");
        this.payloads = new ArrayList<>();
        for (String payload : ssePayloads) {
            String[] frames = payload.replace("\r\n", "\n").split("\n\n");
            List<String> cleaned = new ArrayList<>();
            for (String frame : frames) {
                if (!frame.isBlank()) {
                    cleaned.add(frame.stripTrailing());
                }
            }
            this.payloads.add(cleaned.toArray(String[]::new));
        }
        this.frameDelayMillis = frameDelay.toMillis();
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.server.createContext("/", this::handle);
        this.server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "openai-sse-replay");
            thread.setDaemon(true);
            return thread;
        }));
    }

    public OpenAiSseReplayServer start() {
        this.server.start();
        return this;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + this.server.getAddress().getPort() + "/v1";
    }

    public int requestCount() {
        return this.requestCount.get();
    }

    public int clientDisconnectCount() {
        return this.clientDisconnectCount.get();
    }

    public List<String> requestBodies() {
        return List.copyOf(this.requestBodies);
    }

    @Override
    public void close() {
        this.server.stop(0);
    }

    private void handle(HttpExchange exchange) {
        try {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())
                || !exchange.getRequestURI().getPath().endsWith("/chat/completions")) {
                byte[] error = "{\"error\":{\"message\":\"not found\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(404, error.length);
                exchange.getResponseBody().write(error);
                exchange.close();
                return;
            }

            this.requestCount.incrementAndGet();
            this.requestBodies.add(body);
            String[] frames = this.payloads.get(
                Math.floorMod(this.cursor.getAndIncrement(), this.payloads.size()));

            exchange.getResponseHeaders().set("Content-Type", "text/event-stream;charset=UTF-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.sendResponseHeaders(200, 0);

            try (OutputStream out = exchange.getResponseBody()) {
                for (String frame : frames) {
                    out.write((frame + "\n\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    if (this.frameDelayMillis > 0) {
                        Thread.sleep(this.frameDelayMillis);
                    }
                }
            } catch (IOException clientGone) {
                this.clientDisconnectCount.incrementAndGet();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        } catch (IOException ioError) {
            exchange.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args.length > 0 ? args[0] : "src/test/resources/replay/text-basic.sse");
        Duration delay = Duration.ofMillis(args.length > 1 ? Long.parseLong(args[1]) : 50L);
        int port = args.length > 2 ? Integer.parseInt(args[2]) : 18080;
        List<String> payloads = List.of(Files.readString(file, StandardCharsets.UTF_8));
        try (OpenAiSseReplayServer server = new OpenAiSseReplayServer(payloads, delay, port)) {
            server.start();
            System.out.println("OpenAI SSE replay running: baseUrl=" + server.baseUrl()
                + " file=" + file + " frameDelayMs=" + delay.toMillis());
            new CountDownLatch(1).await();
        }
    }
}
