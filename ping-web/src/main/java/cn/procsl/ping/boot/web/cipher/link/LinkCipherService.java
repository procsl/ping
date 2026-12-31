package cn.procsl.ping.boot.web.cipher.link;

import cn.procsl.ping.boot.common.utils.Base62;
import cn.procsl.ping.boot.web.cipher.CipherException;
import cn.procsl.ping.boot.web.cipher.CipherLockupService;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Cipher;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public final class LinkCipherService {

    private static final Base62 BASE62 = Base62.createInstance();

    private final CipherLockupService cipherLockupService;
    private final JsonMapper jsonMapper;

    public LinkCipherService(CipherLockupService cipherLockupService) {
        this(cipherLockupService, JsonMapper.builder().build());
    }

    public LinkCipherService(CipherLockupService cipherLockupService, JsonMapper jsonMapper) {
        this.cipherLockupService = cipherLockupService;
        this.jsonMapper = jsonMapper;
    }

    public String encrypt(String plaintext, String namespace) {
        requireText(plaintext, "待加密内容不能为空");
        requireNamespace(namespace);
        try {
            Cipher cipher = cipherLockupService.lockupEncryptCipher(namespace);
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return BASE62.encodeToString(encrypted);
        } catch (CipherException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new CipherException("加密失败", ex);
        }
    }

    public String decrypt(String encrypted, String namespace) {
        requireText(encrypted, "密文不能为空");
        requireNamespace(namespace);
        try {
            byte[] bytes = BASE62.decode(encrypted.getBytes(StandardCharsets.UTF_8));
            Cipher cipher = cipherLockupService.lockupDecryptCipher(namespace);
            return new String(cipher.doFinal(bytes), StandardCharsets.UTF_8);
        } catch (CipherException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new CipherException("解密失败", ex);
        }
    }

    public String encryptMetadata(Map<String, Object> metadata, String namespace) {
        if (metadata == null) {
            throw new IllegalArgumentException("元数据不能为空");
        }
        try {
            return encrypt(jsonMapper.writeValueAsString(metadata), namespace);
        } catch (CipherException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new CipherException("元数据序列化失败", ex);
        }
    }

    public Map<String, Object> decryptMetadata(String encrypted, String namespace) {
        String json = decrypt(encrypted, namespace);
        try {
            return jsonMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception ex) {
            throw new CipherException("元数据反序列化失败", ex);
        }
    }

    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requireNamespace(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace 不能为空");
        }
    }
}
