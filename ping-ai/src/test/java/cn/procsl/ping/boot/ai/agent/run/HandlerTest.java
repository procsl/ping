package cn.procsl.ping.boot.ai.agent.run;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class HandlerTest {

    @Test
    void usesRegisteredExecutor() {
        Snapshot snapshot = new Snapshot("1", "s1", Status.RUNNING, null, null);
        AtomicReference<Command> loaded = new AtomicReference<>();

        Handler<String> handler = new Handler<String>(command -> {
            loaded.set(command);
            return snapshot;
        }).on(Action.SYNC, (current, command) -> "sync");

        Command command = Command.sync("s1");
        String result = handler.handle(command);

        assertEquals("sync", result);
        assertEquals(command, loaded.get());
    }

    @Test
    void invalidActionUsesConflictExecutor() {
        Snapshot snapshot = new Snapshot("1", "s1", Status.RUNNING, null, null);

        Handler<String> handler = new Handler<String>(command -> snapshot)
            .on(Action.SEND_MESSAGE, (current, command) -> "send")
            .onConflict((current, command) -> "conflict");

        String result = handler.handle(Command.sendMessage("s1", "hi", null, null));

        assertEquals("conflict", result);
    }

    @Test
    void expectedStateMismatchUsesConflictExecutor() {
        Snapshot snapshot = new Snapshot("1", "s1", Status.RUNNING, null, null);

        Handler<String> handler = new Handler<String>(command -> snapshot)
            .on(Action.SEND_MESSAGE, (current, command) -> "send")
            .onConflict((current, command) -> "conflict");

        String result = handler.handle(
            Command.sendMessage("s1", "hi", "1", Status.WAITING_TOOL_APPROVAL));

        assertEquals("conflict", result);
    }

    @Test
    void missingExecutorThrows() {
        Handler<String> handler = new Handler<String>(command -> Snapshot.idle("s1"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> handler.handle(Command.sync("s1")));

        assertTrue(error.getMessage().contains("未绑定执行器"));
    }

    @Test
    void customConflictExecutorIsUsed() {
        Handler<String> handler = new Handler<String>(command -> Snapshot.idle("s1"))
            .onConflict((current, command) -> "custom");

        String result = handler.handle(Command.submitDecision(
            "s1", "a1", "t1", null, null, null));

        assertEquals("custom", result);
    }
}
