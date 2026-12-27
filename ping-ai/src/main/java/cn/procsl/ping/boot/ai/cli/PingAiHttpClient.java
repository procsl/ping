package cn.procsl.ping.boot.ai.cli;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** CLI 侧的轻量 HTTP 客户端（JDK HttpClient + Jackson 3，无 Spring 容器依赖）。 */
final class PingAiHttpClient {

    static final String NDJSON_MEDIA_TYPE = "application/x-ndjson";

    private final String server;
    private final JsonMapper json;
    private final HttpClient http;
    private final Duration requestTimeout;

    PingAiHttpClient(String server, Duration requestTimeout) {
        this.server = httpBaseUrl(server);
        this.json = JsonMapper.builder().build();
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
        this.requestTimeout = requestTimeout;
    }

    List<JsonNode> getList(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(server + path))
            .timeout(requestTimeout)
            .header("Accept", "application/json")
            .GET()
            .build();
        HttpResponse<String> response = http.send(request,
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() >= 300) {
            throw new HttpFailure(response.statusCode(), response.body());
        }
        JsonNode root = json.readTree(response.body());
        List<JsonNode> items = new ArrayList<>();
        if (root != null && root.isArray()) {
            for (int i = 0; i < root.size(); i++) {
                items.add(root.get(i));
            }
        }
        return items;
    }

    String uploadFile(Path file) throws IOException, InterruptedException {
        byte[] bytes = Files.readAllBytes(file);
        String fileName = file.getFileName() == null ? "file" : file.getFileName().toString();
        String contentType = Files.probeContentType(file);
        MultipartPayload multipart = encodeMultipart(fileName,
            contentType == null || contentType.isBlank() ? "application/octet-stream" : contentType,
            bytes);
        HttpRequest request = HttpRequest.newBuilder(URI.create(server + "/v1/ai/files"))
            .timeout(requestTimeout)
            .header("Content-Type", multipart.contentTypeHeader())
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(multipart.body()))
            .build();
        HttpResponse<String> response = http.send(request,
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() >= 300) {
            throw new HttpFailure(response.statusCode(), response.body());
        }
        JsonNode root = json.readTree(response.body());
        JsonNode idNode = root == null ? null : root.get("id");
        if (idNode == null || idNode.isNull() || idNode.asString().isBlank()) {
            throw new IOException("上传文件响应缺少 id: " + response.body());
        }
        return idNode.asString();
    }

    void streamRun(Map<String, Object> body, Consumer<String> lineConsumer)
            throws IOException, InterruptedException {
        byte[] payload = json.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(server + "/v1/ai/runs"))
            .timeout(requestTimeout)
            .header("Content-Type", "application/json")
            .header("Accept", NDJSON_MEDIA_TYPE)
            .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
            .build();
        HttpResponse<InputStream> response = http.send(request,
            HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() >= 300) {
            String errorText;
            try (InputStream in = response.body()) {
                errorText = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            throw new HttpFailure(response.statusCode(), errorText);
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    lineConsumer.accept(line);
                }
            }
        }
    }

    static String httpBaseUrl(String server) {
        String value = server == null || server.isBlank() ? "http://127.0.0.1:10001" : server.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.endsWith("/v1/channel/ai")) {
            value = value.substring(0, value.length() - "/v1/channel/ai".length());
        }
        if (value.startsWith("wss://")) {
            return "https://" + value.substring("wss://".length());
        }
        if (value.startsWith("ws://")) {
            return "http://" + value.substring("ws://".length());
        }
        return value;
    }

    static String wsUrl(String server) {
        String base = httpBaseUrl(server);
        String wsBase;
        if (base.startsWith("https://")) {
            wsBase = "wss://" + base.substring("https://".length());
        } else if (base.startsWith("http://")) {
            wsBase = "ws://" + base.substring("http://".length());
        } else {
            wsBase = base;
        }
        return wsBase + "/v1/channel/ai";
    }

    String errorMessageOf(String body) {
        if (body == null || body.isBlank()) {
            return "请求失败";
        }
        try {
            JsonNode node = json.readTree(body);
            JsonNode message = node == null ? null : node.get("error_message");
            if (message != null && !message.isNull() && !message.asString().isBlank()) {
                return message.asString();
            }
        } catch (RuntimeException ignored) {
            // 非 JSON 错误体直接返回原文
        }
        return body.strip();
    }

    static MultipartPayload encodeMultipart(String fileName, String contentType, byte[] bytes) {
        String boundary = "----PingAiCliBoundary" + Long.toHexString(System.nanoTime());
        String safeFileName = fileName.replace("\"", "_").replace("\r", "_").replace("\n", "_");
        String header = "--" + boundary + "\r\n"
            + "Content-Disposition: form-data; name=\"file\"; filename=\"" + safeFileName + "\"\r\n"
            + "Content-Type: " + contentType + "\r\n\r\n";
        String footer = "\r\n--" + boundary + "--\r\n";
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                header.length() + bytes.length + footer.length());
            out.write(header.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
            out.write(footer.getBytes(StandardCharsets.UTF_8));
            return new MultipartPayload(
                "multipart/form-data; boundary=" + boundary, out.toByteArray());
        } catch (IOException error) {
            throw new IllegalStateException("内存写入失败", error);
        }
    }

    record MultipartPayload(String contentTypeHeader, byte[] body) {
    }

    static final class HttpFailure extends RuntimeException {
        private final int status;
        private final String body;

        HttpFailure(int status, String body) {
            super("HTTP " + status);
            this.status = status;
            this.body = body;
        }

        int status() {
            return status;
        }

        String body() {
            return body;
        }
    }
}
