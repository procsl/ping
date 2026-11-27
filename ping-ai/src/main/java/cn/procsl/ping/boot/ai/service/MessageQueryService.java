package cn.procsl.ping.boot.ai.service;

import cn.procsl.ping.boot.ai.domain.AiMessage;
import cn.procsl.ping.boot.ai.domain.repository.AiMessageRepository;
import cn.procsl.ping.boot.ai.dto.MessageDTO;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 历史消息查询（Q15/Q27：session_id 必填、业务 id 游标、direction backward/forward、limit 默认 50 上限 200；
 * 返回恒按 order_id 升序；出站 media url 加密 Q36.1；status 由 content 解析 Q59）
 */
@Service
@RequiredArgsConstructor
public class MessageQueryService {

    static final String DIRECTION_BACKWARD = "backward";

    final AiMessageRepository repository;
    final SessionService sessionService;
    final MediaService mediaService;
    final ObjectMapper objectMapper;
    final cn.procsl.ping.boot.ai.config.PingAiProperties properties;

    @Transactional(readOnly = true)
    public List<MessageDTO> history(Long sessionId, Long cursorId, String direction, Integer limit) {
        sessionService.requireAlive(sessionId);
        boolean backward = direction == null || direction.isBlank() || DIRECTION_BACKWARD.equals(direction);
        int size = limit == null ? properties.getHistoryLimit() : Math.min(Math.max(limit, 1), properties.getHistoryLimitMax());

        List<AiMessage> rows = repository.findAll((root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("sessionId"), sessionId));
            if (cursorId != null) {
                predicates.add(backward
                    ? cb.lessThan(root.get("orderId"), cursorId)
                    : cb.greaterThan(root.get("orderId"), cursorId));
            }
            query.where(predicates.toArray(new Predicate[0]));
            // backward 取最新一批（desc 后反转），forward 取更新一批（asc）
            query.orderBy(backward ? cb.desc(root.get("orderId")) : cb.asc(root.get("orderId")));
            return null;
        }, PageRequest.of(0, size)).getContent();

        if (backward) {
            rows = rows.reversed();
        }
        return rows.stream().map(this::toDTO).toList();
    }

    MessageDTO toDTO(AiMessage row) {
        String content = mediaService.encryptContentUrls(row.getContent());
        return new MessageDTO(row.getOrderId(), row.getMessageType(), extractStatus(content),
            content, row.getCreateDate(), row.getRequestData());
    }

    /**
     * status 存在 content JSON 里（Q38），响应时解析出来与 WS 信封一致（Q59 决定 4）；
     * user / tool 消息不带 status，恒为 complete
     */
    String extractStatus(String content) {
        try {
            JsonNode root = objectMapper.readTree(content);
            String status = root.path("status").asText("");
            return status.isEmpty() ? "complete" : status;
        } catch (JacksonException e) {
            // content 非法 JSON：按 complete 兜底（user/tool 恒 complete）
            return "complete";
        }
    }
}
