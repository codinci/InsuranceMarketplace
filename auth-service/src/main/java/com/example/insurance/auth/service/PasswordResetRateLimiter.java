package com.example.insurance.auth.service;

import com.example.insurance.auth.config.PasswordResetProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Token-bucket limits on password resets (ADR-030). They count every email the same way, known or
 * not. Buckets live in memory, like {@link LoginRateLimiter}, but only the most recently used are
 * kept, because anyone can send any address here.
 */
@Component
public class PasswordResetRateLimiter {

  static final int MAX_BUCKETS = 10_000;

  private final PasswordResetProperties limits;
  // Access order: the first entry is the one unused for longest.
  private final Map<String, Bucket> buckets = new LinkedHashMap<>(16, 0.75f, true);

  public PasswordResetRateLimiter(PasswordResetProperties limits) {
    this.limits = limits;
  }

  /** A refused client does not use up the budget of the email it names. */
  public boolean allowRequest(String clientIp, String email) {
    return consume("request:" + clientIp, limits.requestsPerIp())
        && consume("email:" + email, limits.requestsPerEmail());
  }

  public boolean allowConfirmation(String clientIp) {
    return consume("confirm:" + clientIp, limits.confirmationsPerIp());
  }

  synchronized int size() {
    return buckets.size();
  }

  private synchronized boolean consume(String key, int perWindow) {
    Bucket bucket =
        buckets.computeIfAbsent(
            key,
            ignored ->
                Bucket.builder()
                    .addLimit(
                        Bandwidth.builder()
                            .capacity(perWindow)
                            .refillIntervally(perWindow, limits.rateWindow())
                            .build())
                    .build());
    if (buckets.size() > MAX_BUCKETS) {
      Iterator<String> oldest = buckets.keySet().iterator();
      oldest.next();
      oldest.remove();
    }
    return bucket.tryConsume(1);
  }
}
