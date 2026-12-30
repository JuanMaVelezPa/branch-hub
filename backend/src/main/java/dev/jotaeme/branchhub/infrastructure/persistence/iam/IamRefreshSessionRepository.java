package dev.jotaeme.branchhub.infrastructure.persistence.iam;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IamRefreshSessionRepository extends JpaRepository<IamRefreshSessionJpaEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from IamRefreshSessionJpaEntity s where s.id = :id")
    Optional<IamRefreshSessionJpaEntity> findByIdForUpdate(@Param("id") UUID id);

    /** The foreign key deletes the tokens of each session. */
    @Modifying
    @Query("delete from IamRefreshSessionJpaEntity s where s.expiresAt <= :now")
    void deleteExpired(@Param("now") Instant now);
}
