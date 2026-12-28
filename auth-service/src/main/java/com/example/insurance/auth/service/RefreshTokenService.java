package com.example.insurance.auth.service;

import com.example.insurance.auth.config.AuthProperties;
import com.example.insurance.auth.domain.RefreshToken;
import com.example.insurance.auth.exception.ApiException;
import com.example.insurance.auth.exception.ErrorCode;
import com.example.insurance.auth.repository.RefreshTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refresh tokens are random, opaque and stored only as SHA-256 hashes (PLAN 12). Each use rotates
 * the token. Presenting a token that was already rotated means it was copied, so the whole family
 * is revoked.
 */
@Service
public class RefreshTokenService {

  private static final int TOKEN_BYTES = 32;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final RefreshTokenRepository repository;
  private final AuthProperties properties;
  private final Clock clock;

  public RefreshTokenService(
      RefreshTokenRepository repository, AuthProperties properties, Clock clock) {
    this.repository = repository;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * The result of a rotation: the owner, the password version of the login and the replacement
   * token.
   */
  public record Rotation(UUID userId, int passwordVersion, String newToken) {}

  /** Starts a new family for a fresh login. Returns the raw token, which is shown once. */
  @Transactional
  public String issueFirst(UUID userId, int passwordVersion) {
    return issue(userId, UUID.randomUUID(), passwordVersion).raw();
  }

  /**
   * Replaces a valid token with a new one in the same family. Declared without rollback for {@link
   * ApiException}, so the revocation of a reused family is kept when the request then fails.
   */
  @Transactional(noRollbackFor = ApiException.class)
  public Rotation rotate(String rawToken) {
    Instant now = clock.instant();
    RefreshToken stored =
        repository
            .findByTokenHash(hash(rawToken))
            .orElseThrow(() ->
                new ApiException(ErrorCode.INVALID_REFRESH_TOKEN, "Refresh token is not valid."));
    if (stored.isRevoked()) {
      throw reused(stored, now);
    }
    if (stored.isExpiredAt(now)) {
      throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN, "Refresh token has expired.");
    }
    stored.revoke(now);
    Issued replacement =
        issue(stored.getUserId(), stored.getFamilyId(), stored.getPasswordVersion());
    return new Rotation(stored.getUserId(), stored.getPasswordVersion(), replacement.raw());
  }

  /**
   * Rotation for a browser session (ADR-032). A page that is reloaded while it refreshes never
   * stores the new cookie, so it presents the old token again. That is accepted for a short time
   * while the replacement is unused. The replacement is then revoked, so at most one token of the
   * family works, and any other reuse still revokes the family.
   */
  @Transactional(noRollbackFor = ApiException.class)
  public Rotation rotateSession(String rawToken) {
    String presented = hash(rawToken);
    repository.lockFamilyOf(presented);
    Instant now = clock.instant();
    RefreshToken stored =
        repository
            .findByTokenHash(presented)
            .orElseThrow(() ->
                new ApiException(ErrorCode.INVALID_REFRESH_TOKEN, "Refresh token is not valid."));
    if (stored.isRevoked()) {
      unusedReplacementOf(stored, now).orElseThrow(() -> reused(stored, now)).revoke(now);
    }
    if (stored.isExpiredAt(now)) {
      throw new ApiException(ErrorCode.INVALID_REFRESH_TOKEN, "Refresh token has expired.");
    }
    Issued replacement =
        issue(stored.getUserId(), stored.getFamilyId(), stored.getPasswordVersion());
    stored.replaceWith(replacement.stored(), now);
    return new Rotation(stored.getUserId(), stored.getPasswordVersion(), replacement.raw());
  }

  private Optional<RefreshToken> unusedReplacementOf(RefreshToken stored, Instant now) {
    return stored.wasReplacedSince(now.minus(properties.session().retryWindow()))
        ? repository
            .findById(stored.getReplacedBy())
            .filter(replacement -> !replacement.isRevoked())
        : Optional.empty();
  }

  private ApiException reused(RefreshToken stored, Instant now) {
    revokeFamily(stored.getFamilyId(), now);
    return new ApiException(
        ErrorCode.REFRESH_TOKEN_REUSED, "Refresh token was already used. Sign in again.");
  }

  /**
   * Revokes the family of the presented token. Unknown tokens are ignored, so logout is idempotent.
   */
  @Transactional
  public void revokeFamilyOf(String rawToken) {
    String presented = hash(rawToken);
    repository.lockFamilyOf(presented);
    repository
        .findByTokenHash(presented)
        .ifPresent(stored -> revokeFamily(stored.getFamilyId(), clock.instant()));
  }

  private void revokeFamily(UUID familyId, Instant now) {
    repository.findByFamilyId(familyId).forEach(token -> token.revoke(now));
  }

  /** A stored token and its raw value, which exists only in memory. */
  private record Issued(RefreshToken stored, String raw) {}

  private Issued issue(UUID userId, UUID familyId, int passwordVersion) {
    String raw = newRawToken();
    Instant now = clock.instant();
    RefreshToken token =
        RefreshToken.issue(
            userId,
            familyId,
            passwordVersion,
            hash(raw),
            now.plus(properties.token().refreshTtl()),
            now);
    repository.save(token);
    return new Issued(token, raw);
  }

  /** 32 random bytes in base64url: safe in a URL and impossible to guess. */
  static String newRawToken() {
    byte[] bytes = new byte[TOKEN_BYTES];
    RANDOM.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** SHA-256 of the raw token, as lowercase hex. A database leak does not reveal usable tokens. */
  static String hash(String rawToken) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is required by every Java runtime", ex);
    }
  }
}
