package com.stech.schat.repository;

import com.stech.schat.model.UserTotp;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Optional;
import java.util.UUID;

public interface UserTotpRepository extends JpaRepository<UserTotp, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM UserTotp t WHERE t.userId = :id")
    Optional<UserTotp> findByIdForUpdate(@Param("id") UUID id);
}
