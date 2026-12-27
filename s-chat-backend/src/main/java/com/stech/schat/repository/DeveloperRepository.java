package com.stech.schat.repository;

import com.stech.schat.model.Developer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface DeveloperRepository extends JpaRepository<Developer, UUID> {
    Optional<Developer> findByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCase(String email);
    org.springframework.data.domain.Page<Developer> findByEmailContainingIgnoreCaseOrDisplayNameContainingIgnoreCase(
            String email, String name, org.springframework.data.domain.Pageable pageable);
}
