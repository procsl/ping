package cn.procsl.ping.boot.ai.service;

import cn.procsl.ping.boot.ai.domain.AiSession;
import cn.procsl.ping.boot.ai.domain.repository.AiSessionRepository;
import cn.procsl.ping.boot.ai.dto.SessionDTO;
import cn.procsl.ping.boot.jpa.domain.page.FormatPage;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

/**
 * 会话管理（Q14：完整增删改；Q23/Q24：软删除、无恢复；Q51.1：草稿会话由前端首条消息时创建）
 */
@Service
@RequiredArgsConstructor
public class SessionService {

    static final int TITLE_MAX = 30;

    final AiSessionRepository repository;

    /**
     * 新建空会话（Q51.1：标题由首条消息回填，列表不出现空会话问题——前端草稿态才调用）
     */
    @Transactional
    public SessionDTO create() {
        AiSession session = new AiSession();
        session.setDeleted(false);
        session.setCreateDate(LocalDateTime.now());
        repository.save(session);
        return SessionDTO.from(session);
    }

    /**
     * 重命名（Q14）
     */
    @Transactional
    public SessionDTO rename(Long id, String title) {
        AiSession session = requireAlive(id);
        session.setTitle(truncate(title));
        return SessionDTO.from(session);
    }

    /**
     * 软删除（Q23/Q24：标记即对用户永久消失，消息保留）
     */
    @Transactional
    public void delete(Long id) {
        AiSession session = requireAlive(id);
        session.setDeleted(true);
    }

    /**
     * 会话列表：过滤软删，create_date 倒序，offset/limit one-indexed（AGENTS 约定）
     */
    @Transactional(readOnly = true)
    public FormatPage<SessionDTO> list(int offset, int limit) {
        int oneIndexed = Math.max(offset, 1);
        Specification<AiSession> alive = (root, query, cb) -> cb.isFalse(root.get("deleted"));
        Page<AiSession> page = repository.findAll(alive,
            PageRequest.of(oneIndexed - 1, limit, Sort.by(Sort.Direction.DESC, "createDate")));
        return FormatPage.build(page.map(SessionDTO::from));
    }

    /**
     * 存在且未删除的会话，否则按 Q24 拒绝访问
     */
    public AiSession requireAlive(Long id) {
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        }
        AiSession session = repository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在"));
        if (session.isDeleted()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "会话已删除");
        }
        return session;
    }

    /**
     * 首轮用户消息截断生成标题（Q25：前 30 多字，不调模型）
     */
    @Transactional
    public void backfillTitleIfAbsent(Long sessionId, String userText) {
        AiSession session = repository.findById(sessionId).orElse(null);
        if (session == null || session.getTitle() != null || session.isDeleted()) {
            return;
        }
        session.setTitle(truncate(userText));
    }

    static String truncate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.strip();
        return trimmed.length() <= TITLE_MAX ? trimmed : trimmed.substring(0, TITLE_MAX);
    }
}
