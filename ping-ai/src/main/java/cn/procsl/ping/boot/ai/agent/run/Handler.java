package cn.procsl.ping.boot.ai.agent.run;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * 单入口：加载状态 -> 状态机校验 -> 取执行器 -> 执行。
 *
 * <p>不实现业务逻辑；加载器和各动作执行器由外部注册。</p>
 */
public class Handler<R> {

    /** 状态加载回调。 */
    @FunctionalInterface
    public interface Loader {
        Snapshot load(Command command);
    }

    /** 动作执行器。 */
    @FunctionalInterface
    public interface Executor<R> {
        R execute(Snapshot current, Command command);
    }

    private final Loader loader;
    private final StateMachine stateMachine;
    private final Map<Action, Executor<R>> executors = new EnumMap<>(Action.class);
    private Executor<R> conflictExecutor;

    public Handler(Loader loader) {
        this(new StateMachine(), loader);
    }

    public Handler(StateMachine stateMachine, Loader loader) {
        this.stateMachine = Objects.requireNonNull(stateMachine, "stateMachine 不能为空");
        this.loader = Objects.requireNonNull(loader, "loader 不能为空");
        this.conflictExecutor = (current, command) -> {
            throw new IllegalStateException("状态冲突，当前状态: " + statusOf(current));
        };
    }

    /** 注册动作执行器。 */
    public Handler<R> on(Action action, Executor<R> executor) {
        Objects.requireNonNull(action, "action 不能为空");
        Objects.requireNonNull(executor, "executor 不能为空");
        executors.put(action, executor);
        return this;
    }

    /** 注册校验失败时的执行器。 */
    public Handler<R> onConflict(Executor<R> executor) {
        this.conflictExecutor = Objects.requireNonNull(executor, "executor 不能为空");
        return this;
    }

    /** 唯一对外入口。 */
    public R handle(Command command) {
        Objects.requireNonNull(command, "command 不能为空");
        Objects.requireNonNull(command.action(), "action 不能为空");

        Snapshot current = loader.load(command);
        if (!matchesExpected(current, command)) {
            return conflictExecutor.execute(current, command);
        }
        return resolve(current, command.action()).execute(current, command);
    }

    private Executor<R> resolve(Snapshot current, Action action) {
        if (!stateMachine.canAction(statusOf(current), action)) {
            return conflictExecutor;
        }
        Executor<R> executor = executors.get(action);
        if (executor == null) {
            throw new IllegalStateException("未绑定执行器: " + action);
        }
        return executor;
    }

    private boolean matchesExpected(Snapshot current, Command command) {
        if (command.expectedRunId() == null && command.expectedStatus() == null) {
            return true;
        }
        if (command.expectedRunId() != null) {
            if (current == null || !command.expectedRunId().equals(current.runId())) {
                return false;
            }
        }
        if (command.expectedStatus() != null) {
            Status actual = current == null ? null : current.status();
            return command.expectedStatus() == actual;
        }
        return true;
    }

    private static Status statusOf(Snapshot snapshot) {
        return snapshot == null ? null : snapshot.status();
    }
}
