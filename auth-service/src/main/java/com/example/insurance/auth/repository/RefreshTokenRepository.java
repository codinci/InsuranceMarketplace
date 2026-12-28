package com.example.insurance.auth.repository;

import com.example.insurance.auth.domain.RefreshToken;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

  Optional<RefreshToken> findByTokenHash(String tokenHash);

  List<RefreshToken> findByFamilyId(UUID familyId);

  /**
   * Locks the oldest token of the family until the transaction ends, so a refresh and a logout of
   * one login take turns and a revocation never misses a token being issued (ADR-032). Read the
   * tokens after this call. Returns null for an unknown token.
   */
  @Query(
      value =
          "SELECT id FROM refresh_tokens WHERE family_id = "
              + "(SELECT family_id FROM refresh_tokens WHERE token_hash = :tokenHash) "
              + "ORDER BY created_at, id LIMIT 1 FOR UPDATE",
      nativeQuery = true)
  UUID lockFamilyOf(@Param("tokenHash") String tokenHash);
}
