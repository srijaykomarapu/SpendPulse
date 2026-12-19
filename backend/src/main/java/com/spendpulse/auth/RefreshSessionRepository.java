package com.spendpulse.auth;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

import java.util.Optional;

interface RefreshSessionRepository extends Repository<RefreshSession, RefreshSession.Key> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<RefreshSession> findByKey(RefreshSession.Key key);

    RefreshSession save(RefreshSession session);

    void delete(RefreshSession session);
}
