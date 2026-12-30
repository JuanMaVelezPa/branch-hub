package dev.jotaeme.branchhub.infrastructure.persistence.iam;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface IamRefreshTokenRepository extends JpaRepository<IamRefreshTokenJpaEntity, UUID> {
    /**
     * Returns only the id, so the token itself is first loaded after the session row is locked.
     */
    @Query("select t.sessionId from IamRefreshTokenJpaEntity t where t.tokenHash = :tokenHash")
    Optional<UUID> findSessionIdByTokenHash(@Param("tokenHash") String tokenHash);

    Optional<IamRefreshTokenJpaEntity> findByTokenHash(String tokenHash);
}
