package cn.procsl.ping.boot.ai.core;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 状态机：按「当前状态标识 + 输入标识」注册流转，命中则执行回调。
 *
 * <p>业务无关：只认识 {@link State}，不构造、不保存状态，也不产出目标状态；
 * 状态的产生与落地（含事务）由各执行器自行负责。注册项集合本身就是流转图。</p>
 */
public final class StateMachine<R> {

    /** 状态与输入的公共类型；业务数据由实现类的字段承载。 */
    public interface State {

        /** 用于流转注册的标识；需要跨重命名稳定时应显式覆写。 */
        default String type() {
            return getClass().getSimpleName();
        }

        /** 面向诊断信息的名称，实现类可覆写。 */
        default String name() {
            return type();
        }
    }

    /** 加载当前状态；约定永不返回 null。 */
    @FunctionalInterface
    public interface Loader {
        State load(State input);
    }

    /** 流转执行器；校验冲突时也复用它。 */
    @FunctionalInterface
    public interface Executor<T> {
        T execute(State current, State input);
    }

    private record Key(String from, String input) {
    }

    private final Map<Key, Executor<R>> transitions = new HashMap<>();
    private Loader loader;
    private Executor<R> conflict = (current, input) -> {
        throw new IllegalStateException("状态冲突，当前状态: " + current.name());
    };

    /** 注册「加载当前状态」的回调。 */
    public StateMachine<R> loader(Loader loader) {
        this.loader = Objects.requireNonNull(loader, "loader 不能为空");
        return this;
    }

    /** 注册一条流转；同一 (from, input) 重复注册会抛异常。 */
    public StateMachine<R> on(String from, String input, Executor<R> executor) {
        requireType(from, "from");
        requireType(input, "input");
        Objects.requireNonNull(executor, "executor 不能为空");
        Key key = new Key(from, input);
        if (transitions.putIfAbsent(key, executor) != null) {
            throw new IllegalStateException("重复的流转注册: " + from + " -> " + input);
        }
        return this;
    }

    private static String requireType(String type, String name) {
        Objects.requireNonNull(type, name + " 不能为空");
        if (type.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空白");
        }
        return type;
    }

    /** 注册未命中流转时的冲突回调。 */
    public StateMachine<R> onConflict(Executor<R> executor) {
        this.conflict = Objects.requireNonNull(executor, "executor 不能为空");
        return this;
    }

    /**
     * 唯一运行入口：加载当前状态 -> 按 (from, input) 查注册项 -> 执行回调。
     *
     * <p>全程只读当前状态，不保存、不构造、不产出目标状态。</p>
     */
    public R handle(State input) {
        Objects.requireNonNull(input, "input 不能为空");
        if (loader == null) {
            throw new IllegalStateException("loader 未注册");
        }
        State current = Objects.requireNonNull(
            loader.load(input), "loader 不能返回 null");
        Executor<R> executor = transitions.get(
            new Key(requireType(current.type(), "当前状态 type"),
                requireType(input.type(), "输入 type")));
        return (executor == null ? conflict : executor).execute(current, input);
    }
}
