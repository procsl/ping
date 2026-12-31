package cn.procsl.ping.boot.web.cipher.link;

import cn.procsl.ping.boot.web.cipher.CipherException;
import cn.procsl.ping.boot.web.cipher.SimpleCipherLockupService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("链接加解密服务")
class LinkCipherServiceTest {

    private final LinkCipherService service =
        new LinkCipherService(new SimpleCipherLockupService());

    @Test
    @DisplayName("加解密纯字符串并只输出 base62")
    void encryptAndDecryptText() {
        String encrypted = service.encrypt("/v1/system/users/1", "session-1");

        assertFalse(encrypted.isBlank());
        assertTrue(encrypted.matches("[0-9A-Za-z]+"));
        assertEquals("/v1/system/users/1", service.decrypt(encrypted, "session-1"));
    }

    @Test
    @DisplayName("元数据可以封装进密文并原样取出")
    void encryptAndDecryptMetadata() {
        Map<String, Object> metadata = Map.of(
            "path", "/v1/orders/{orderId}",
            "path_params", Map.of("orderId", "1001"),
            "params", Map.of("tag", List.of("a", "b")));

        String encrypted = service.encryptMetadata(metadata, "session-1");
        Map<String, Object> restored = service.decryptMetadata(encrypted, "session-1");

        assertEquals("/v1/orders/{orderId}", restored.get("path"));
        assertTrue(restored.containsKey("path_params"));
        assertTrue(restored.containsKey("params"));
    }

    @Test
    @DisplayName("非法密文或空 namespace 抛异常")
    void invalidInput() {
        assertThrows(CipherException.class, () -> service.decrypt("not-valid-!!!", "session-1"));
        assertThrows(IllegalArgumentException.class, () -> service.encrypt("/v1/a", " "));
        assertThrows(IllegalArgumentException.class, () -> service.encrypt(" ", "session-1"));
    }
}
