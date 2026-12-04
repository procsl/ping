package cn.procsl.ping.boot.ai.agent;

/** Agent run 的显式状态。 */
public enum RunStatus {
    RUNNING,
    WAITING_TOOL,
    COMPLETED,
    INTERRUPTED,
    FAILED
}
