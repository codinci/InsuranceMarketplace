package com.example.insurance.claimservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.insurance.claimservice.service.ClaimEvidenceService;
import com.example.insurance.claimservice.service.ClaimService;
import com.example.insurance.claimservice.support.FakeDocumentStorageConfig;
import com.example.insurance.claimservice.support.TestSecurityConfig;
import com.example.insurance.claimservice.support.TestTokens;
import com.example.insurance.events.policy.PolicyCancelled;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The claim count policy-service asks for before a refund (ADR-028): what it counts, who may ask,
 * and its order against a submission running at the same time. The races are not left to chance:
 * one side holds its transaction open until Postgres shows the other side waiting for the lock.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestSecurityConfig.class, FakeDocumentStorageConfig.class})
class ClaimEvidenceIT extends AbstractReviewIT {

  private static final String POLICY_SERVICE = TestTokens.service("policy-service");

  @Autowired private ClaimService claimService;
  @Autowired private ClaimEvidenceService evidence;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbc;

  private final ExecutorService pool = Executors.newSingleThreadExecutor();
  private UUID holder;
  private String customer;
  private UUID policyId;

  @BeforeEach
  void aPolicy() throws Exception {
    holder = UUID.randomUUID();
    customer = TestTokens.customer(holder);
    policyId = policy(holder, unlimited());
  }

  @AfterEach
  void stopPool() {
    pool.shutdownNow();
  }

  @Test
  void aSubmissionInProgressIsWaitedForAndCounted() throws Exception {
    String claimId = readyDraft();
    TransactionTemplate submission = new TransactionTemplate(transactionManager);

    Future<MvcResult> asked =
        submission.execute(status -> {
          claimService.submit(holder, UUID.fromString(claimId));
          Future<MvcResult> question = pool.submit(() -> ask(POLICY_SERVICE, policyId));
          awaitLockWaiter();
          assertThat(question.isDone()).as("the count waits for the submission").isFalse();
          return question;
        });

    assertCount(asked.get(30, TimeUnit.SECONDS), 1);
  }

  @Test
  void aSubmissionThatRollsBackIsNotCounted() throws Exception {
    String claimId = readyDraft();
    TransactionTemplate submission = new TransactionTemplate(transactionManager);

    Future<MvcResult> asked =
        submission.execute(status -> {
          claimService.submit(holder, UUID.fromString(claimId));
          Future<MvcResult> question = pool.submit(() -> ask(POLICY_SERVICE, policyId));
          awaitLockWaiter();
          status.setRollbackOnly();
          return question;
        });

    assertCount(asked.get(30, TimeUnit.SECONDS), 0);
  }

  @Test
  void aSubmissionAfterTheCountWaitsItsTurnAndIsStillAccepted() throws Exception {
    String claimId = readyDraft();
    TransactionTemplate count = new TransactionTemplate(transactionManager);

    Future<MvcResult> submitted =
        count.execute(status -> {
          assertThat(evidence.forPolicy(policyId).submittedClaims()).isZero();
          Future<MvcResult> submission = pool.submit(() -> submit(claimId));
          awaitLockWaiter();
          assertThat(submission.isDone()).as("the submission waits for the count").isFalse();
          return submission;
        });

    MvcResult result = submitted.get(30, TimeUnit.SECONDS);
    assertThat(result.getResponse().getStatus()).isEqualTo(200);
    assertThat(this.<String>read(result, "$.status")).isEqualTo("SUBMITTED");
    assertCount(ask(POLICY_SERVICE, policyId), 1);
  }

  @Test
  void anotherPolicyIsNotHeldUp() throws Exception {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> {
          evidence.forPolicy(policyId);
          Future<MvcResult> other = pool.submit(() -> ask(POLICY_SERVICE, UUID.randomUUID()));
          try {
            assertCount(other.get(30, TimeUnit.SECONDS), 0);
          } catch (Exception e) {
            throw new AssertionError("The other policy's count should not wait.", e);
          }
        });
  }

  @Test
  void draftsAndClaimsRejectedByTheChecksDoNotCount() throws Exception {
    readyDraft();
    String withoutReceipt = draft();
    assertThat(this.<String>read(submit(withoutReceipt), "$.status")).isEqualTo("REJECTED");

    assertCount(ask(POLICY_SERVICE, policyId), 0);
  }

  @Test
  void aWithdrawnOrRejectedClaimStillCounts() throws Exception {
    String withdrawn = submitted(customer, policyId, "1000.00");
    MvcResult gone = as(customer, post("/api/v1/claims/{id}/withdraw", withdrawn));
    assertThat(this.<String>read(gone, "$.status")).isEqualTo("WITHDRAWN");
    String staff = adjuster(UUID.randomUUID());
    String rejected = underReview(customer, policyId, "2000.00", staff);
    assertThat(reject(staff, rejected, "Not covered").getResponse().getStatus()).isEqualTo(200);

    assertCount(ask(POLICY_SERVICE, policyId), 2);
  }

  @Test
  void aClaimForAnEarlierIncidentIsStillAcceptedAfterCancellation() throws Exception {
    assertCount(ask(POLICY_SERVICE, policyId), 0);
    publish(
        UUID.randomUUID(),
        "PolicyCancelled",
        policyId,
        new PolicyCancelled(
            policyId,
            "POL-ACACIA-2026-" + policyId.toString().substring(0, 6),
            holder,
            3,
            PolicyCancelled.REASON_CUSTOMER,
            LocalDate.now().plusDays(30),
            new BigDecimal("1000.00")));
    awaitStatus(customer, policyId, "CANCELLED");

    submitted(customer, policyId, "1000.00");
  }

  @Test
  void onlyPolicyServiceMayAsk() throws Exception {
    assertCode(ask(TestTokens.service("claim-service"), policyId), 403, "FORBIDDEN");
    assertCode(ask(TestTokens.service("payment-service"), policyId), 403, "FORBIDDEN");
    assertCode(ask(customer, policyId), 403, "FORBIDDEN");
    assertCode(ask(TestTokens.platformAdmin(UUID.randomUUID()), policyId), 403, "FORBIDDEN");
    assertCode(
        mockMvc.perform(get("/internal/policies/{id}/claim-evidence", policyId)).andReturn(),
        401,
        "UNAUTHENTICATED");
  }

  private MvcResult ask(String token, UUID policy) throws Exception {
    return as(token, get("/internal/policies/{id}/claim-evidence", policy));
  }

  private void assertCount(MvcResult result, int expected) throws Exception {
    assertThat(result.getResponse().getStatus()).as(body(result)).isEqualTo(200);
    assertThat(this.<Integer>read(result, "$.submittedClaims")).isEqualTo(expected);
  }

  private MvcResult submit(String claimId) throws Exception {
    return as(customer, post("/api/v1/claims/{id}/submit", claimId));
  }

  private String draft() throws Exception {
    MvcResult created =
        as(
            customer,
            post("/api/v1/claims")
                .contentType("application/json")
                .content(
                    json.writeValueAsString(claimBody(policyId, "1000.00", "Test Clinic", 10))));
    assertThat(created.getResponse().getStatus()).isEqualTo(201);
    return this.<String>read(created, "$.id");
  }

  private String readyDraft() throws Exception {
    String claimId = draft();
    assertThat(uploadReceipt(customer, claimId).getResponse().getStatus()).isEqualTo(201);
    return claimId;
  }

  /** Returns once Postgres reports a session waiting for an advisory lock. */
  private void awaitLockWaiter() {
    long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (System.nanoTime() < deadline) {
      Integer waiting =
          jdbc.queryForObject(
              "select count(*) from pg_locks where locktype = 'advisory' and not granted",
              Integer.class);
      if (waiting != null && waiting > 0) {
        return;
      }
      Thread.onSpinWait();
    }
    throw new AssertionError("Nothing ever waited for the submission lock.");
  }
}
