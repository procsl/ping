package cn.procsl.ping.boot.ai.agent;

import cn.procsl.ping.boot.ai.core.StateMachine;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("状态机")
class StateMachineTest {

    private static final class Idle implements StateMachine.State {
    }

    private static final class Running implements StateMachine.State {
    }

    private static final class Done implements StateMachine.State {
    }

    private static final class Send implements StateMachine.State {
    }

    private static final class Approve implements StateMachine.State {
    }

    private static final class Cancel implements StateMachine.State {
    }

    private static final class Sync implements StateMachine.State {
    }

    private static final class Renamed implements StateMachine.State {

        @Override
        public String type() {
            return "renamed";
        }
    }

    @Test
    @DisplayName("命中注册项：执行器收到原样的当前状态与输入，并返回其结果")
    void dispatchesToRegisteredExecutor() {
        Idle current = new Idle();
        Send input = new Send();
        AtomicReference<StateMachine.State> seenCurrent = new AtomicReference<>();
        AtomicReference<StateMachine.State> seenInput = new AtomicReference<>();

        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> current)
            .on("Idle", "Send", (cur, in) -> {
                seenCurrent.set(cur);
                seenInput.set(in);
                return "ok";
            });

        assertEquals("ok", machine.handle(input));
        assertSame(current, seenCurrent.get());
        assertSame(input, seenInput.get());
    }

    @Test
    @DisplayName("同一输入在不同当前状态下走不同执行器")
    void fromStateMatters() {
        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> new Idle())
            .on("Idle", "Send", (cur, in) -> "from-idle")
            .on("Running", "Send", (cur, in) -> "from-running");

        assertEquals("from-idle", machine.handle(new Send()));

        StateMachine<String> running = new StateMachine<String>()
            .loader(in -> new Running())
            .on("Idle", "Send", (cur, in) -> "from-idle")
            .on("Running", "Send", (cur, in) -> "from-running");

        assertEquals("from-running", running.handle(new Send()));
    }

    @Test
    @DisplayName("未注册的边走 onConflict")
    void unregisteredEdgeGoesToConflict() {
        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> new Idle())
            .on("Idle", "Send", (cur, in) -> "matched")
            .onConflict((cur, in) -> "conflict");

        assertEquals("conflict", machine.handle(new Approve()));
    }

    @Test
    @DisplayName("自定义 onConflict 收到当前状态与输入")
    void customConflictReceivesBoth() {
        Idle current = new Idle();
        Cancel input = new Cancel();

        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> current)
            .onConflict((cur, in) -> {
                assertSame(current, cur);
                assertSame(input, in);
                return "conflict";
            });

        assertEquals("conflict", machine.handle(input));
    }

    @Test
    @DisplayName("默认 onConflict 抛异常，消息里带状态类型名")
    void defaultConflictThrowsWithStateName() {
        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> new Idle());

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> machine.handle(new Approve()));

        assertTrue(error.getMessage().contains("Idle"));
    }

    @Test
    @DisplayName("重复注册同一 (from, input) 抛异常")
    void duplicateRegistrationRejected() {
        StateMachine<String> machine = new StateMachine<String>()
            .on("Idle", "Send", (cur, in) -> "first");

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> machine.on("Idle", "Send", (cur, in) -> "second"));

        assertTrue(error.getMessage().contains("重复"));
    }

    @Test
    @DisplayName("不同 (from, input) 可以共用同一个输入类型")
    void sameInputDifferentFromAllowed() {
        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> new Done())
            .on("Idle", "Send", (cur, in) -> "idle")
            .on("Done", "Send", (cur, in) -> "done");

        assertEquals("done", machine.handle(new Send()));
    }

    @Test
    @DisplayName("多条边可共享同一个执行器")
    void edgesCanShareExecutor() {
        StateMachine.Executor<String> shared = (cur, in) -> cur.type();

        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> new Idle())
            .on("Idle", "Sync", shared)
            .on("Running", "Sync", shared);

        assertEquals("Idle", machine.handle(new Sync()));
    }

    @Test
    @DisplayName("loader / on / onConflict 传 null 都抛异常")
    void nullRegistrationsRejected() {
        StateMachine<String> machine = new StateMachine<>();

        assertThrows(NullPointerException.class, () -> machine.loader(null));
        assertThrows(NullPointerException.class, () -> machine.onConflict(null));
        assertThrows(NullPointerException.class,
            () -> machine.on(null, "Send", (cur, in) -> "x"));
        assertThrows(NullPointerException.class,
            () -> machine.on("Idle", null, (cur, in) -> "x"));
        assertThrows(NullPointerException.class,
            () -> machine.on("Idle", "Send", null));
    }

    @Test
    @DisplayName("未注册 loader 时 handle 抛明确异常")
    void missingLoaderRejected() {
        StateMachine<String> machine = new StateMachine<String>()
            .on("Idle", "Send", (cur, in) -> "ok");

        IllegalStateException error = assertThrows(IllegalStateException.class,
            () -> machine.handle(new Send()));

        assertTrue(error.getMessage().contains("loader"));
    }

    @Test
    @DisplayName("input 为 null 时 handle 抛异常")
    void nullInputRejected() {
        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> new Idle());

        assertThrows(NullPointerException.class, () -> machine.handle(null));
    }

    @Test
    @DisplayName("loader 返回 null 时 handle 抛异常")
    void nullCurrentRejected() {
        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> null);

        assertThrows(NullPointerException.class, () -> machine.handle(new Send()));
    }

    @Test
    @DisplayName("每次 handle 只加载一次，且不替换当前状态实例")
    void loadsOnceAndDoesNotReplaceCurrent() {
        Idle current = new Idle();
        AtomicInteger loads = new AtomicInteger();

        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> {
                loads.incrementAndGet();
                return current;
            })
            .on("Idle", "Send", (cur, in) -> {
                assertSame(current, cur);
                return "ok";
            });

        assertEquals("ok", machine.handle(new Send()));
        assertEquals(1, loads.get());
    }

    @Test
    @DisplayName("State.type() 默认返回实现类短名")
    void stateTypeDefaultsToSimpleClassName() {
        assertEquals("Idle", new Idle().type());
        assertEquals("Running", new Running().type());
        assertEquals("Send", new Send().type());
    }

    @Test
    @DisplayName("State.type() 可覆写")
    void stateTypeCanBeOverridden() {
        assertEquals("renamed", new Renamed().type());
    }

    @Test
    @DisplayName("按状态和输入的字符串标识分派")
    void dispatchesByStringTypes() {
        StateMachine<String> machine = new StateMachine<String>()
            .loader(input -> new Renamed())
            .on("renamed", "Send", (current, input) -> "matched");

        assertEquals("matched", machine.handle(new Send()));
    }

    @Test
    @DisplayName("未命中时执行器不会被调用")
    void executorNotInvokedOnConflict() {
        AtomicInteger invoked = new AtomicInteger();

        StateMachine<String> machine = new StateMachine<String>()
            .loader(in -> new Idle())
            .on("Idle", "Send", (cur, in) -> {
                invoked.incrementAndGet();
                return "matched";
            })
            .onConflict((cur, in) -> "conflict");

        assertEquals("conflict", machine.handle(new Cancel()));
        assertEquals(0, invoked.get());
    }
}
