package cn.procsl.ping.boot.ai.model;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Okio;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.stereotype.Component;

import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

@Component
public final class SseCompletionGuard implements OpenAiHttpClientBuilderCustomizer {

    private static final int TAIL_CHARS = 128;
    private static final Pattern FINISH_REASON = Pattern.compile(
        "\"finish_reason\"\\s*:\\s*\"([^\"]+)\"");

    @Override
    public void customize(SpringAiOpenAiHttpClient.Builder builder) {
        builder.interceptor(new CompletionInterceptor());
    }

    public static final class CompletionInterceptor implements Interceptor {

        @Override
        public Response intercept(Chain chain) throws IOException {
            Response response = chain.proceed(chain.request());
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null || !isEventStream(body.contentType())) {
                return response;
            }
            ResponseBody guarded = new GuardedResponseBody(body);
            return response.newBuilder().body(guarded).build();
        }

        private static boolean isEventStream(MediaType contentType) {
            return contentType != null
                && "text".equalsIgnoreCase(contentType.type())
                && "event-stream".equalsIgnoreCase(contentType.subtype());
        }
    }

    private static final class GuardedResponseBody extends ResponseBody {

        private final ResponseBody delegate;
        private final BufferedSource source;

        GuardedResponseBody(ResponseBody delegate) {
            this.delegate = delegate;
            this.source = Okio.buffer(new GuardedSource(delegate.source()));
        }

        @Override
        public MediaType contentType() {
            return delegate.contentType();
        }

        @Override
        public long contentLength() {
            return -1;
        }

        @Override
        public BufferedSource source() {
            return source;
        }
    }

    private static final class GuardedSource extends ForwardingSource {

        private String tail = "";
        private boolean sawDone;
        private boolean sawFinishReason;

        GuardedSource(okio.Source delegate) {
            super(delegate);
        }

        @Override
        public long read(Buffer sink, long byteCount) throws IOException {
            long read = super.read(sink, byteCount);
            if (read > 0) {
                Buffer probe = new Buffer();
                sink.copyTo(probe, sink.size() - read, read);
                String sample = tail + probe.readString(StandardCharsets.ISO_8859_1);
                if (sample.contains("[DONE]")) {
                    sawDone = true;
                }
                if (!sawFinishReason) {
                    var matcher = FINISH_REASON.matcher(sample);
                    if (matcher.find() && !matcher.group(1).isBlank()) {
                        sawFinishReason = true;
                    }
                }
                tail = sample.substring(Math.max(0, sample.length() - TAIL_CHARS));
            } else if (read == -1 && !sawDone && !sawFinishReason) {
                throw new EOFException("SSE stream closed without [DONE] or finish_reason");
            }
            return read;
        }
    }
}
