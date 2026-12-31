package cn.procsl.ping.boot.agent.session.repository;

import cn.procsl.ping.boot.agent.session.domain.SessionMetadata;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

import java.util.Optional;

public interface SessionMetadataLockRepository extends Repository<SessionMetadata, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SessionMetadata> findBySessionId(String sessionId);
}
