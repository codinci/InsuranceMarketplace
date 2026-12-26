package com.example.insurance.paymentservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * V5 on a ledger that already has rows (ADR-027): each key lands in the scope of whoever chose it,
 * and stays unique there. Runs in its own schema, without Spring.
 */
class LedgerKeyScopeMigrationIT extends AbstractPaymentIT {

  private static final String SCHEMA = "ledger_key_scope";

  private final DriverManagerDataSource dataSource =
      new DriverManagerDataSource(
          POSTGRES.getJdbcUrl()
              + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?")
              + "currentSchema="
              + SCHEMA,
          POSTGRES.getUsername(),
          POSTGRES.getPassword());
  private final JdbcTemplate db = new JdbcTemplate(dataSource);

  @Test
  void existingKeysKeepTheirOwnerAndTheirUniqueness() {
    migrateTo("4");
    UUID premium = payment("POLICY", "policy-id");
    UUID refund = payment("REFUND", "event-1");
    UUID payout = payment("CLAIM", "event-2");
    String taken = "unsettled-premium:" + premium;
    attempt(premium, "policy-id", "");
    attempt(premium, taken, "");
    attempt(refund, "event-1", "");
    attempt(refund, "admin-retry", "");
    attempt(payout, "event-2", "");

    migrateTo("latest");

    assertThat(scopeOf("policy-id")).isEqualTo("CLIENT");
    assertThat(scopeOf(taken)).isEqualTo("CLIENT");
    assertThat(scopeOf("admin-retry")).isEqualTo("CLIENT");
    assertThat(scopeOf("event-1")).isEqualTo("INTERNAL");
    assertThat(scopeOf("event-2")).isEqualTo("INTERNAL");
    attempt(refund, taken, "INTERNAL");
    assertThatThrownBy(() -> attempt(refund, taken, "INTERNAL"))
        .isInstanceOf(DuplicateKeyException.class);
    assertThatThrownBy(() -> attempt(premium, taken, "CLIENT"))
        .isInstanceOf(DuplicateKeyException.class);
  }

  private void migrateTo(String version) {
    Flyway.configure().dataSource(dataSource).schemas(SCHEMA).target(version).load().migrate();
  }

  private UUID payment(String type, String intentKey) {
    UUID id = UUID.randomUUID();
    db.update(
        "insert into payments (id, intent_key, reference_type, reference_id, reference_number,"
            + " insurer_id, holder_user_id, amount, currency, status, created_at, updated_at)"
            + " values (?, ?, ?, ?, 'REF', ?, ?, 1.00, 'KES', 'SUCCEEDED', now(), now())",
        id,
        intentKey,
        type,
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID());
    return id;
  }

  /** An empty scope writes the row as it was before V5, without the column. */
  private void attempt(UUID paymentId, String key, String scope) {
    boolean old = scope.isEmpty();
    db.update(
        "insert into payment_transactions (id, payment_id, idempotency_key, outcome, amount,"
            + " currency, created_at"
            + (old ? "" : ", key_scope")
            + ") values (?, ?, ?, 'SUCCEEDED', 1.00, 'KES', now()"
            + (old ? "" : ", '" + scope + "'")
            + ")",
        UUID.randomUUID(),
        paymentId,
        key);
  }

  private String scopeOf(String key) {
    return db.queryForObject(
        "select key_scope from payment_transactions where idempotency_key = ?", String.class, key);
  }
}
