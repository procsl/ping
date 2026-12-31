package cn.procsl.ping.boot.agent.session;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

import java.util.Optional;

public interface HistoryMateLockRepository extends Repository<HistoryMate, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<HistoryMate> findBySessionId(String sessionId);
}
