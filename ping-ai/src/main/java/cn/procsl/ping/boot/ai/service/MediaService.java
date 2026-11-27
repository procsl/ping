package cn.procsl.ping.boot.ai.service;

import cn.procsl.ping.boot.ai.config.PingAiProperties;
import cn.procsl.ping.boot.ai.dto.UploadDTO;
import cn.procsl.ping.boot.common.utils.Base62;
import cn.procsl.ping.boot.web.cipher.CipherLockupService;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Cipher;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 媒体存储与路径加密（Q31/Q36）：
 * 字节存 ~/.lwl/files，库存真实路径，响应时加密成 base62 token（带原始后缀），
 * 加密绑定 cookie session id（CipherScope.session，密钥暂时写死，Q36.2）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaService {

    /**
     * payload 尾部固定 scope 标记，防与其他 token（如 @SecurityId）混淆
     */
    static final String SCOPE = "media";

    static final byte[] SCOPE_BYTES = SCOPE.getBytes(StandardCharsets.UTF_8);

    static final Map<String, String> ALLOWED_PREFIX = Map.of("image", "image", "audio", "audio");

    final PingAiProperties properties;
    final CipherLockupService cipherLockupService;
    final ObjectMapper objectMapper;

    /**
     * 上传：类型限 image/* 与 audio/*，大小上限可配（实现约定 8）
     */
    public UploadDTO upload(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件为空");
        }
        String contentType = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        String prefix = contentType.split("/")[0];
        if (!ALLOWED_PREFIX.containsKey(prefix)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持图片与音频");
        }
        if (file.getSize() > properties.getMediaMaxFileSize().toBytes()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件超过大小限制");
        }

        String originalName = sanitize(file.getOriginalFilename());
        String suffix = suffixOf(originalName);
        if (suffix == null || suffix.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件缺少后缀");
        }

        String storedName = UUID.randomUUID().toString().replace("-", "") + "." + suffix;
        Path target = mediaDir().resolve(storedName);
        try {
            Files.createDirectories(mediaDir());
            file.transferTo(target);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "文件保存失败");
        }

        // encryptPath 出站已带原始后缀（token.png），此处不再重复拼接
        String token = encryptPath(target.toAbsolutePath().toString());
        return new UploadDTO(token, contentType, originalName);
    }

    /**
     * 下载：解密校验后回文件字节，Content-Disposition 带原文件名（Q36.3）
     */
    public void download(String fileParam, String name, HttpServletResponse response) {
        Path path = resolve(fileParam);
        String downloadName = (name == null || name.isBlank()) ? path.getFileName().toString() : sanitize(name);
        try {
            response.setContentType(Files.probeContentType(path));
            response.setHeader("Content-Disposition", "attachment; filename=\"" + downloadName + "\"");
            try (OutputStream out = response.getOutputStream()) {
                Files.copy(path, out);
            }
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        }
    }

    /**
     * token → 真实路径（入站解密，Q36.1）；校验文件在媒体目录内
     */
    public Path resolve(String fileParam) {
        int dot = fileParam.lastIndexOf('.');
        String token = dot > 0 ? fileParam.substring(0, dot) : fileParam;
        String realPath = decryptPath(token);
        Path path = Paths.get(realPath).toAbsolutePath().normalize();
        if (!path.startsWith(mediaDir().normalize())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "无效的媒体引用");
        }
        if (!Files.exists(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在");
        }
        return path;
    }

    /**
     * 出站加密（历史消息接口、WS message 事件，Q36.1）
     */
    public String encryptPath(String realPath) {
        Path path = Paths.get(realPath);
        String suffix = suffixOf(path.getFileName().toString());
        byte[] payload = new byte[path.toString().getBytes(StandardCharsets.UTF_8).length + SCOPE_BYTES.length];
        byte[] pathBytes = path.toString().getBytes(StandardCharsets.UTF_8);
        System.arraycopy(pathBytes, 0, payload, 0, pathBytes.length);
        System.arraycopy(SCOPE_BYTES, 0, payload, pathBytes.length, SCOPE_BYTES.length);
        try {
            Cipher cipher = cipherLockupService.lockupEncryptCipher(CipherLockupService.CipherScope.session);
            byte[] encrypted = cipher.doFinal(payload);
            String token = Base62.createInstance().encodeToString(encrypted);
            return suffix == null || suffix.isEmpty() ? token : token + "." + suffix;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "媒体引用加密失败");
        }
    }

    /**
     * token（可带后缀）→ 真实路径（chat 入站，Q36.1）
     */
    public String decryptPath(String tokenWithSuffix) {
        int dot = tokenWithSuffix.lastIndexOf('.');
        String token = dot > 0 ? tokenWithSuffix.substring(0, dot) : tokenWithSuffix;
        try {
            Cipher cipher = cipherLockupService.lockupDecryptCipher(CipherLockupService.CipherScope.session);
            byte[] decrypted = cipher.doFinal(Base62.createInstance().decode(token.getBytes(StandardCharsets.UTF_8)));
            if (decrypted.length <= SCOPE_BYTES.length) {
                throw new IllegalArgumentException("token 过短");
            }
            byte[] scope = new byte[SCOPE_BYTES.length];
            System.arraycopy(decrypted, decrypted.length - SCOPE_BYTES.length, scope, 0, SCOPE_BYTES.length);
            if (!java.util.Arrays.equals(scope, SCOPE_BYTES)) {
                throw new IllegalArgumentException("scope 不匹配");
            }
            byte[] pathBytes = new byte[decrypted.length - SCOPE_BYTES.length];
            System.arraycopy(decrypted, 0, pathBytes, 0, pathBytes.length);
            return new String(pathBytes, StandardCharsets.UTF_8);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效的媒体引用");
        }
    }

    /**
     * chat 帧 media 数组（线上格式）→ OpenAI content parts（入库格式，带真实路径）
     */
    public ArrayNode toStorageParts(ArrayNode media) {
        ArrayNode parts = objectMapper.createArrayNode();
        for (JsonNode item : media) {
            String type = item.path("type").asText("");
            String url = item.path("url").asText("");
            String name = item.path("name").asText("");
            String realPath = decryptPath(url);
            ObjectNode part = parts.addObject();
            if ("audio".equals(type)) {
                part.put("type", "audio_url");
                part.putObject("audio_url").put("url", realPath);
            } else {
                part.put("type", "image_url");
                part.putObject("image_url").put("url", realPath);
            }
            if (!name.isEmpty()) {
                part.put("name", name);
            }
        }
        return parts;
    }

    /**
     * 出站 content：媒体 parts 的真实路径 → 加密 token（历史接口与 WS message 共用）
     */
    public String encryptContentUrls(String content) {
        if (content == null || content.isEmpty()) {
            return content;
        }
        try {
            JsonNode root = objectMapper.readTree(content);
            JsonNode contentNode = root.get("content");
            if (contentNode == null || !contentNode.isArray()) {
                return content;
            }
            boolean changed = false;
            for (JsonNode part : contentNode) {
                String type = part.path("type").asText("");
                if (!"image_url".equals(type) && !"audio_url".equals(type)) {
                    continue;
                }
                String key = "image_url".equals(type) ? "image_url" : "audio_url";
                JsonNode holder = part.get(key);
                if (holder == null || !holder.has("url")) {
                    continue;
                }
                ((ObjectNode) holder).put("url", encryptPath(holder.get("url").asText()));
                changed = true;
            }
            return changed ? objectMapper.writeValueAsString(root) : content;
        } catch (JacksonException e) {
            // Jackson 3 序列化异常为非受检；解析失败按原文返回（不含媒体加密则由调用方兜底）
            log.warn("content 媒体字段加密失败", e);
            return content;
        }
    }

    Path mediaDir() {
        return Paths.get(properties.getMediaDir()).toAbsolutePath().normalize();
    }

    static String suffixOf(String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 原文件名消毒：去路径分隔符与引号，防止 Content-Disposition 注入
     */
    static String sanitize(String name) {
        if (name == null) {
            return "file";
        }
        String base = name.replace("\\", "/");
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        base = base.replace("\"", "").replace("\r", "").replace("\n", "").strip();
        return base.isEmpty() ? "file" : base;
    }
}
