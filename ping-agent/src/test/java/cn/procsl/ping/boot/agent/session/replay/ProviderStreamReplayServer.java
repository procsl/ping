package cn.procsl.ping.boot.agent.session.replay;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class ProviderStreamReplayServer implements AutoCloseable {

    private final HttpServer server;
    private final String pathSuffix;
    private final String contentType;
    private final List<String> frames;
    private final String frameTerminator;
    private final long frameDelayMillis;
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicInteger clientDisconnectCount = new AtomicInteger();
    private final List<String> requestBodies = new CopyOnWriteArrayList<>();

    private ProviderStreamReplayServer(String pathSuffix, String contentType, List<String> frames,
                                       String frameTerminator, Duration frameDelay, int port) throws IOException {
        this.pathSuffix = Objects.requireNonNull(pathSuffix, "pathSuffix 不能为空");
        this.contentType = Objects.requireNonNull(contentType, "contentType 不能为空");
        this.frames = List.copyOf(frames);
        this.frameTerminator = Objects.requireNonNull(frameTerminator, "frameTerminator 不能为空");
        this.frameDelayMillis = Objects.requireNonNull(frameDelay, "frameDelay 不能为空").toMillis();
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.server.createContext("/", this::handle);
        this.server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "provider-stream-replay");
            thread.setDaemon(true);
            return thread;
        }));
    }

    public static ProviderStreamReplayServer sse(String pathSuffix, String payload, Duration frameDelay)
        throws IOException {
        List<String> frames = new ArrayList<>();
        for (String frame : payload.replace("\r\n", "\n").split("\n\n")) {
            if (!frame.isBlank()) {
                frames.add(frame.stripTrailing());
            }
        }
        return new ProviderStreamReplayServer(pathSuffix, "text/event-stream;charset=UTF-8",
            frames, "\n\n", frameDelay, 0);
    }

    public static ProviderStreamReplayServer ndjson(String pathSuffix, String payload, Duration frameDelay)
        throws IOException {
        List<String> frames = new ArrayList<>();
        for (String line : payload.replace("\r\n", "\n").split("\n")) {
            if (!line.isBlank()) {
                frames.add(line.stripTrailing());
            }
        }
        return new ProviderStreamReplayServer(pathSuffix, "application/x-ndjson",
            frames, "\n", frameDelay, 0);
    }

    public ProviderStreamReplayServer start() {
        this.server.start();
        return this;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + this.server.getAddress().getPort();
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
                || !exchange.getRequestURI().getPath().endsWith(this.pathSuffix)) {
                byte[] error = "{\"error\":{\"message\":\"not found\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(404, error.length);
                exchange.getResponseBody().write(error);
                exchange.close();
                return;
            }

            this.requestCount.incrementAndGet();
            this.requestBodies.add(body);
            exchange.getResponseHeaders().set("Content-Type", this.contentType);
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.sendResponseHeaders(200, 0);

            try (OutputStream out = exchange.getResponseBody()) {
                for (String frame : this.frames) {
                    out.write((frame + this.frameTerminator).getBytes(StandardCharsets.UTF_8));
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
}
