package cn.procsl.ping.boot.web.cipher.filter;

import cn.procsl.ping.boot.common.utils.Base62;
import cn.procsl.ping.boot.web.cipher.CipherLockupService;
import cn.procsl.ping.boot.web.cipher.SimpleCipherLockupService;
import jakarta.servlet.ServletRequestEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;

import javax.crypto.Cipher;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("请求体/响应体透明加解密")
class CipherFilterTest {

    private static final Base62 BASE62 = Base62.createInstance();

    private final SimpleCipherLockupService lockupService = new SimpleCipherLockupService();
    private final CipherFilter filter = new CipherFilter(lockupService);

    @ParameterizedTest
    @EnumSource(value = CipherEncodeType.class, names = {"b64", "b62", "ebin", "eb64", "eb62"})
    @DisplayName("JSON 请求体解密并加密响应体")
    void encryptAndDecryptJsonBody(CipherEncodeType encodeType) throws Exception {
        String requestJson = "{\"name\":\"测试\"}";
        String responseJson = "{\"ok\":true}";
        MockHttpServletRequest request = encryptedRequest(
            encodeType, "application%2Fjson", requestJson);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> received = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            received.set(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            res.setContentType("application/json");
            res.getOutputStream().write(responseJson.getBytes(StandardCharsets.UTF_8));
        });
        finish(request);

        assertEquals(requestJson, received.get());
        assertTrue(response.getContentType().startsWith("application/vnd.enc"));
        assertTrue(response.getContentType().contains("encoder=" + encodeType));
        assertEquals(responseJson,
            decrypt(encodeType, response.getContentAsByteArray()));
    }

    @Test
    @DisplayName("XML 请求体同样支持透明加解密")
    void encryptAndDecryptXmlBody() throws Exception {
        String requestXml = "<user><name>测试</name></user>";
        String responseXml = "<result>ok</result>";
        MockHttpServletRequest request = encryptedRequest(
            CipherEncodeType.b64, "application%2Fxml", requestXml);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> received = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            received.set(new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            res.setContentType("application/xml");
            res.getOutputStream().write(responseXml.getBytes(StandardCharsets.UTF_8));
        });
        finish(request);

        assertEquals(requestXml, received.get());
        assertTrue(response.getContentType().contains("encoder=b64"));
        assertEquals(responseXml, decrypt(CipherEncodeType.b64, response.getContentAsByteArray()));
    }

    @Test
    @DisplayName("非 JSON/XML 内容直接透传，不解密也不加密")
    void nonJsonOrXmlPassesThrough() throws Exception {
        byte[] original = "not-json".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setMethod("POST");
        request.setContentType("application/vnd.enc;encoder=b64;origin=multipart%2Fform-data");
        request.setContent(original);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<byte[]> received = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            received.set(req.getInputStream().readAllBytes());
            res.setContentType("application/octet-stream");
            res.getOutputStream().write(original);
        });
        finish(request);

        assertEquals(new String(original), new String(received.get()));
        assertEquals("application/octet-stream", response.getContentType());
        assertEquals(new String(original), new String(response.getContentAsByteArray()));
    }

    private MockHttpServletRequest encryptedRequest(CipherEncodeType encodeType,
                                                    String origin, String body) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setMethod("POST");
        request.setContentType("application/vnd.enc;encoder=" + encodeType + ";origin=" + origin);
        request.setContent(encrypt(encodeType, body));
        return request;
    }

    private void finish(MockHttpServletRequest request) {
        filter.requestDestroyed(new ServletRequestEvent(new MockServletContext(), request));
    }

    private byte[] encrypt(CipherEncodeType encodeType, String body) throws Exception {
        byte[] plain = body.getBytes(StandardCharsets.UTF_8);
        return switch (encodeType) {
            case b64 -> Base64.getEncoder().encode(plain);
            case b62 -> BASE62.encode(plain);
            case ebin -> cipher(Cipher.ENCRYPT_MODE).doFinal(plain);
            case eb64 -> Base64.getEncoder().encode(cipher(Cipher.ENCRYPT_MODE).doFinal(plain));
            case eb62 -> BASE62.encode(cipher(Cipher.ENCRYPT_MODE).doFinal(plain));
            case org -> plain;
        };
    }

    private String decrypt(CipherEncodeType encodeType, byte[] body) throws Exception {
        byte[] plain = switch (encodeType) {
            case b64 -> Base64.getDecoder().decode(body);
            case b62 -> BASE62.decode(body);
            case ebin -> cipher(Cipher.DECRYPT_MODE).doFinal(body);
            case eb64 -> cipher(Cipher.DECRYPT_MODE).doFinal(Base64.getDecoder().decode(body));
            case eb62 -> cipher(Cipher.DECRYPT_MODE).doFinal(BASE62.decode(body));
            case org -> body;
        };
        return new String(plain, StandardCharsets.UTF_8);
    }

    private Cipher cipher(int mode) {
        return mode == Cipher.ENCRYPT_MODE
            ? lockupService.lockupEncryptCipher(CipherLockupService.CipherScope.request)
            : lockupService.lockupDecryptCipher(CipherLockupService.CipherScope.request);
    }
}
