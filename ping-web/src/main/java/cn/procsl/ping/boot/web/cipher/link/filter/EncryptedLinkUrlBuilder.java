package cn.procsl.ping.boot.web.cipher.link.filter;

import cn.procsl.ping.boot.web.cipher.link.LinkCipherService;

import java.util.Map;

public final class EncryptedLinkUrlBuilder {

    private final LinkCipherService linkCipherService;

    public EncryptedLinkUrlBuilder(LinkCipherService linkCipherService) {
        this.linkCipherService = linkCipherService;
    }

    public String build(LinkMetadata metadata, String namespace) {
        return build(metadata, namespace, null);
    }

    public String build(LinkMetadata metadata, String namespace, String suffix) {
        if (metadata == null) {
            throw new IllegalArgumentException("链接元数据不能为空");
        }
        validateSuffix(suffix);
        return assemble(linkCipherService.encryptMetadata(metadata.toMap(), namespace), suffix);
    }

    public String build(Map<String, Object> metadata, String namespace, String suffix) {
        if (metadata == null) {
            throw new IllegalArgumentException("链接元数据不能为空");
        }
        validateSuffix(suffix);
        return assemble(linkCipherService.encryptMetadata(metadata, namespace), suffix);
    }

    private static String assemble(String token, String suffix) {
        return EncryptedLinkFormat.PREFIX + token + (suffix == null ? "" : suffix);
    }

    private static void validateSuffix(String suffix) {
        if (suffix == null || suffix.isEmpty()) {
            return;
        }
        if (EncryptedLinkFormat.isBase62(suffix.charAt(0))) {
            throw new IllegalArgumentException("链接后缀不能以 base62 字符开头");
        }
        if (suffix.indexOf('\r') >= 0 || suffix.indexOf('\n') >= 0 || suffix.indexOf('?') >= 0) {
            throw new IllegalArgumentException("链接后缀非法");
        }
    }
}
