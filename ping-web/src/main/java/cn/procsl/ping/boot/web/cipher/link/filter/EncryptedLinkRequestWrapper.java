package cn.procsl.ping.boot.web.cipher.link.filter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class EncryptedLinkRequestWrapper extends HttpServletRequestWrapper {

    private final String requestUri;
    private final String servletPath;
    private final String queryString;
    private final Map<String, List<String>> parameterMap;

    EncryptedLinkRequestWrapper(HttpServletRequest request, ResolvedLinkRequest resolved) {
        super(request);
        EncryptedLinkFormat.validatePath(resolved.path());
        this.requestUri = request.getContextPath() + resolved.path();
        this.servletPath = resolved.path();
        this.queryString = resolved.queryString();
        this.parameterMap = new LinkedHashMap<>();
        resolved.parameters().forEach((key, values) ->
            this.parameterMap.put(key, values == null ? List.of() : List.copyOf(values)));
    }

    @Override
    public String getRequestURI() {
        return requestUri;
    }

    @Override
    public StringBuffer getRequestURL() {
        StringBuffer url = new StringBuffer();
        url.append(getScheme()).append("://").append(getServerName());
        int port = getServerPort();
        if (port > 0 && port != 80 && port != 443) {
            url.append(':').append(port);
        }
        url.append(requestUri);
        return url;
    }

    @Override
    public String getServletPath() {
        return servletPath;
    }

    @Override
    public String getQueryString() {
        return queryString;
    }

    @Override
    public String getParameter(String name) {
        List<String> values = parameterMap.get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        Map<String, String[]> values = new LinkedHashMap<>();
        parameterMap.forEach((key, items) -> values.put(key, items.toArray(String[]::new)));
        return Collections.unmodifiableMap(values);
    }

    @Override
    public Enumeration<String> getParameterNames() {
        return Collections.enumeration(parameterMap.keySet());
    }

    @Override
    public String[] getParameterValues(String name) {
        List<String> values = parameterMap.get(name);
        return values == null ? null : values.toArray(String[]::new);
    }
}
