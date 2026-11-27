package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.dto.SessionDTO;
import cn.procsl.ping.boot.ai.service.SessionService;
import cn.procsl.ping.boot.jpa.domain.page.FormatPage;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话 REST（Q22：会话 CRUD 走 HTTP，WS 只负责对话收发）
 */
@Validated
@RestController
@RequiredArgsConstructor
@RequestMapping("/v1/ai/sessions")
public class SessionController {

    final SessionService sessionService;

    @GetMapping
    public FormatPage<SessionDTO> list(@RequestParam(defaultValue = "1") int offset,
                                       @RequestParam(defaultValue = "20") int limit) {
        return sessionService.list(offset, Math.min(limit, 100));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SessionDTO create() {
        return sessionService.create();
    }

    @PatchMapping("/{id}")
    public SessionDTO rename(@PathVariable("id") Long id, @RequestBody @NotBlank @Size(max = 100) SessionTitle body) {
        return sessionService.rename(id, body.title());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") Long id) {
        sessionService.delete(id);
    }

    /**
     * 重命名请求体（JSON SNAKE_CASE 由全局策略处理）
     */
    public record SessionTitle(String title) {
    }
}
