package cn.procsl.ping.boot.web.cipher.link.filter;

import cn.procsl.ping.boot.web.cipher.SimpleCipherLockupService;
import cn.procsl.ping.boot.web.cipher.link.LinkCipherService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

@DisplayName("加密链接拦截器")
class LinkCipherFilterTest {

    private final LinkCipherService service =
        new LinkCipherService(new SimpleCipherLockupService());
    private final EncryptedLinkUrlBuilder builder = new EncryptedLinkUrlBuilder(service);

    @Test
    @DisplayName("解密元数据，锁定 path 参数并合并前端参数")
    void decryptsMetadataAndLockPathParams() throws Exception {
        LinkMetadata metadata = new LinkMetadata(
            "/v1/orders/{orderId}/items/{itemId}",
            Map.of("orderId", "1001", "itemId", "2002"),
            Map.of("tab", List.of("detail"), "page", List.of("1")));
        MockHttpServletRequest request = requestWithLink(metadata, ".json",
            "orderId=9999&page=2&extra=1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> captured = new AtomicReference<>();

        filter(LinkParamStrategies.pathLocked()).doFilter(request, response,
            (req, res) -> captured.set((HttpServletRequest) req));

        HttpServletRequest wrapped = captured.get();
        assertEquals("/v1/orders/1001/items/2002.json", wrapped.getRequestURI());
        assertEquals(Set.of("tab=detail", "page=2", "extra=1"),
            Set.of(wrapped.getQueryString().split("&")));
        assertEquals("1001", wrapped.getParameter("orderId"));
        assertEquals("2002", wrapped.getParameter("itemId"));
        assertEquals("2", wrapped.getParameter("page"));
        assertEquals("1", wrapped.getParameter("extra"));
        assertNull(wrapped.getParameter("missing"));
    }

    @Test
    @DisplayName("linkPriority 忽略前端同名参数覆盖")
    void linkPriorityIgnoresRequestOverride() throws Exception {
        LinkMetadata metadata = new LinkMetadata(
            "/v1/users/{id}",
            Map.of("id", "aaa"),
            Map.of("page", List.of("1")));
        MockHttpServletRequest request = requestWithLink(metadata, "",
            "id=bbb&page=9&extra=1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> captured = new AtomicReference<>();

        filter(LinkParamStrategies.linkPriority()).doFilter(request, response,
            (req, res) -> captured.set((HttpServletRequest) req));

        HttpServletRequest wrapped = captured.get();
        assertEquals("/v1/users/aaa", wrapped.getRequestURI());
        assertEquals("page=1&extra=1", wrapped.getQueryString());
        assertEquals("aaa", wrapped.getParameter("id"));
        assertEquals("1", wrapped.getParameter("page"));
    }

    @Test
    @DisplayName("自定义策略可锁定指定参数并允许其他参数覆盖")
    void configurableStrategy() throws Exception {
        LinkMetadata metadata = new LinkMetadata(
            "/v1/users/{id}",
            Map.of("id", "aaa"),
            Map.of("tenant", List.of("t1")));
        MockHttpServletRequest request = requestWithLink(metadata, "",
            "id=bbb&tenant=t2&page=3");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> captured = new AtomicReference<>();
        LinkParamOverrideStrategy strategy = LinkParamStrategies.builder()
            .lockPathParam("id")
            .lockQueryParam("tenant")
            .allowRequestOverride("page")
            .build();

        filter(strategy).doFilter(request, response,
            (req, res) -> captured.set((HttpServletRequest) req));

        HttpServletRequest wrapped = captured.get();
        assertEquals("/v1/users/aaa", wrapped.getRequestURI());
        assertEquals("tenant=t1&page=3", wrapped.getQueryString());
        assertEquals("aaa", wrapped.getParameter("id"));
        assertEquals("t1", wrapped.getParameter("tenant"));
        assertEquals("3", wrapped.getParameter("page"));
    }

    @Test
    @DisplayName("冲突拒绝策略返回 400")
    void rejectConflictReturns400() throws Exception {
        LinkMetadata metadata = new LinkMetadata(
            "/v1/users/{id}",
            Map.of("id", "aaa"),
            Map.of("page", List.of("1")));
        MockHttpServletRequest request = requestWithLink(metadata, "", "page=2");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<HttpServletRequest> captured = new AtomicReference<>();

        filter(LinkParamStrategies.rejectConflict()).doFilter(request, response,
            (req, res) -> captured.set((HttpServletRequest) req));

        assertEquals(400, response.getStatus());
        assertNull(captured.get());
    }

    @Test
    @DisplayName("非法加密链接返回 400 且不向下传递")
    void invalidLinkReturns400() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.getSession(true);
        request.setRequestURI("/v1/s/not-valid-!!!");

        AtomicReference<HttpServletRequest> captured = new AtomicReference<>();
        filter(LinkParamStrategies.pathLocked()).doFilter(request, response,
            (req, res) -> captured.set((HttpServletRequest) req));

        assertEquals(400, response.getStatus());
        assertNull(captured.get());
    }

    @Test
    @DisplayName("普通请求直接放行")
    void plainRequestPassesThrough() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.setRequestURI("/v1/orders/1");

        AtomicReference<HttpServletRequest> captured = new AtomicReference<>();
        filter(LinkParamStrategies.pathLocked()).doFilter(request, response,
            (req, res) -> captured.set((HttpServletRequest) req));

        assertSame(request, captured.get());
    }

    private MockHttpServletRequest requestWithLink(LinkMetadata metadata, String suffix,
                                                  String query) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        String sessionId = request.getSession(true).getId();
        String encryptedUrl = builder.build(metadata, sessionId, suffix);
        request.setRequestURI(encryptedUrl);
        request.setQueryString(query);
        return request;
    }

    private LinkCipherFilter filter(LinkParamOverrideStrategy strategy) {
        return new LinkCipherFilter(service, request -> strategy);
    }
}
