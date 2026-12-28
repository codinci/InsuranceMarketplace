package com.example.insurance.auth.service;

import com.example.insurance.auth.config.PasswordResetProperties;
import com.example.insurance.auth.domain.PasswordResetToken;
import com.example.insurance.auth.domain.UserAccount;
import com.example.insurance.auth.exception.ApiException;
import com.example.insurance.auth.exception.ErrorCode;
import com.example.insurance.auth.repository.PasswordResetTokenRepository;
import com.example.insurance.auth.repository.UserAccountRepository;
import com.example.insurance.common.Roles;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issues and redeems reset tokens (ADR-030). Each method is one transaction. */
@Service
public class PasswordResetTokens {

  private final PasswordResetTokenRepository tokens;
  private final UserAccountRepository users;
  private final PasswordEncoder passwordEncoder;
  private final PasswordResetProperties properties;
  private final Clock clock;

  public PasswordResetTokens(
      PasswordResetTokenRepository tokens,
      UserAccountRepository users,
      PasswordEncoder passwordEncoder,
      PasswordResetProperties properties,
      Clock clock) {
    this.tokens = tokens;
    this.users = users;
    this.passwordEncoder = passwordEncoder;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Replaces any earlier token of the customer and returns the raw one, which is not kept. Empty
   * when no customer has this email: staff accounts are not recovered by email.
   */
  @Transactional
  public Optional<String> issue(String email) {
    return users
        .findByEmail(email)
        .filter(user -> user.getRoles().equals(Set.of(Roles.CUSTOMER)))
        .map(user -> {
          String raw = RefreshTokenService.newRawToken();
          Instant now = clock.instant();
          tokens.save(
              PasswordResetToken.issue(
                  user.getId(),
                  RefreshTokenService.hash(raw),
                  now.plus(properties.tokenTtl()),
                  now));
          return raw;
        });
  }

  /** Unknown, expired and used tokens get the same answer. */
  @Transactional
  public void redeem(String rawToken, String newPassword) {
    PasswordResetToken token =
        tokens
            .findByTokenHash(RefreshTokenService.hash(rawToken))
            .filter(found -> !found.isExpiredAt(clock.instant()))
            .orElseThrow(PasswordResetTokens::invalid);
    UserAccount user = users.findById(token.getUserId()).orElseThrow(PasswordResetTokens::invalid);
    user.changePassword(passwordEncoder.encode(newPassword));
    tokens.delete(token);
  }

  private static ApiException invalid() {
    return new ApiException(
        ErrorCode.INVALID_RESET_TOKEN, "This reset link is not valid any more. Ask for a new one.");
  }
}
