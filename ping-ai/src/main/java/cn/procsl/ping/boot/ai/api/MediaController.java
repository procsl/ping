package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.dto.UploadDTO;
import cn.procsl.ping.boot.ai.service.MediaService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 媒体 REST（Q36）：上传返回加密 token，下载解密校验；静态路径保持放行（AGENTS 权限约定）
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/v1/ai/media")
public class MediaController {

    final MediaService mediaService;

    /**
     * 上传，multipart 字段名 file（最终扫描决定 6）
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UploadDTO upload(@RequestParam("file") MultipartFile file) {
        return mediaService.upload(file);
    }

    /**
     * 下载：GET /v1/ai/media/{file}，file 形如 <base62 token>.<suffix>；
     * name 为前端带来的原文件名（Q36.3），用于 Content-Disposition
     */
    @GetMapping("/{file}")
    public void download(@PathVariable("file") String file,
                         @RequestParam(value = "name", required = false) String name,
                         HttpServletResponse response) {
        mediaService.download(file, name, response);
    }
}
