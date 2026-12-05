package cn.procsl.ping.boot.ai.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionService;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("Spring AI Session 内存仓储")
class SessionMemoryTest {

    @Test
    @DisplayName("appendMessage 后 getActiveMessages 能按顺序还原")
    void storesAndReadsMessages() {
        SessionService sessionService = DefaultSessionService.builder()
            .sessionRepository(InMemorySessionRepository.builder().build())
            .defaultTimeToLive(Duration.ofDays(1))
            .build();

        Session session = sessionService.create(CreateSessionRequest.builder()
            .id("s1")
            .build());

        sessionService.appendMessage(session.id(), new UserMessage("hello"));
        sessionService.appendMessage(session.id(), new AssistantMessage("hi"));

        var messages = sessionService.getActiveMessages(session.id());
        assertEquals(2, messages.size());
        assertEquals("hello", messages.get(0).getText());
        assertEquals("hi", messages.get(1).getText());
    }
}
