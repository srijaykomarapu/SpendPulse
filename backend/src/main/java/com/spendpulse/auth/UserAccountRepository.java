package com.spendpulse.auth;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

interface UserAccountRepository extends Repository<UserAccount, UUID> {
    // Email lookup is only used to authenticate before there is a user ID.
    Optional<UserAccount> findByEmail(String email);

    Optional<UserAccount> findById(UUID id);

    @Modifying
    @Query(value = """
            INSERT INTO users (id, email, password_hash)
            VALUES (:id, :email, :passwordHash)
            ON CONFLICT (email) DO NOTHING
            """, nativeQuery = true)
    int insert(@Param("id") UUID id, @Param("email") String email,
               @Param("passwordHash") String passwordHash);
}
