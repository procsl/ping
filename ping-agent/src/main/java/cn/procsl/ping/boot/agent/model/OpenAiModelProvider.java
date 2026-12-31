package cn.procsl.ping.boot.agent.model;

import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import org.jspecify.annotations.NonNull;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiConnectionDetails;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

@Component
public class OpenAiModelProvider implements AgentModelProvider {

    private final OpenAiConnectionDetails connectionDetails;
    private final OpenAiChatProperties chatProperties;
    private volatile OpenAiChatModel chatModel;

    @Autowired
    public OpenAiModelProvider(OpenAiConnectionDetails connectionDetails, OpenAiChatProperties chatProperties) {
        this.connectionDetails = connectionDetails;
        this.chatProperties = chatProperties;
    }

    @Override
    public String id() {
        return "openai";
    }

    @Override
    public ChatModel chatModel() {
        OpenAiChatModel current = this.chatModel;
        if (current == null) {
            synchronized (this) {
                current = this.chatModel;
                if (current == null) {
                    current = OpenAiChatModel.builder()
                        .options((OpenAiChatOptions) this.options(ModelSelection.empty()))
                        .httpClientBuilderCustomizers(List.of(new OpenAiStreamCancelCustomizer()))
                        .build();
                    this.chatModel = current;
                }
            }
        }
        return current;
    }

    @Override
    public ChatOptions options(ModelSelection selection) {
        OpenAiChatOptions.Builder builder = this.chatProperties.toOptions().mutate();
        if (StringUtils.hasText(this.connectionDetails.getBaseUrl())) {
            builder.baseUrl(this.connectionDetails.getBaseUrl());
        }
        if (this.connectionDetails.getApiKey() != null) {
            builder.apiKey(this.connectionDetails.getApiKey());
        }
        if (StringUtils.hasText(selection.model())) {
            builder.model(selection.model());
        }
        if (StringUtils.hasText(selection.reasoningEffort())) {
            builder.reasoningEffort(selection.reasoningEffort());
        }
        return builder.build();
    }

    static final class OpenAiStreamCancelCustomizer implements OpenAiHttpClientBuilderCustomizer {

        @Override
        public void customize(SpringAiOpenAiHttpClient.Builder builder) {
            builder.interceptor(chain -> {
                Response response = chain.proceed(chain.request());
                ResponseBody body = response.body();
                MediaType contentType = body != null ? body.contentType() : null;
                if (body == null || contentType == null || !"event-stream".equals(contentType.subtype())) {
                    return response;
                }
                okhttp3.Call call = chain.call();
                ResponseBody wrapped = new ResponseBody() {
                    @Override
                    public MediaType contentType() {
                        return contentType;
                    }

                    @Override
                    public long contentLength() {
                        return body.contentLength();
                    }

                    @Override
                    public @NonNull BufferedSource source() {
                        return body.source();
                    }

                    @Override
                    public void close() {
                        call.cancel();
                    }
                };
                return response.newBuilder().body(wrapped).build();
            });
        }
    }
}
