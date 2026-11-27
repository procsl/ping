package cn.procsl.ping.boot.ai.dto;

import cn.procsl.ping.boot.ai.domain.AiSession;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.LocalDateTime;

/**
 * 会话响应（JSON SNAKE_CASE 由全局命名策略处理）
 */
@Getter
@AllArgsConstructor
public class SessionDTO {

    Long id;
    String title;
    LocalDateTime createDate;

    public static SessionDTO from(AiSession session) {
        return new SessionDTO(session.getId(), session.getTitle(), session.getCreateDate());
    }
}
