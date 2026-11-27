package cn.procsl.ping.boot.ai.service;

import cn.procsl.ping.boot.ai.domain.AiPrompt;
import cn.procsl.ping.boot.ai.domain.repository.AiPromptRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 提示词（Q7/Q8：一律按 type 取表里默认记录，不做选择）
 */
@Service
@RequiredArgsConstructor
public class PromptService {

    static final String DEFAULT_TYPE = "chat";

    static final String FALLBACK = "你是一个乐于助人的 AI 助手。";

    final AiPromptRepository repository;

    /**
     * 取默认提示词内容；表中无记录时用内置兜底，保证对话可用
     */
    @Transactional(readOnly = true)
    public String defaultPrompt(String type) {
        String key = (type == null || type.isBlank()) ? DEFAULT_TYPE : type;
        return repository.findAll().stream()
            .filter(p -> key.equals(p.getType()))
            .map(AiPrompt::getContent)
            .filter(c -> c != null && !c.isBlank())
            .findFirst()
            .orElse(FALLBACK);
    }

    /**
     * 更新默认提示词（config REST：按 type 定位，不依赖 seed 的固定 id；
     * 表里无记录时新建一条，id 走号段生成避开 seed）
     */
    @Transactional
    public void updateDefaultPrompt(String content) {
        if (content == null || content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "system_prompt 不能为空");
        }
        if (content.length() > 20_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "system_prompt 长度不能超过 20000");
        }
        AiPrompt row = repository.findAll().stream()
            .filter(p -> DEFAULT_TYPE.equals(p.getType()))
            .findFirst()
            .orElseGet(() -> {
                AiPrompt created = new AiPrompt();
                created.setName("默认对话提示词");
                created.setType(DEFAULT_TYPE);
                created.setCreateDate(java.time.LocalDateTime.now());
                return created;
            });
        row.setContent(content);
        repository.save(row);
    }
}
