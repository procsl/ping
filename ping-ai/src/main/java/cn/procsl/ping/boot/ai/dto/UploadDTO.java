package cn.procsl.ping.boot.ai.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 上传响应：加密 token（带原始后缀）+ mime_type + name（Q36.3）
 */
@Getter
@AllArgsConstructor
public class UploadDTO {

    String url;
    String mimeType;
    String name;
}
