package cn.procsl.ping.boot.web.cipher.link.filter;

import cn.procsl.ping.boot.web.cipher.CipherException;
import cn.procsl.ping.boot.web.cipher.link.LinkCipherService;
import jakarta.annotation.Nonnull;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
public final class LinkCipherFilter extends OncePerRequestFilter {

    private final LinkCipherService linkCipherService;
    private final LinkParamOverrideStrategyProvider strategyProvider;

    public LinkCipherFilter(LinkCipherService linkCipherService,
                            LinkParamOverrideStrategyProvider strategyProvider) {
        this.linkCipherService = linkCipherService;
        this.strategyProvider = strategyProvider;
    }

    @Override
    protected void doFilterInternal(@Nonnull HttpServletRequest request,
                                    @Nonnull HttpServletResponse response,
                                    @Nonnull FilterChain filterChain) throws ServletException, IOException {
        EncryptedLinkFormat.ParsedToken parsed;
        try {
            parsed = EncryptedLinkFormat.parse(pathWithinApplication(request));
        } catch (IllegalArgumentException ex) {
            sendBadRequest(response, ex.getMessage());
            return;
        }
        if (parsed == null) {
            filterChain.doFilter(request, response);
            return;
        }
        try {
            String namespace = request.getSession(true).getId();
            LinkMetadata metadata = LinkMetadata.from(
                linkCipherService.decryptMetadata(parsed.token(), namespace));
            Map<String, List<String>> requestParams = parseQuery(request.getQueryString());
            LinkParamOverrideStrategy strategy = strategyProvider.get(request);
            if (strategy == null) {
                throw new IllegalStateException("未配置加密链接参数覆盖策略");
            }
            LinkResolutionContext context = new LinkResolutionContext(
                metadata.path(), metadata.pathParams(), metadata.params(),
                requestParams, parsed.suffix(), request);
            ResolvedLinkRequest resolved = strategy.resolve(context);
            filterChain.doFilter(new EncryptedLinkRequestWrapper(request, resolved), response);
        } catch (CipherException | IllegalArgumentException | LinkParamConflictException ex) {
            log.debug("[CIPHER] 加密链接解析失败: {}", ex.getMessage());
            sendBadRequest(response, ex.getMessage() == null ? "加密链接无效" : ex.getMessage());
        }
    }

    private static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    private static Map<String, List<String>> parseQuery(String queryString) {
        if (queryString == null || queryString.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String pair : queryString.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            result.computeIfAbsent(
                    URLDecoder.decode(key, StandardCharsets.UTF_8), ignored -> new ArrayList<>())
                .add(URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return result;
    }

    private static void sendBadRequest(HttpServletResponse response, String message) throws IOException {
        response.sendError(HttpServletResponse.SC_BAD_REQUEST,
            message == null || message.isBlank() ? "加密链接无效" : message);
    }
}
