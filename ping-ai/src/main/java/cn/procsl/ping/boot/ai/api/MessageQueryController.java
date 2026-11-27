package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.dto.MessageDTO;
import cn.procsl.ping.boot.ai.service.MessageQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 历史消息 REST（Q15/Q27：session_id 必填 + 业务 id 游标 + direction + limit，
 * Q59 决定 5：limit 默认 50 上限 200；响应字段名 content 与 FormatPage 一致，
 * 但只带数组不分页——最终扫描决定 4：status 由后端解析 content 返回）。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/v1/ai/messages")
public class MessageQueryController {

    final MessageQueryService messageQueryService;

    @GetMapping
    public HistoryResponse history(@RequestParam("session_id") Long sessionId,
                                   @RequestParam(name = "id", required = false) Long cursorId,
                                   @RequestParam(name = "direction", required = false) String direction,
                                   @RequestParam(name = "limit", required = false) Integer limit) {
        return new HistoryResponse(messageQueryService.history(sessionId, cursorId, direction, limit));
    }

    /**
     * 历史响应信封：只有 content 数组（恒按 order_id 升序）
     */
    public record HistoryResponse(List<MessageDTO> content) {
    }
}
