package cn.procsl.ping.boot.ai.agent.run;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** Agent run 的持久化状态。 */
@Getter
@Setter
@Entity
@RepositoryCreator
@Table(name = "ai_agent_run", indexes = {
    @Index(name = "idx_ai_agent_run_session", columnList = "session_id,updated_at")
})
@NoArgsConstructor
public class AgentRun {

    @Id
    @Column(name = "run_id", length = 64, nullable = false)
    private String runId;

    @Column(name = "session_id", length = 64, nullable = false)
    private String sessionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 32, nullable = false)
    private Status status;

    @Column(name = "pending_approval_id", length = 64)
    private String pendingApprovalId;

    @Column(name = "tool_call_id", length = 128)
    private String toolCallId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Snapshot toSnapshot() {
        return new Snapshot(runId, sessionId, status, pendingApprovalId, toolCallId);
    }

    public void apply(Snapshot snapshot) {
        this.runId = snapshot.runId();
        this.sessionId = snapshot.sessionId();
        this.status = snapshot.status();
        this.pendingApprovalId = snapshot.pendingApprovalId();
        this.toolCallId = snapshot.toolCallId();
    }
}
