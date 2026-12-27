package com.stech.schat.repository;

import com.stech.schat.model.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("UPDATE User u SET u.tokensValidAfter = :t WHERE u.id = :id")
    int markTokensInvalidBefore(@org.springframework.data.repository.query.Param("id") UUID id,
                                @org.springframework.data.repository.query.Param("t") java.time.Instant t);


    Optional<User> findByUsernameIgnoreCase(String username);

    Optional<User> findByEmailIgnoreCase(String email);

    Optional<User> findByPublicId(String publicId);

    // A phone number is not unique in the schema (and is not verified), so never assume a single row.
    java.util.List<User> findByPhoneNumber(String phoneNumber);

    boolean existsByUsernameIgnoreCase(String username);

    boolean existsByEmailIgnoreCase(String email);

    boolean existsByPublicId(String publicId);

    boolean existsByPublicIdIgnoreCase(String publicId);

    long countByCreatedAtAfter(java.time.Instant after);

    // Used by login: accepts either a username or an email in one field
    Optional<User> findByUsernameIgnoreCaseOrEmailIgnoreCase(String username, String email);
}
