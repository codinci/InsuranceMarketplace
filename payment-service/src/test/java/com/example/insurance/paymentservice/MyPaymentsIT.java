package com.example.insurance.paymentservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.example.insurance.paymentservice.domain.Payment;
import com.example.insurance.paymentservice.repository.PaymentRepository;
import com.example.insurance.paymentservice.support.TestSecurityConfig;
import com.example.insurance.paymentservice.support.TestTokens;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MvcResult;

/** The customer's whole payment history: whose it is, its order, its pages and its limits. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestSecurityConfig.class)
class MyPaymentsIT extends AbstractPaymentIT {

  private static final Instant START = Instant.parse("2026-12-01T08:00:00Z");
  private static final BigDecimal AMOUNT = new BigDecimal("100.00");

  @Autowired private PaymentRepository payments;

  @Test
  void premiumsPayoutsAndRefundsOfEveryPolicyAndClaimAreInOneListNewestFirst() throws Exception {
    UUID mine = UUID.randomUUID();
    UUID policy = UUID.randomUUID();
    UUID claim = UUID.randomUUID();
    String premium = premium(mine, policy, START);
    String otherPremium = premium(mine, UUID.randomUUID(), START.plusSeconds(1));
    String payout =
        save(
            Payment.createPayout(
                newKey(), claim, "CLM-1", INSURER, mine, AMOUNT, "KES", START.plusSeconds(2)));
    String refund =
        save(
            Payment.createRefund(
                newKey(), policy, "POL-1", INSURER, mine, AMOUNT, "KES", START.plusSeconds(3)));

    String body = body(myPayments(TestTokens.customer(mine), ""));

    assertThat(ids(body)).containsExactly(refund, payout, otherPremium, premium);
    assertThat(JsonPath.<List<String>>read(body, "$.content[*].referenceType"))
        .containsExactly("REFUND", "CLAIM", "POLICY", "POLICY");
    assertThat(JsonPath.<Integer>read(body, "$.totalElements")).isEqualTo(4);
  }

  @Test
  void aCustomerSeesOnlyTheirOwnPaymentsWhateverTheyAskFor() throws Exception {
    UUID victim = UUID.randomUUID();
    UUID policy = UUID.randomUUID();
    premium(victim, policy, START);

    for (String query :
        List.of("", "?holderUserId=" + victim, "?sub=" + victim, "?referenceId=" + policy)) {
      String body = body(myPayments(TestTokens.customer(UUID.randomUUID()), query));
      assertThat(JsonPath.<Integer>read(body, "$.totalElements")).as(query).isZero();
      assertThat(ids(body)).as(query).isEmpty();
    }
  }

  @Test
  void pagesCoverEveryPaymentOnceEvenWhenTimesAreEqual() throws Exception {
    UUID mine = UUID.randomUUID();
    List<String> saved = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      saved.add(premium(mine, UUID.randomUUID(), START));
    }

    List<String> seen = new ArrayList<>();
    for (int page = 0; page < 3; page++) {
      String body = body(myPayments(TestTokens.customer(mine), "?size=2&page=" + page));
      seen.addAll(ids(body));
      // What tells a reader of one page that other payments exist.
      assertThat(JsonPath.<Integer>read(body, "$.totalPages")).isEqualTo(3);
      assertThat(JsonPath.<Integer>read(body, "$.totalElements")).isEqualTo(5);
    }

    saved.sort(Comparator.reverseOrder());
    assertThat(seen).containsExactlyElementsOf(saved);
  }

  @Test
  void anAttemptToPayChangesTheListedStatus() throws Exception {
    UUID policy = UUID.randomUUID();
    String customer = TestTokens.customer(holderOf(policy));
    UUID premium = idOf(createIntent(TestTokens.service(), policy, "100.00", newKey()));

    assertThat(statuses(customer)).containsExactly("PENDING");
    pay(customer, premium, newKey(), "FAIL");
    assertThat(statuses(customer)).containsExactly("FAILED");
    pay(customer, premium, newKey(), null);
    assertThat(statuses(customer)).containsExactly("SUCCEEDED");
  }

  @Test
  void onlyCustomersMayAsk() throws Exception {
    MvcResult anonymous = mockMvc.perform(get("/api/v1/payments/mine")).andReturn();
    assertThat(anonymous.getResponse().getStatus()).isEqualTo(401);

    for (String token :
        List.of(
            TestTokens.adjuster(INSURER),
            TestTokens.insurerAdmin(INSURER),
            TestTokens.platformAdmin(),
            TestTokens.service())) {
      MvcResult refused = myPayments(token, "");
      assertThat(refused.getResponse().getStatus()).isEqualTo(403);
      assertThat(jsonField(refused, "$.code")).isEqualTo("FORBIDDEN");
    }
  }

  @Test
  void pagingIsBounded() throws Exception {
    String customer = TestTokens.customer(UUID.randomUUID());

    for (String query : List.of("?page=-1", "?size=0", "?size=101", "?page=x")) {
      MvcResult refused = myPayments(customer, query);
      assertThat(refused.getResponse().getStatus()).as(query).isEqualTo(400);
      assertThat(jsonField(refused, "$.code")).as(query).isEqualTo("VALIDATION_FAILED");
    }
    assertThat(JsonPath.<Integer>read(body(myPayments(customer, "")), "$.size")).isEqualTo(20);
  }

  @Test
  void theListForOneReferenceIsUnchanged() throws Exception {
    UUID mine = UUID.randomUUID();
    UUID policy = UUID.randomUUID();
    String premium = premium(mine, policy, START);
    premium(mine, UUID.randomUUID(), START);
    String customer = TestTokens.customer(mine);

    assertThat(JsonPath.<List<String>>read(body(listPayments(customer, policy)), "$[*].id"))
        .containsExactly(premium);
    MvcResult withoutReference =
        mockMvc
            .perform(get("/api/v1/payments").header("Authorization", "Bearer " + customer))
            .andReturn();
    assertThat(withoutReference.getResponse().getStatus()).isEqualTo(400);
  }

  private MvcResult myPayments(String token, String query) throws Exception {
    return mockMvc
        .perform(get("/api/v1/payments/mine" + query).header("Authorization", "Bearer " + token))
        .andReturn();
  }

  private List<String> statuses(String token) throws Exception {
    return JsonPath.read(body(myPayments(token, "")), "$.content[*].status");
  }

  private static List<String> ids(String body) {
    return JsonPath.read(body, "$.content[*].id");
  }

  private String premium(UUID holder, UUID policy, Instant at) {
    return save(Payment.create(newKey(), policy, "POL-1", INSURER, holder, AMOUNT, "KES", at));
  }

  private String save(Payment payment) {
    return payments.save(payment).getId().toString();
  }
}
