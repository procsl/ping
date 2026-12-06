package cn.procsl.ping.boot.ai.agent.run;

import java.util.Objects;

/**
 * Agent run 状态机：只负责状态流转与动作校验，不持有状态、不依赖 Spring。
 *
 * <p>真实并发控制由数据库条件更新（CAS）保证；本工具用于统一规则与错误信息。</p>
 */
public class StateMachine {

    /** 校验状态流转是否合法。 */
    public void assertTransit(Status from, Status to) {
        Objects.requireNonNull(from, "from 不能为空");
        Objects.requireNonNull(to, "to 不能为空");
        if (!from.canTransitTo(to)) {
            throw new IllegalStateException("非法状态流转: " + from + " -> " + to);
        }
    }

    /** 判断动作在当前状态下是否允许（current 为 null 表示 IDLE/无 active run）。 */
    public boolean canAction(Status current, Action action) {
        if (action == null) {
            return false;
        }
        if (current == null || current.isTerminal()) {
            // 无 active run 或上次 run 已结束：会话回到 IDLE，可发新消息或同步。
            return action == Action.SEND_MESSAGE || action == Action.SYNC;
        }
        return current.allows(action);
    }

    /** 校验动作在当前状态下是否允许（current 为 null 表示 IDLE/无 active run）。 */
    public void assertActionAllowed(Status current, Action action) {
        Objects.requireNonNull(action, "action 不能为空");
        if (!canAction(current, action)) {
            if (current == null) {
                throw new IllegalStateException("当前无 active run，不允许动作: " + action);
            }
            throw new IllegalStateException("状态 " + current + " 不允许动作: " + action);
        }
    }

    /**
     * 根据动作计算期望落入的状态（仅覆盖动作触发的直接转移）。
     *
     * <p>SEND_MESSAGE 由“无 active run”进入 RUNNING；SUBMIT_TOOL_DECISION 由
     * WAITING_TOOL_APPROVAL 进入 RUNNING；CANCEL_RUN 进入 CANCELLED。</p>
     */
    public Status transitByAction(Status current, Action action) {
        assertActionAllowed(current, action);
        return switch (action) {
            case SEND_MESSAGE -> {
                if (current != null && !current.isTerminal()) {
                    throw new IllegalStateException("存在未结束的 run，不能发送新消息: " + current);
                }
                yield Status.RUNNING;
            }
            case SUBMIT_TOOL_DECISION -> {
                assertTransit(current, Status.RUNNING);
                yield Status.RUNNING;
            }
            case CANCEL_RUN -> {
                assertTransit(current, Status.CANCELLED);
                yield Status.CANCELLED;
            }
            case SYNC -> current;
        };
    }

    /** 模型一步执行后的结果流转：有工具调用则等待审批，否则完成。 */
    public Status transitAfterModelStep(Status current, boolean hasToolCalls) {
        assertTransit(current, hasToolCalls ? Status.WAITING_TOOL_APPROVAL : Status.COMPLETED);
        return hasToolCalls ? Status.WAITING_TOOL_APPROVAL : Status.COMPLETED;
    }

    /** 审批超时流转。 */
    public Status transitExpired(Status current) {
        assertTransit(current, Status.EXPIRED);
        return Status.EXPIRED;
    }

    /** 执行失败流转。 */
    public Status transitFailed(Status current) {
        assertTransit(current, Status.FAILED);
        return Status.FAILED;
    }

    public boolean canTransit(Status from, Status to) {
        return from != null && to != null && from.canTransitTo(to);
    }
}
