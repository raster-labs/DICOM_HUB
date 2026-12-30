package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.RevokedJwtToken;
import java.time.OffsetDateTime;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RevokedJwtTokenRepository extends JpaRepository<RevokedJwtToken, String> {
    boolean existsByJti(String jti);
    void deleteByExpiresAtBefore(OffsetDateTime cutoff);
}
