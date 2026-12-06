package cn.procsl.ping.boot.ai.agent.run;

import java.util.EnumSet;
import java.util.Set;

/** Agent run 的持久化状态。 */
public enum Status {

    /** 正在执行一步（调模型/执行工具/推进流程）。 */
    RUNNING,

    /** 已产出工具调用，等待用户审批。 */
    WAITING_TOOL_APPROVAL,

    /** 正常完成。 */
    COMPLETED,

    /** 执行失败。 */
    FAILED,

    /** 已取消。 */
    CANCELLED,

    /** 审批超时。 */
    EXPIRED;

    private Set<Status> targets;

    static {
        RUNNING.targets = EnumSet.of(WAITING_TOOL_APPROVAL, COMPLETED, FAILED, CANCELLED);
        WAITING_TOOL_APPROVAL.targets = EnumSet.of(RUNNING, FAILED, CANCELLED, EXPIRED);
        COMPLETED.targets = EnumSet.noneOf(Status.class);
        FAILED.targets = EnumSet.noneOf(Status.class);
        CANCELLED.targets = EnumSet.noneOf(Status.class);
        EXPIRED.targets = EnumSet.noneOf(Status.class);
    }

    /** 是否允许流转到目标状态。 */
    public boolean canTransitTo(Status target) {
        return target != null && targets.contains(target);
    }

    /** 是否终态。 */
    public boolean isTerminal() {
        return targets.isEmpty();
    }

    /** 当前状态下是否允许执行该动作。 */
    public boolean allows(Action action) {
        if (action == null) {
            return false;
        }
        return switch (this) {
            case RUNNING -> action == Action.SYNC || action == Action.CANCEL_RUN;
            case WAITING_TOOL_APPROVAL -> action == Action.SUBMIT_TOOL_DECISION
                || action == Action.CANCEL_RUN
                || action == Action.SYNC;
            case COMPLETED, FAILED, CANCELLED, EXPIRED -> action == Action.SYNC;
        };
    }
}
