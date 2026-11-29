package com.example.insurance.claimservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.insurance.claimservice.repository.ClaimStatusHistoryRepository;
import com.example.insurance.claimservice.support.FakeDocumentStorageConfig;
import com.example.insurance.claimservice.support.TestSecurityConfig;
import com.example.insurance.claimservice.support.TestTokens;
import com.example.insurance.messaging.OutboxEvent;
import com.example.insurance.messaging.OutboxEventRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Two parallel submits of one draft (PLAN section 17, M9a). Exactly one succeeds, the other is
 * refused, and the claim is announced once: one ClaimSubmitted outbox row and one DRAFT to
 * SUBMITTED history row. The race is repeated, since a given round may not collide.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestSecurityConfig.class, FakeDocumentStorageConfig.class})
class ClaimSubmitConcurrencyIT extends AbstractClaimIT {

  private static final int ROUNDS = 6;
  private static final byte[] PDF =
      new byte[] {(byte) 0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x34, 0x0A, 0x25, 0x25, 0x45};

  @Autowired private OutboxEventRepository outbox;
  @Autowired private ClaimStatusHistoryRepository history;

  @Test
  void twoParallelSubmitsOfOneDraftAnnounceTheClaimExactlyOnce() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < ROUNDS; round++) {
        UUID holder = UUID.randomUUID();
        String token = TestTokens.customer(holder);
        UUID policyId = activePolicy(holder);
        String claimId = draft(token, policyId);
        assertThat(upload(token, claimId).getResponse().getStatus()).isEqualTo(201);

        List<MvcResult> results = submitTogether(pool, token, claimId);

        List<Integer> statuses = new ArrayList<>();
        for (MvcResult result : results) {
          statuses.add(result.getResponse().getStatus());
        }
        assertThat(statuses).as("round %d", round).containsExactlyInAnyOrder(200, 409);

        MvcResult refused =
            results.get(0).getResponse().getStatus() == 409 ? results.get(0) : results.get(1);
        assertThat(this.<String>read(refused, "$.code"))
            .as("round %d: the loser is told why", round)
            .isIn("INVALID_TRANSITION", "CONFLICT");

        assertThat(submittedOutboxRowsFor(claimId))
            .as("round %d: one ClaimSubmitted for the claim", round)
            .isEqualTo(1);
        assertThat(submittedHistoryRowsFor(claimId))
            .as("round %d: one DRAFT to SUBMITTED history row", round)
            .isEqualTo(1);
      }
    } finally {
      pool.shutdownNow();
    }
  }

  private List<MvcResult> submitTogether(ExecutorService pool, String token, String claimId)
      throws Exception {
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch go = new CountDownLatch(1);
    Callable<MvcResult> first = () -> awaitThenSubmit(ready, go, token, claimId);
    Callable<MvcResult> second = () -> awaitThenSubmit(ready, go, token, claimId);
    Future<MvcResult> a = pool.submit(first);
    Future<MvcResult> b = pool.submit(second);
    assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
    go.countDown();
    return List.of(a.get(60, TimeUnit.SECONDS), b.get(60, TimeUnit.SECONDS));
  }

  private MvcResult awaitThenSubmit(
      CountDownLatch ready, CountDownLatch go, String token, String claimId) throws Exception {
    ready.countDown();
    go.await();
    return mockMvc
        .perform(
            post("/api/v1/claims/{id}/submit", claimId).header("Authorization", "Bearer " + token))
        .andReturn();
  }

  /** Activates a policy whose cover began long ago, so the incident below is in force. */
  private UUID activePolicy(UUID holder) throws Exception {
    UUID policyId = UUID.randomUUID();
    LocalDate today = LocalDate.now();
    publish(
        UUID.randomUUID(),
        "PolicyActivated",
        policyId,
        activatedWithTerms(policyId, holder, 2, today.minusDays(400), today.plusDays(365)));
    awaitStatus(TestTokens.customer(holder), policyId, "ACTIVE");
    return policyId;
  }

  private String draft(String token, UUID policyId) throws Exception {
    Map<String, Object> details =
        Map.ofEntries(
            Map.entry("memberId", "M-1"),
            Map.entry("moduleCode", "OUTPATIENT"),
            Map.entry("benefitCode", "OP-CONSULT"),
            Map.entry("cause", "ACCIDENT"),
            Map.entry("surgical", false),
            Map.entry("conditionTags", List.of()),
            Map.entry("incidentDate", LocalDate.now().minusDays(10).toString()),
            Map.entry("providerName", "Test Clinic"),
            Map.entry("description", "Outpatient consultation"),
            Map.entry("amountClaimed", new BigDecimal("3000.00")));
    MvcResult created =
        mockMvc
            .perform(
                post("/api/v1/claims")
                    .contentType("application/json")
                    .content(
                        json.writeValueAsString(
                            Map.of("policyId", policyId.toString(), "claim", details)))
                    .header("Authorization", "Bearer " + token))
            .andReturn();
    assertThat(created.getResponse().getStatus()).isEqualTo(201);
    return this.<String>read(created, "$.id");
  }

  private MvcResult upload(String token, String claimId) throws Exception {
    return mockMvc
        .perform(
            multipart("/api/v1/claims/{id}/documents", claimId)
                .file(new MockMultipartFile("file", "receipt.pdf", "application/pdf", PDF))
                .param("docType", "RECEIPT")
                .header("Authorization", "Bearer " + token))
        .andReturn();
  }

  /** ClaimSubmitted rows whose payload names this claim. */
  private long submittedOutboxRowsFor(String claimId) {
    return outbox.findAll().stream()
        .filter(event -> "ClaimSubmitted".equals(event.getEventType()))
        .map(OutboxEvent::getPayload)
        .filter(payload -> payload.contains(claimId))
        .count();
  }

  private long submittedHistoryRowsFor(String claimId) {
    return history.findByClaimId(UUID.fromString(claimId), PageRequest.of(0, 100)).stream()
        .filter(row -> "SUBMITTED".equals(row.getToStatus().name()))
        .count();
  }
}
