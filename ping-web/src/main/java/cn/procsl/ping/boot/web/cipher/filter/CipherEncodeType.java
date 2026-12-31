package cn.procsl.ping.boot.web.cipher.filter;

import cn.procsl.ping.boot.web.cipher.CipherException;
import jakarta.annotation.Nonnull;
import org.springframework.http.MediaType;
import org.springframework.util.MimeType;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;

public enum CipherEncodeType {

    /**
     * base64编码,未加密
     */
    b64,
    /**
     * 加密未编码
     */
    ebin,
    /**
     * base62编码未加密
     */
    b62,
    /**
     * base64编码且加密
     */
    eb64,
    /**
     * base62编码且加密
     */
    eb62,
    /**
     * 未加密且未编码
     */
    org;


    final public static String HTTP_CONTENT_TYPE_ENUM = "content-type";
    final public static String ENCRYPT_MIME_TYPE_VALUE = "application/vnd.enc";
    final public static MimeType ENCRYPT_MIME_TYPE = MimeType.valueOf(ENCRYPT_MIME_TYPE_VALUE);

    final public static String DEFAULT_CONTENT_TYPE = MediaType.APPLICATION_JSON_VALUE;

    final public static String ORIGIN_TYPE_NAME_ENUM = "origin";
    final public static String ENCODER_TYPE_NAME_ENUM = "encoder";

    public static MimeType createEncryptionContentType(String type, CipherEncodeType encodeType) {
        String origin = URLEncoder.encode(type, StandardCharsets.UTF_8);
        HashMap<String, String> parameters = new HashMap<>(2);
        parameters.put(ORIGIN_TYPE_NAME_ENUM, origin);
        parameters.put(ENCODER_TYPE_NAME_ENUM, encodeType.toString());
        return new MimeType(ENCRYPT_MIME_TYPE, parameters);
    }

    public static String parseOriginContentType(@Nonnull MimeType mimeType) {

        String parameter = mimeType.getParameter(ORIGIN_TYPE_NAME_ENUM);
        if (parameter == null || parameter.isEmpty()) {
            return DEFAULT_CONTENT_TYPE;
        }
        // 需要解码一次, 防止特殊字符导致参数解析失败
        return URLDecoder.decode(parameter, StandardCharsets.UTF_8);
    }

    public static boolean isContentType(String name) {
        return HTTP_CONTENT_TYPE_ENUM.equalsIgnoreCase(name);
    }

    public static CipherEncodeType parse(MimeType mimeType) {
        String encode = mimeType.getParameter(ENCODER_TYPE_NAME_ENUM);
        if (encode == null || encode.isBlank()) {
            throw new CipherException("缺少 encoder 参数", null);
        }
        try {
            return valueOf(encode.trim().toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new CipherException("不支持的编码格式: " + encode, ex);
        }
    }

    public static boolean isJsonOrXml(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        try {
            return isJsonOrXml(MimeType.valueOf(contentType));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static boolean isJsonOrXml(MimeType mimeType) {
        String type = mimeType.getType().toLowerCase(Locale.ROOT);
        String subtype = mimeType.getSubtype().toLowerCase(Locale.ROOT);
        if (!"application".equals(type) && !"text".equals(type)) {
            return false;
        }
        return "json".equals(subtype) || subtype.endsWith("+json")
            || "xml".equals(subtype) || subtype.endsWith("+xml");
    }
}
